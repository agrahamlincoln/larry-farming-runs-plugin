package com.larryfarming.farming.engine;

import com.larryfarming.engine.RunePouch;
import com.larryfarming.engine.SeedBox;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.CropData;
import com.larryfarming.farming.detection.CapabilityResolver;
import com.larryfarming.farming.detection.RunePurse;
import com.larryfarming.farming.model.Arrival;
import com.larryfarming.model.ItemStack;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.FarmingCarryItem;
import java.util.*;
import java.util.stream.Collectors;
import lombok.*;
import net.runelite.api.gameval.ItemID;

/**
 * What to take out of the bank at each stop, for the stretch to the next one and no further.
 *
 * <p>The packing list answers "what does this trip need" once, before the player leaves, so it
 * fills the bag with things for stops far ahead. Every bank the trip passes is a chance to fetch
 * the next thing instead.
 *
 * <p><b>Every bank row on the way is a chance to fetch</b>, whether the bag simulation
 * prescribed it or only offered it. A trip whose bag never fills (most herb runs) has no prescribed bank after
 * the first, yet still walks past banks. An offered bank counts only while the panel draws
 * it. A long detour counts only partway round, and then only with no bank ahead of it on its
 * leg: otherwise its items come out of the bank before it.
 *
 * <p>Each stretch between bank rows is planned as its own little trip, and the answers are
 * walked in order against a running picture of the bag. An item wanted early and again later
 * is withdrawn once if it is a tool and twice if it is a seed, because a seed goes in the
 * ground.
 *
 * <p><b>Nothing is assumed to be deposited.</b> The picture only grows by withdrawals and
 * shrinks by plantings. These are recommendations: a player who skips a bank or deposits
 * something gets a fresh answer from the next snapshot, built from the bag they actually have.
 */
public final class WithdrawalPlanner {

    private WithdrawalPlanner() {
    }

    /**
     * What each bank row on the walkthrough should say to take out.
     *
     * <p>Three lookups because the rows are placed by three rules, each with its own key: the
     * starting row has none, a prescribed bank knows which leg it opens, and an offered bank
     * knows which arrival it sits at.
     */
    @AllArgsConstructor(access = AccessLevel.PACKAGE)
    public static final class Withdrawals {

        /** What to set off carrying, or empty where the packing list already says it. */
        @Getter
        private final List<FarmingCarryItem> beforeSettingOff;
        private final Map<Integer, List<FarmingCarryItem>> atLeg;
        private final Map<Integer, List<FarmingCarryItem>> offeredAt;

        /**
         * Everything the first stretch wants in the bag, carried or not, as packing-list
         * lines: the "now" half of the packing list. Boxed seeds count at the whole trip's
         * quantity, since they all come out up front. Empty when no later bank splits the
         * trip, where the whole packing list is the first stretch, and once underway.
         */
        @Getter
        private final List<FarmingCarryItem> firstStretch;

        /**
         * What to put back next time the player banks, for the starting row, which partway
         * round stands for that bank. Empty before setting off: nothing from this trip is in
         * the bag yet.
         */
        @Getter
        private final List<FarmingCarryItem> deposits;

        /** Whether the bag lacks room without those deposits. */
        @Getter
        private final boolean depositsUrgent;

        /** What to take out at the bank that opens this leg. */
        public List<FarmingCarryItem> atLeg(int leg) {
            return atLeg.getOrDefault(leg, List.of());
        }

        /** What to take out at the bank offered at this arrival. */
        public List<FarmingCarryItem> offeredAt(int arrival) {
            return offeredAt.getOrDefault(arrival, List.of());
        }

    }

