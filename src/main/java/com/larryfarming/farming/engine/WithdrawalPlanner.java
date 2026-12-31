package com.larryfarming.farming.engine;

import com.larryfarming.engine.ItemCounts;
import com.larryfarming.engine.RunePouch;
import com.larryfarming.engine.SeedBox;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.CropData;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.detection.CapabilityResolver;
import com.larryfarming.farming.detection.RunePurse;
import com.larryfarming.farming.model.Arrival;
import com.larryfarming.farming.model.Bank;
import com.larryfarming.model.ItemStack;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.FarmingCarryItem;
import java.util.*;
import java.util.function.Predicate;
import java.util.stream.Collectors;
import lombok.*;
import net.runelite.api.gameval.ItemID;

/**
 * What to take out of the bank at each stop, for the stretch to the next one, and the
 * stretch after it where the bag has room.
 *
 * <p>The packing list answers "what does this trip need" once, before the player leaves, so it
 * fills the bag with things for stops far ahead. Every bank the bag simulation prescribes is a
 * chance to fetch the next thing instead.
 *
 * <p><b>A bank the trip only passes is a chance to fetch partway round</b>, where the player
 * set off without something and no bank lies ahead of it on its leg: otherwise its items come
 * out of the bank before it, in one visit. It counts only while the panel draws it. A long
 * detour gives way to a bank on the way further along the leg.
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

    /** What the first bank hands over for the whole trip: the empty buckets and the garden pies. */
    private static final Set<Integer> UP_FRONT = Set.of(ItemID.BUCKET_EMPTY, ItemID.Cert.BUCKET_EMPTY, ItemID.GARDEN_PIE);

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
         * quantity, since they all come out up front, and the second leg's lines count where
         * the first bank hands them over. Empty when no later bank splits the trip, where the
         * whole packing list is the first stretch, and once underway.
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
     * @param trip the trip the bag was planned over
     * @param underway whether the player is partway round. The starting chance then stands
     *     for the next bank they reach rather than the one they pack at, so it keeps its
     *     list even with no bank after it
     * @param fetchBy what {@link Trip#fetchBy} answered, read only partway round
     */
    static Withdrawals forBankStops(InventorySim.Plan bag, Trip trip, boolean underway, int fetchBy) {
        List<Chance> chances = bankStopsIn(bag, !trip.inputs.isOfferedBanksHidden(), underway);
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
        // The whole trip's packing list.
        trip.purse.refill();
        List<FarmingCarryItem> whole = trip.needsOf(0, trip.made.size() - 1, false);
        List<FarmingCarryItem> boxed = seedsForTheWholeTripUpFront(trip, whole, bagHolds, boxedLines);
        trip.purse.refill();
        // The empty buckets are one noted stack in one slot, decided on every bin the trip
        // reaches, so they come out whole at the first bank and no stretch asks for its own.
        // So do the garden pies, each two bites long: a stretch alone can't tell that the one
        // before it leaves half a pie.
        List<FarmingCarryItem> upFront = whole.stream().filter(line -> UP_FRONT.contains(line.getItemId())).collect(Collectors.toList());
        // How many of each rune a pouch owner casts from the chance being walked onwards, for
        // the runes the bank can supply, and whether a bank has handed them over.
        Map<Integer, Integer> runesLeft = !ItemCounts.ownsAny(trip.state, RunePouch.POUCH_ITEM_IDS) ? Map.of() : whole.stream()
                .filter(line -> line.getKind() == FarmingCarryItem.Kind.RUNES && !cannotFetch(line))
                .collect(Collectors.toMap(FarmingCarryItem::getItemId, FarmingCarryItem::getQuantity));
        boolean runesOut = false;
        List<FarmingCarryItem> start = List.of();
        List<FarmingCarryItem> firstStretch = List.of();
        Map<Integer, List<FarmingCarryItem>> atLeg = new LinkedHashMap<>();
        Map<Integer, List<FarmingCarryItem>> offeredAt = new LinkedHashMap<>();
        // The row a stack already in the bag is topped up at: the bank packed at, or partway
        // round the first with something to hand over.
        List<FarmingCarryItem> opened = null;
        // The row that first hands over each item, where a later row's noted fee joins its stack.
        Map<Integer, List<FarmingCarryItem>> feeTakenAt = new HashMap<>();
        for (int index = 0; index < chances.size(); index++) {
            Chance chance = chances.get(index);
            // Up to the next chance to fetch, which is not always the next leg: a leg with no
            // bank adds no chance, so its arrivals are packed for at the last bank before it.
            Chance next = index + 1 < chances.size() ? chances.get(index + 1) : null;
            int lastArrival = next != null ? next.firstArrival - 1 : trip.made.size() - 1;
            // A bank met on the way in stands at the arrival it packs for first, so the
            // player reaches it carrying the way there from the stretch before.
            boolean starting = chance.leg < 0 && chance.arrival < 0;
            List<FarmingCarryItem> needs = new ArrayList<>(trip.needsOf(chance.firstArrival, lastArrival, chance.onTheWayIn));
            needs.removeIf(line -> UP_FRONT.contains(line.getItemId()));
            if (starting) {
                needs.addAll(upFront);
            }
            if (next != null && next.onTheWayIn) {
                mergeInto(needs, CarryPlanner.travelFor(StopPlan.pick(trip.plans, trip.made.get(next.firstArrival)),
                        trip.state, trip.resolver, trip.purse));
            }
            // In a rune pouch the runes cost no slot, so one bank hands over all the rest of
            // the trip casts and no later one names a rune: the first bank, or partway round
            // the first whose stretch is short of one, so runes for later send nobody to a
            // bank at once. Loose stacks keep the per-stretch schedule, which saves their slots,
            // and so does a rune the bank is short of, which each stretch then names.
            List<FarmingCarryItem> runesHere = needs.stream().filter(line -> line.getKind() == FarmingCarryItem.Kind.RUNES
                    && runesLeft.containsKey(line.getItemId())).collect(Collectors.toList());
            if (!runesOut && underway && runesHere.stream()
                    .allMatch(line -> bagHolds.getOrDefault(line.getItemId(), line.getCarriedCount()) >= line.getQuantity())) {
                runesHere.forEach(line -> runesLeft.merge(line.getItemId(), -line.getQuantity(), Integer::sum));
            } else {
                needs.removeAll(runesHere);
                if (!runesOut) {
                    whole.stream().filter(line -> runesLeft.getOrDefault(line.getItemId(), 0) > 0)
                            .forEach(line -> needs.add(line.withQuantity(runesLeft.get(line.getItemId()))));
                    runesOut = true;
                }
            }
            List<FarmingCarryItem> take = shortfallOn(needs, bagHolds);
            // A player who set off with the runes loose needs no bank for the pouch alone. It
            // stays unfetched, so a later bank that hands over runes still names it.
            if (underway && take.stream().noneMatch(line -> line.getKind() == FarmingCarryItem.Kind.RUNES)
                    && take.removeIf(line -> RunePouch.POUCH_ITEM_IDS.contains(line.getItemId()))) {
                bagHolds.keySet().removeAll(RunePouch.POUCH_ITEM_IDS);
            }
            // The trip's seeds lead the starting row, above the routine tools. Partway round
            // they wait for the first bank that hands something over, or the last one in
            // time for them, so a seed for a later stop sends nobody to a bank at once.
            if (!underway || !take.isEmpty() || next == null || next.firstArrival > fetchBy) {
                take.addAll(0, boxed);
                boxed = List.of();
            }
            // Underway the starting chance stands for the next bank, not the first stretch.
            if (starting && !underway) {
                // The first stretch's lines with each boxed seed at the whole trip's
                // count, in place of the stretch's own line for it.
                Set<Integer> boxedIds = boxedLines.stream().map(FarmingCarryItem::getItemId).collect(Collectors.toSet());
                firstStretch = new ArrayList<>(boxedLines);
                needs.stream().filter(line -> !boxedIds.contains(line.getItemId())).forEach(firstStretch::add);
                // Before setting off, the bank the player has open is the one they pack at.
                opened = take;
            }
            // A noted fee is one stack in one slot however many it holds, so the first bank to
            // hand any over hands over the whole trip's and this one asks for nothing more.
            // A stack already in the bag is topped up at the first bank the player opens.
            for (FarmingCarryItem line : List.copyOf(take)) {
                List<FarmingCarryItem> first = line.getNote().startsWith("Noted")
                        ? feeTakenAt.getOrDefault(line.getItemId(), line.getCarriedCount() > 0 ? opened : null) : null;
                if (first != null) {
                    take.remove(line);
                    mergeInto(first, List.of(line));
                } else {
                    feeTakenAt.putIfAbsent(line.getItemId(), take);
                }
            }
            if (starting) {
                start = take;
            }
            if (take.isEmpty()) {
                continue;
            }
            if (underway && opened == null) {
                opened = take;
            }
            if (chance.leg >= 0) {
                atLeg.put(chance.leg, take);
            } else if (!starting) {
                offeredAt.put(chance.arrival, take);
            }
        }
        List<FarmingCarryItem> deposits = List.of();
        boolean urgent = false;
        // A bank the player stops at also hands over the next leg's list while its own leg's
        // fullest bag has room for it in half the harvest headroom: a few lines saved from a
        // second bank cost a picking that pauses to note sooner, never a full bag. The bank
        // packed at decides it before setting off too, so a list that fits then is packed then.
        // Partway round the starting row takes part when it has a list of its own, or the player
        // stands at its bank: its own lines go as they are withdrawn, and the rest must not go
        // back. At the next stop's patches the player is past that bank, even in its map region.
        List<InventorySim.Leg> legs = bag.getLegs();
        Bank ahead = bag.getFirstBank();
        Integer region = trip.state.getRegionId();
        boolean atBank = ahead != null && ahead.isIn(region) && !FarmingCatalogue.regionsAt(
                trip.plans.get(trip.made.get(0).get(0)).getStop().getArrival()).contains(region);
        for (int leg = 0; leg + 1 < legs.size(); leg++) {
            List<FarmingCarryItem> here = leg > 0 ? atLeg.get(leg)
                    : !underway || ahead != null && (atBank || !start.isEmpty()) ? start : null;
            List<FarmingCarryItem> later = atLeg.get(leg + 1);
            if (here == null || later == null || legs.get(leg).getPeakSlots() + DepositPlanner.slotsFor(later, trip.state)
                    > InventorySim.SLOTS - InventorySim.HARVEST_HEADROOM / 2) {
                continue;
            }
            atLeg.remove(leg + 1);
            if (here.isEmpty()) {
                start = later;
            } else {
                mergeInto(here, later);
            }
        }
        // The packing list's "now" half draws the first stretch, not the row. A line the row
        // names counts there as what the row asks for plus what the bag holds: the shortfall is
        // against the bag as it is, and a count the bag only partly covers is not settled.
        if (!underway) {
            for (FarmingCarryItem row : start) {
                firstStretch.removeIf(line -> line.getItemId() == row.getItemId());
                firstStretch.add(row.withQuantity(row.getQuantity() > 0 ? row.getQuantity() + row.getCarriedCount() : 0)
                        .withAvailability(row.getAvailability() == FarmingCarryItem.Availability.CARRIED
                                ? FarmingCarryItem.Availability.BANKED : row.getAvailability()));
            }
        }
        if (underway) {
            // Which bank comes next is not known, so the whole remaining trip counts as after
            // it: an item a stop before that bank uses stays too, the safe way.
            // A later bank is a prescribed one, which the opening leg never has, or one the panel
            // draws on the way. A long detour is a bank the player may skip, so it does not count.
            deposits = DepositPlanner.atNextBank(trip.state, trip.inputs.getPackedThisTrip(), whole,
                    bag.getLegs().stream().noneMatch(leg -> leg.getBankAt() != null || !trip.inputs.isOfferedBanksHidden()
                            && leg.getPassableBanks().stream().anyMatch(passed -> passed.getCost() != Arrival.BankProximity.FAR)));
            urgent = !deposits.isEmpty() && DepositPlanner.bagWouldFill(trip.state, start);
        }
        return new Withdrawals(start, atLeg, offeredAt, firstStretch, deposits, urgent);
    }

    /**
     * The trip's seeds, taken in one go at one bank, when a seed box makes that free: the
     * first before setting off, and partway round the one {@link #forBankStops} leaves them to.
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
    private static List<FarmingCarryItem> seedsForTheWholeTripUpFront(Trip trip, List<FarmingCarryItem> whole,
            Map<Integer, Integer> bagHolds, List<FarmingCarryItem> boxedLines) {
        PlayerState state = trip.state;
        if (!SeedBox.carried(state)) {
            return List.of();
        }
        // What a bank cannot supply is skipped as in shortfallOn: nothing to fetch.
        List<FarmingCarryItem> boxable = whole.stream().filter(line -> line.getKind() == FarmingCarryItem.Kind.SEED
                && CropData.boxesAsAseed(line.getItemId()) && !cannotFetch(line)).collect(Collectors.toList());
        Set<Integer> types = boxable.stream().map(FarmingCarryItem::getItemId).collect(Collectors.toCollection(LinkedHashSet::new));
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
        loose.sort(Comparator.comparingInt(kind -> -lastPlanted.getOrDefault(kind, -1)));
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
     * them: the prescribed banks, and partway round the first offered one on a leg with no
     * bank ahead of it.
     *
     * <p>A prescribed bank, and an offered bank on the way in, are spliced <em>before</em>
     * their arrival and pack for it. An offered bank graded only by its arrival is spliced
     * <em>after</em> it and packs from the next. So that offer at arrival five and a
     * prescribed stop opening at arrival six both begin packing at six, offer first. The offer
     * then covers an empty stretch and says nothing, and the prescribed bank carries the list.
     *
     * @param offered whether the walkthrough draws the banks the route only passes. A row
     *     the player never sees is no chance to fetch, so its stretch joins the one before.
     *     Every offer is skipped before setting off
     * @param underway whether the player is partway round, when an offer counts unless its
     *     leg has a bank ahead of it
     */
    private static List<Chance> bankStopsIn(InventorySim.Plan bag, boolean offered, boolean underway) {
        List<Chance> chances = new ArrayList<>();
        for (int index = 0; index < bag.getLegs().size(); index++) {
            InventorySim.Leg leg = bag.getLegs().get(index);
            // Whether this leg has a bank ahead of the offers on it: the one that opens it, or
            // on the opening leg the trip's first bank. An offer's list never moves to another
            // leg's bank: the bag was fitted per leg, and that bank's leg may not hold it.
            boolean ahead = index == 0 ? bag.getFirstBank() != null : leg.getBankAt() != null;
            boolean detourAhead = false;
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
                // An offered bank is no place to send the player for something they could
                // have packed: its items come out of the bank before it instead, in one
                // visit. The row still stands as an offer. Partway round, the bank before it
                // may be behind the player, so it gives up its list only to a bank ahead on
                // its leg, and keeps it where there is none. A long detour is not ahead of a
                // bank on the way: that one takes the list from where it stands.
                boolean detour = passed.getCost() == Arrival.BankProximity.FAR;
                if (!underway || ahead || detour && detourAhead) {
                    continue;
                }
                detourAhead = true;
                ahead = !detour;
                chances.add(passed.isOnTheWayIn() ? new Chance(passed.getIndex(), -1, passed.getIndex(), true)
                        : new Chance(passed.getIndex() + 1, -1, passed.getIndex(), false));
            }
        }
        // In the sim's walk order, which is by where each starts packing. A bank after an
        // arrival and the bank that opens the next leg start at the same one, offer first.
        return chances;
    }

    /** The trip being split into stretches, which every stretch's packing list reads. */
    @Value
    static class Trip {
        /**
         * The arrivals the bag was planned over, each a list of positions in {@code plans}: the
         * list handed to {@code InventoryDemands.forTrip}, since a leg's ends and an offer's index
         * are positions in it.
         */
        List<List<Integer>> made;
        List<StopPlan> plans;
        List<List<Crop>> cropFor;
        PlayerState state;
        CapabilityResolver resolver;
        FarmingInputs inputs;
        /** Pays for the casts, with the runes the packing list names. */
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

        /**
         * The latest arrival whose bank is in time for everything the bag lacks, for a player
         * partway round, as an index into {@code made}.
         *
         * <p>That is the first stop that wants something the player does not carry, or the stop
         * before it when the thing is the way there: a bank at an arrival opens only once the
         * player has landed. Zero when the next stop already wants it, and the number of
         * arrivals when the bag lacks nothing.
         *
         * <p>Walked arrival by arrival against one picture of the bag, as the bank rows are:
         * a planting spends its seed and a fee its stack, so a later stop finds them gone.
         * Empty buckets, garden pies and a rune pouch alone decide nothing here. The starting
         * row asks for the buckets and the pies, and the pouch waits for a bank that hands over runes.
         */
        int fetchBy() {
            Set<Integer> unasked = new HashSet<>(RunePouch.POUCH_ITEM_IDS);
            unasked.addAll(UP_FRONT);
            Map<Integer, Integer> bagHolds = new HashMap<>();
            purse.refill();
            Predicate<List<FarmingCarryItem>> lacking = needs -> shortfallOn(needs, bagHolds).stream()
                    .anyMatch(line -> !unasked.contains(line.getItemId()));
            for (int arrival = 0; arrival < made.size(); arrival++) {
                // The way there first: it has to be in the bag before the arrival's own bank opens.
                if (lacking.test(CarryPlanner.travelFor(StopPlan.pick(plans, made.get(arrival)), state, resolver, purse))) {
                    return Math.max(0, arrival - 1);
                }
                if (lacking.test(needsOf(arrival, arrival, true))) {
                    return arrival;
                }
            }
            return made.size();
        }
    }

    /**
     * Adds {@code more} to {@code needs} in place, one line per item: the way to the next bank
     * to a stretch's needs, or the fees that top up its stacks to a bank row.
     *
     * <p>Merged rather than appended, because {@link #shortfallOn} walks lines in order: a
     * tablet used in the stretch and again to reach the bank would come out as two
     * withdrawals of one item. Stock counts add up; a tool stays one line.
     */
    private static void mergeInto(List<FarmingCarryItem> needs, List<FarmingCarryItem> more) {
        if (more.isEmpty()) {
            return;
        }
        Map<Integer, FarmingCarryItem> byItem = new LinkedHashMap<>();
        for (FarmingCarryItem line : needs) {
            byItem.put(line.getItemId(), line);
        }
        for (FarmingCarryItem line : more) {
            // A counted line outranks a named one, so its count is not lost. A note explains one
            // half's count, so the sum keeps it only if both agree: a gardener's fee plus a fare
            // is not "to have a tree cleared".
            byItem.merge(line.getItemId(), line, (already, extra) -> already.getQuantity() > 0
                    ? already.withQuantity(already.getQuantity() + extra.getQuantity())
                            .withNote(Objects.equals(already.getNote(), extra.getNote()) ? already.getNote() : "")
                    : extra.getQuantity() > 0 ? extra : already);
        }
        needs.clear();
        needs.addAll(byItem.values());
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