    /**
     * Every bank row's list, worked out in the order the player walks them.
     *
     * @param made  the arrivals the bag was planned over, each a list of positions in
     *              {@code plans} — the same list handed to {@code InventoryDemands.forTrip},
     *              since a leg's ends and an offer's index are positions in it
     * @param underway whether the player is partway round. The starting chance then stands
     *     for the next bank they reach rather than the one they pack at, so it keeps its
     *     list even with no bank after it
     * @param purse pays for the casts, with the runes the packing list names
     */
    static Withdrawals forBankStops(InventorySim.Plan bag, List<List<Integer>> made,
            List<StopPlan> plans, List<List<Crop>> cropFor,
            PlayerState state, CapabilityResolver resolver, FarmingInputs inputs, boolean underway, RunePurse purse) {
        Trip trip = new Trip(made, plans, cropFor, state, resolver, inputs, purse);
        List<Chance> chances = bankStopsIn(bag, !inputs.isOfferedBanksHidden(), underway);
        // With only the starting bank, its list would repeat the packing list. With any later
        // bank, the starting row is drawn even if the later banks want nothing. Partway
        // round, the bag left the bank long ago, and the starting row alone says what the
        // rest of the trip is short of.
        if (chances.size() < 2 && !underway) {
            return new Withdrawals(List.of(), Map.of(), Map.of(), List.of(), List.of(), false);
        }
        // The bag as the player fills it, carried across the whole walk so a tool is asked
        // for once.
        Map<Integer, Integer> bagHolds = new HashMap<>();
        // Boxed seeds are recorded in bagHolds before the walk, so no stretch asks for them.
        List<FarmingCarryItem> boxedLines = new ArrayList<>();
        List<FarmingCarryItem> boxed = seedsForTheWholeTripUpFront(trip, bagHolds, boxedLines);
        purse.refill();
        // The empty buckets are one noted stack in one slot, decided on every bin the trip
        // reaches, so they come out whole at the first bank and no stretch asks for its own.
        List<FarmingCarryItem> buckets = CarryPlanner.emptyBuckets(CompostBins.over(plans, inputs, state), state);
        List<FarmingCarryItem> start = List.of();
        List<FarmingCarryItem> firstStretch = List.of();
        Map<Integer, List<FarmingCarryItem>> atLeg = new LinkedHashMap<>();
        Map<Integer, List<FarmingCarryItem>> offeredAt = new LinkedHashMap<>();
        for (int index = 0; index < chances.size(); index++) {
            Chance chance = chances.get(index);
            // Up to the next chance to fetch, which is not always the next leg: a leg with no
            // bank adds no chance, so its arrivals are packed for at the last bank before it.
            Chance next = index + 1 < chances.size() ? chances.get(index + 1) : null;
            int lastArrival = next != null ? next.firstArrival - 1 : made.size() - 1;
            // A bank met on the way in stands at the arrival it packs for first, so the
            // player reaches it carrying the way there from the stretch before.
            boolean starting = chance.leg < 0 && chance.arrival < 0;
            List<FarmingCarryItem> needs = new ArrayList<>(trip.needsOf(chance.firstArrival, lastArrival, chance.onTheWayIn));
            needs.removeIf(line -> CarryPlanner.formsOf(ItemID.BUCKET_EMPTY).contains(line.getItemId()));
            if (starting) {
                needs.addAll(buckets);
            }
            if (next != null && next.onTheWayIn) {
                needs = withTravelOn(needs, CarryPlanner.travelFor(StopPlan.pick(plans, made.get(next.firstArrival)), state, resolver, purse));
            }
            List<FarmingCarryItem> take = shortfallOn(needs, bagHolds);
            // A player who set off with the runes loose needs no bank for the pouch alone. It
            // stays unfetched, so a later bank that hands over runes still names it.
            if (underway && take.stream().noneMatch(line -> line.getKind() == FarmingCarryItem.Kind.RUNES)
                    && take.removeIf(line -> RunePouch.POUCH_ITEM_IDS.contains(line.getItemId()))) {
                bagHolds.keySet().removeAll(RunePouch.POUCH_ITEM_IDS);
            }
            if (starting) {
                // The trip's seeds lead the starting row, above the routine tools.
                take.addAll(0, boxed);
                // Underway the starting chance stands for the next bank, not the first stretch.
                if (!underway) {
                    // The first stretch's lines with each boxed seed at the whole trip's
                    // count, in place of the stretch's own line for it.
                    Set<Integer> boxedIds = boxedLines.stream().map(FarmingCarryItem::getItemId).collect(Collectors.toSet());
                    firstStretch = new ArrayList<>(boxedLines);
                    needs.stream().filter(line -> !boxedIds.contains(line.getItemId())).forEach(firstStretch::add);
                }
            }
            if (take.isEmpty()) {
                continue;
            }
            if (starting) {
                start = take;
            } else if (chance.leg >= 0) {
                atLeg.put(chance.leg, take);
            } else {
                offeredAt.put(chance.arrival, take);
            }
        }
        List<FarmingCarryItem> deposits = List.of();
        boolean urgent = false;
        if (underway) {
            // Which bank comes next is not known, so the whole remaining trip counts as after
            // it: an item a stop before that bank uses stays too, the safe way.
            // A long detour is a bank the player may skip, so it does not count as a later one.
            deposits = DepositPlanner.atNextBank(state, inputs.getPackedThisTrip(), trip.wholeTrip(),
                    bankStopsIn(bag, !inputs.isOfferedBanksHidden(), false).size() < 2);
            urgent = !deposits.isEmpty() && DepositPlanner.bagWouldFill(state, start);
        }
        return new Withdrawals(start, atLeg, offeredAt, firstStretch, deposits, urgent);
    }

    /**
     * The trip's seeds, taken in one go at the first bank, when a seed box makes that free.
     *
     * <p>Spreading withdrawals across banks saves bag slots. A seed box holds six types in
     * one slot the player already carries, so for seeds the spread saves nothing and costs a
     * bank visit per stop. Saplings and tree seeds do not go in the box;
     * {@link CropData#boxesAsAseed} draws that line, so tree runs keep the per-stretch
     * schedule.
     *
     * <p>The box holds six kinds, counted over what the trip plants. A kind already in it
     * that the trip does not plant is emptied out at the bank, so it takes no room. Past that,
     * {@link #kindsToBox} picks which kinds ride in the box, and the rest keep the per-stretch
     * schedule. Box contents count only when {@link SeedBox#contentsCarried} says the tally
     * was read; being wrong costs one inventory slot, not a lost seed.
     *
     * <p>Availability stays as {@code CarryPlanner} judged it, including
     * {@code IN_SEED_BOX}, for the reason {@link #shortfallOn} gives.
     *
     * @param bagHolds <b>mutated</b>: each boxed seed is recorded at the whole trip's
     *     count, so no later stretch asks for it again
     * @param boxedLines <b>mutated</b>: each boxed kind's packing-list line at the whole
     *     trip's count, for the first stretch's half of the packing list
     * @return the lines to withdraw, empty when the box needs nothing taken out.
     *     {@code bagHolds} gets an entry for every boxed kind either way
     */
    private static List<FarmingCarryItem> seedsForTheWholeTripUpFront(Trip trip,
            Map<Integer, Integer> bagHolds, List<FarmingCarryItem> boxedLines) {
        PlayerState state = trip.state;
        if (!SeedBox.carried(state)) {
            return List.of();
        }
        List<FarmingCarryItem> boxable = new ArrayList<>();
        Set<Integer> types = new LinkedHashSet<>();
        for (FarmingCarryItem line : trip.wholeTrip()) {
            if (line.getKind() != FarmingCarryItem.Kind.SEED || !CropData.boxesAsAseed(line.getItemId())
                    // Skipped as in shortfallOn: nothing to fetch for either.
                    || cannotFetch(line)) {
                continue;
            }
            boxable.add(line);
            types.add(line.getItemId());
        }
        if (boxable.isEmpty()) {
            return List.of();
        }
        // Only the kinds the trip plants hold their room: the rest are emptied out at the
        // bank, which the seed box's line asks for.
        Set<Integer> held = !SeedBox.contentsCarried(state) ? Set.of()
                : state.getSeedBox().stream().map(ItemStack::getItemId).filter(types::contains).collect(Collectors.toSet());
        Set<Integer> boxed = kindsToBox(types, held, trip);

        List<FarmingCarryItem> withdraw = new ArrayList<>();
        for (FarmingCarryItem line : boxable) {
            if (!boxed.contains(line.getItemId())) {
                // Left to the per-stretch schedule, like any loose seed.
                continue;
            }
            boxedLines.add(line);
            int wants = line.getQuantity();
            int has = line.getCarriedCount();
            if (has < wants) {
                withdraw.add(line.withQuantity(wants - has));
            }
            // Nothing is deposited, so the bag holds the larger of the two.
            bagHolds.put(line.getItemId(), Math.max(has, wants));
        }
        return withdraw;
    }

    /**
     * Which of the trip's seed kinds ride in the box: all of them while they fit, and past
     * its room, a choice.
     *
     * <p>Kinds already in the box stay there. The rest of its room goes to the kinds the trip
     * plants latest: a loose kind for an early patch comes out at the first bank and is in
     * the ground soon after, while a boxed late kind spares every later bank a withdrawal.
     * Ties keep the trip's own order. The last planting stands in for what a loose kind
     * costs, which is the number of later banks that fetch it; two kinds with no bank
     * between their last patches cost the same, and the earlier still loses.
     *
     * @param types the trip's boxable kinds, in the order the packing list names them
     * @param held  the trip's kinds the box was read to hold already
     */
    private static Set<Integer> kindsToBox(Set<Integer> types, Set<Integer> held, Trip trip) {
        Set<Integer> boxed = new LinkedHashSet<>(types);
        boxed.retainAll(held);
        List<Integer> loose = new ArrayList<>(types);
        loose.removeAll(held);
        int room = SeedBox.KINDS_HELD - held.size();
        if (loose.size() <= room) {
            boxed.addAll(loose);
            return boxed;
        }
        if (room <= 0) {
            return boxed;
        }
        // Read per arrival only on this path: a trip within the box's room never needs it.
        Map<Integer, Integer> lastPlanted = new HashMap<>();
        for (int arrival = 0; arrival < trip.made.size(); arrival++) {
            for (FarmingCarryItem line : trip.needsOf(arrival, arrival, false)) {
                if (line.getKind() == FarmingCarryItem.Kind.SEED) {
                    lastPlanted.put(line.getItemId(), arrival);
                }
            }
        }
        // Stable, so equal arrivals keep the trip's order.
        loose.sort((a, b) -> Integer.compare(lastPlanted.getOrDefault(b, -1), lastPlanted.getOrDefault(a, -1)));
        boxed.addAll(loose.subList(0, room));
        return boxed;
    }

    /**
     * Somewhere the player can open a bank, and the first arrival it packs for. Prescribed
     * and offered banks share this one type so the walk sees them in one sequence.
     */
    @Value
    private static final class Chance {
        int firstArrival;
        int leg;
        int arrival;
        /**
         * Whether the player opens this bank between the first arrival's landing and its
         * patches, so its own travel is already spent.
         */
        boolean onTheWayIn;
    }

    /**
     * Every bank row the walkthrough draws that is worth fetching at, in the order it draws
     * them: the prescribed banks, and the offered ones. A long detour counts only partway
     * round, on a leg with no bank ahead of it.
     *
     * <p>A prescribed bank, and an offered bank on the way in, are spliced <em>before</em>
     * their arrival and pack for it. An offered bank graded only by its arrival is spliced
     * <em>after</em> it and packs from the next. So that offer at arrival five and a
     * prescribed stop opening at arrival six both begin packing at six, offer first. The offer
     * then covers an empty stretch and says nothing, and the prescribed bank carries the list.
     *
     * @param offered whether the walkthrough draws the banks the route only passes. A row
     *     the player never sees is no chance to fetch, so its stretch joins the one before.
     *     A long-detour offer is skipped either way before setting off
     * @param underway whether the player is partway round, when a long-detour offer counts
     *     unless its leg has a bank ahead of it
     */
    private static List<Chance> bankStopsIn(InventorySim.Plan bag, boolean offered, boolean underway) {
        List<Chance> chances = new ArrayList<>();
        for (int index = 0; index < bag.getLegs().size(); index++) {
            InventorySim.Leg leg = bag.getLegs().get(index);
            // Whether this leg has a bank ahead of the offers on it: the one that opens it, or
            // on the opening leg the trip's first bank. A long detour's list never moves to
            // another leg's bank: the bag was fitted per leg, and that bank's leg may not hold it.
            boolean ahead = index == 0 ? bag.getFirstBank() != null : leg.getBankAt() != null;
            if (index == 0) {
                // The trip starts at a bank whatever else it does — the player packs there.
                chances.add(new Chance(0, -1, -1, false));
            } else if (leg.getBankAt() != null) {
                chances.add(new Chance(leg.getFrom(), index, -1, true));
            }
            if (!offered) {
                continue;
            }
            for (InventorySim.Opportunity passed : leg.getPassableBanks()) {
                // A long detour is no place to send the player for something they could
                // have packed: its items come out of the bank before it instead. The row
                // still stands as an offer. Partway round, the bank before it may be behind
                // the player, so it gives up its list only to a bank ahead on its leg, and
                // keeps it where there is none.
                if (passed.getCost() == Arrival.BankProximity.FAR && (!underway || ahead)) {
                    continue;
                }
                ahead = true;
                chances.add(passed.isOnTheWayIn() ? new Chance(passed.getIndex(), -1, passed.getIndex(), true)
                        : new Chance(passed.getIndex() + 1, -1, passed.getIndex(), false));
            }
        }
        // By where each starts packing. On a tie the bank after the arrival before goes
        // ahead of the bank on the way in, as the rows are drawn. The sort is stable, so
        // everything else keeps the sim's walk order.
        chances.sort((a, b) -> a.firstArrival != b.firstArrival ? Integer.compare(a.firstArrival, b.firstArrival)
                : Boolean.compare(a.onTheWayIn, b.onTheWayIn));
        return chances;
    }

    /** The trip being split into stretches, which every stretch's packing list reads. */
    @Value
    private static final class Trip {
        List<List<Integer>> made;
        List<StopPlan> plans;
        List<List<Crop>> cropFor;
        PlayerState state;
        CapabilityResolver resolver;
        FarmingInputs inputs;
        RunePurse purse;

        /**
         * The packing list for one stretch alone, built by handing the planner only its
         * stops.
         *
         * <p>Slicing works because the planner derives its seed tallies from the stops it is
         * given ({@code SeedPlan.goingInTheGround}). Travel lines dedupe per arrival within
         * the slice.
         *
         * @param arrived whether the player is already standing at the first arrival, so its
         *     travel was packed for by the stretch before
         */
        List<FarmingCarryItem> needsOf(int firstArrival, int lastArrival, boolean arrived) {
            List<StopPlan> stretchPlans = new ArrayList<>();
            List<List<Crop>> stretchCrops = new ArrayList<>();
            for (int arrival = firstArrival; arrival <= lastArrival; arrival++) {
                for (int index : made.get(arrival)) {
                    stretchPlans.add(arrived && arrival == firstArrival ? CarryPlanner.withoutTravel(plans.get(index)) : plans.get(index));
                    // Unguarded, like InventoryDemands.forTrip: plans and cropFor are built
                    // aligned. An empty fallback would mean "nothing planted here" and drop
                    // the axe.
                    stretchCrops.add(cropFor.get(index));
                }
            }
            if (stretchPlans.isEmpty()) {
                return List.of();
            }
            return CarryPlanner.plan(stretchPlans, stretchCrops, state, resolver, inputs, purse);
        }

        /** The whole trip's packing list. */
        List<FarmingCarryItem> wholeTrip() {
            purse.refill();
            return needsOf(0, made.size() - 1, false);
        }
    }

    /**
     * A stretch's needs with the way to the next bank added, one line per item.
     *
     * <p>Merged rather than appended, because {@link #shortfallOn} walks lines in order: a
     * tablet used in the stretch and again to reach the bank would come out as two
     * withdrawals of one item. Stock counts add up; a tool stays one line.
     */
    private static List<FarmingCarryItem> withTravelOn(List<FarmingCarryItem> needs, List<FarmingCarryItem> travel) {
        if (travel.isEmpty()) {
            return needs;
        }
        Map<Integer, FarmingCarryItem> byItem = new LinkedHashMap<>();
        for (FarmingCarryItem line : needs) {
            byItem.put(line.getItemId(), line);
        }
        for (FarmingCarryItem line : travel) {
            FarmingCarryItem already = byItem.get(line.getItemId());
            // A counted line outranks a named one, so its count is not lost.
            if (already == null || (already.getQuantity() == 0 && line.getQuantity() > 0)) {
                byItem.put(line.getItemId(), line);
            } else if (already.getQuantity() > 0) {
                // A note explains one half's count, so the sum keeps it only if both agree:
                // a gardener's fee plus a fare is no longer "to have a tree cleared".
                byItem.put(line.getItemId(), already.withQuantity(already.getQuantity() + line.getQuantity())
                        .withNote(Objects.equals(already.getNote(), line.getNote()) ? already.getNote() : ""));
            }
        }
        return new ArrayList<>(byItem.values());
    }

    /**
     * What this stretch is short of, given what the bag already holds — and what it holds
     * after.
     *
     * <p>The {@code quantity} field splits two rules. A line with a count is stock: this
     * stretch spends it, so the next stretch fetches again. A line without one is a tool: it
     * stays in the bag, so it is asked for once, at the last bank before it is needed.
     *
     * <p>Lines the player cannot act on at a bank are skipped: the leprechaun already holds
     * an {@code AT_LEPRECHAUN} line, and a {@code MISSING} one cannot be withdrawn. The
     * trip's packing list still shows both. {@code IN_SEED_BOX} counts as a shortfall,
     * because checking the box at the bank settles whether to withdraw.
     *
     * <p><b>Not modelled</b>, since each would need the bank's stock simulated alongside the
     * bag's:
     * <ul>
     * <li>The bank is bottomless: nothing debits owned stock as withdrawals come out. The
     * rotation deals seeds from stock, so only fixed crops can over-ask.</li>
     * <li>A seed nobody owns enough of is dropped by {@code CarryPlanner}, so its planting is
     * never debited from the bag.</li>
     * <li>Ultracompost has no quantity, so it is asked for once, as for the bottomless
     * bucket.</li>
     * <li>Past the seed box's room, the bag simulation charges each leg's kinds beyond six,
     * not the loose kinds {@link #kindsToBox} leaves out. An early leg can carry a loose
     * kind the simulation charges nothing for, which the harvest headroom absorbs.</li>
     * </ul>
     *
     * @param bagHolds what the player is carrying, per item id, mutated as the stretch is
     *                 walked. An item first met here is seeded from what is genuinely in the
     *                 bag now
     */
    static List<FarmingCarryItem> shortfallOn(List<FarmingCarryItem> needs, Map<Integer, Integer> bagHolds) {
        List<FarmingCarryItem> withdraw = new ArrayList<>();
        for (FarmingCarryItem line : needs) {
            // IN_SEED_BOX stays and counts as a shortfall; the panel words it as a check.
            if (cannotFetch(line)) {
                continue;
            }
            boolean stock = line.getQuantity() > 0;
            int wants = stock ? line.getQuantity() : 1;
            int has = bagHolds.getOrDefault(line.getItemId(), line.getCarriedCount());
            if (has < wants) {
                // Ask for the shortfall, not the whole want.
                withdraw.add(line.withQuantity(stock ? wants - has : 0));
                has = wants;
            }
            bagHolds.put(line.getItemId(), stock ? has - wants : has);
        }
        return withdraw;
    }

    /** Whether a bank cannot supply this line: the leprechaun holds it, or nobody owns it. */
    private static boolean cannotFetch(FarmingCarryItem line) {
        return line.getAvailability() == FarmingCarryItem.Availability.AT_LEPRECHAUN
                || line.getAvailability() == FarmingCarryItem.Availability.MISSING;
    }
}
