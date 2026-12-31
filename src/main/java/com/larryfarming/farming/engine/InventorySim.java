package com.larryfarming.farming.engine;

import com.larryfarming.engine.SeedBox;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.model.*;
import java.util.*;
import lombok.*;

/**
 * How full the bag gets as the trip is walked, and therefore where it has to break at a
 * bank.
 *
 * <p>Seeds stack, so a crop costs one slot of seed however many patches take it. Produce
 * does not stack, but the tool leprechaun notes it for free, so a harvest costs one slot
 * per <em>kind</em> picked. Saplings do not stack, and each leaves an empty pot behind:
 * they create nearly all the pressure. Every figure here is a game fact checked against the
 * game or the wiki.
 *
 * <p>Pure arithmetic over a list of {@link Demand}s, with no catalogue and no player state.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class InventorySim {

    private final List<Demand> stops;
    /** Slots taken by what the player carries the whole way. */
    private final int carried;
    private final boolean seedsBoxed;
    /**
     * The latest arrival whose bank is in time for what the bag lacks, or zero when no leg
     * ends for that.
     */
    private final int fetchBy;

    /** Inventory size. */
    public static final int SLOTS = 28;

    /**
     * How far off the route a bank may be and still be worth <em>offering</em>.
     *
     * <p>Set in the middle of the widest gap in the walked detour figures, so no bank sits
     * close to the line. It keeps detours such as the Fishing Guild and excludes the Ortus
     * Farm quetzal rungs, whose bank chest lies back south-west of the landing.
     */
    public static final int OFFERED_WITHIN_TILES = 75;

    /**
     * Slots kept free for produce the player has not picked yet.
     *
     * <p>A harvest is charged one slot per <em>kind</em>, which is the bag after a trip to
     * the leprechaun, not while picking. Loose produce piles up until the player notes it,
     * so free slots set the batch size between leprechaun trips.
     *
     * <p>An ultracompost herb patch yields a guaranteed minimum of six herbs before bonuses.
     * Ten clears that with room for bonus lives and leaves eighteen working slots. Yield is
     * random per life, so this is a flat floor for every patch.
     */
    public static final int HARVEST_HEADROOM = 10;

    /**
     * The most a leg may be planned to reach before a bank stop is placed.
     *
     * <p>This decides where the trip breaks; {@link #SLOTS} still decides whether an arrival
     * is possible at all. An arrival needing more than this but no more than {@code SLOTS}
     * is tight, not impossible.
     */
    public static final int WORKING_SLOTS = SLOTS - HARVEST_HEADROOM;

    /** Something carried the whole way, costing one slot from the first arrival to the last. */
    public enum Fixture {
        /** Carried every run. Nothing else digs a patch up. */
        SPADE,
        /** Left behind once Barbarian Training (15 Farming) allows bare-handed planting. */
        SEED_DIBBER,
        /**
         * Twenty-eight logs in one slot. The leprechaun will not note logs, so without a
         * basket they are dropped.
         */
        LOG_BASKET,
        /**
         * Ten thousand uses in one slot. Without it the compost is drawn from the
         * leprechaun at each farm and the bucket handed straight back, which costs a slot
         * only while standing there.
         */
        BOTTOMLESS_BUCKET,
        /**
         * Three rune types in one slot (four for the divine pouch, which costs the same).
         * Runes already stack, so the pouch saves two slots net.
         */
        RUNE_POUCH,
        /**
         * Six seed <em>kinds</em> in one slot, any quantity of each. A seventh kind costs a
         * slot like any loose seed. Holds seeds only, not saplings.
         */
        SEED_BOX,
        /**
         * Volcanic ash for Fertile Soil cast to give ultracompost. Ash stacks, so one slot
         * covers any amount.
         */
        VOLCANIC_ASH,
        /** Compost potion to lift a finished bin a tier. One slot holds up to four doses. */
        COMPOST_POTION,
        /**
         * Magic secateurs, which the packing list names whenever the player owns a pair.
         * Charged even when wielded: the same safe over-count as a worn travel item.
         */
        MAGIC_SECATEURS,
        /** One garden pie, listed once for each packed. Pies don't stack, and an eaten one leaves its dish. */
        GARDEN_PIE
    }

    /**
     * What one arrival wants out of the bag.
     *
     * <p>Sets rather than counts, because each costs one slot per <em>kind</em>: seeds
     * stack, noted produce stacks, and a farmer takes a noted payment.
     */
    @Getter
    public static final class Demand {

        private final Arrival at;
        /** Distinct seed types planted here. One slot each however many patches take one. */
        private final Set<Crop> seeds;
        /** Saplings carried in. One slot each, since saplings do not stack. */
        private final int saplings;
        /** Distinct kinds of thing picked here. One slot each, once noted. */
        private final Set<Crop> produce;
        /**
         * The fee items paid to farmers here, by item id. One slot each, since a farmer takes
         * a noted one, held until the leg's last stop to pay with it.
         */
        private final Set<Integer> protections;
        @Getter(AccessLevel.NONE)
        private final int bankTiles;
        @Getter(AccessLevel.NONE)
        private final boolean bankUpstairs;
        @Getter(AccessLevel.NONE)
        private final Bank bank;
        /**
         * Items used here, by item id. One slot each, from the bank of the leg that first
         * needs one to the end of the trip, since nothing is deposited.
         */
        private final Set<Integer> tools;
        /**
         * Items that bring the player here, by item id. Charged like {@link #getTools()},
         * but from the arrival before: the way to a bank has to be in the bag before the
         * bank is reached.
         */
        private final Set<Integer> travel;
        /** Those of {@link #getTravel()} used up on the way here. */
        private final Set<Integer> spentOnTheWay;

        /**
         * @param bankTiles     extra tiles the cheapest bank stop here costs on the route the
         *                      player is actually taking, or {@link TravelOption#UNMEASURED}
         * @param bankUpstairs  whether reaching that bank changes floor
         * @param bank          which bank those tiles were walked to, or null when unmeasured
         * @param tools        items used here, such as the axe, by item id
         * @param travel        items that bring the player here, such as the ectophial or a
         *                      stack of tablets, by item id
         * @param spentOnTheWay those of {@code travel} used up getting here, such as a
         *                      tablet. The stack leaves the bag at the last arrival that
         *                      spends one
         */
        public Demand(Arrival at, Set<Crop> seeds, int saplings, Set<Crop> produce,
                Set<Integer> protections, int bankTiles, boolean bankUpstairs, Bank bank,
                Set<Integer> tools, Set<Integer> travel, Set<Integer> spentOnTheWay) {
            this.tools = copyOf(tools);
            this.travel = copyOf(travel);
            this.spentOnTheWay = copyOf(spentOnTheWay);
            if (saplings < 0) {
                throw new IllegalArgumentException("saplings cannot be negative");
            }
            this.at = at;
            this.seeds = copyOf(seeds);
            this.saplings = saplings;
            this.produce = copyOf(produce);
            this.protections = copyOf(protections);
            this.bankTiles = bankTiles;
            this.bankUpstairs = bankUpstairs;
            this.bank = bank;
        }

        /**
         * An immutable copy, not a view: {@link InventorySim#plan} reads each demand many
         * times, so a caller mutating its set would change the answer mid-plan.
         * {@code Set.copyOf} also rejects null members up front.
         */
        private static <T> Set<T> copyOf(Set<T> set) {
            return set == null ? Collections.emptySet() : Set.copyOf(set);
        }

        /**
         * What a bank costs here, on the route this player is taking rather than on average.
         *
         * <p>Prefers the measured figure and falls back to the {@link Arrival}'s constant for
         * an unmeasured rung.
         */
        public Arrival.BankProximity getBank() {
            return bankTiles == TravelOption.UNMEASURED ? at.getBank() : Arrival.BankProximity.of(bankTiles, bankUpstairs);
        }

        /**
         * Whether that grade came from walking this player's own route.
         *
         * <p>Deciding <em>where</em> to break may use the arrival's constant. Telling the
         * player about the bank may not: the constant grades the whole arrival, not this
         * route, so only a measured figure is shown.
         */
        public boolean isBankMeasured() {
            return bankTiles != TravelOption.UNMEASURED;
        }

        /**
         * Which bank the cheapest walked rung here goes to, or null when none was walked.
         *
         * <p>Non-null only when {@link #isBankMeasured()}: the name comes off the same rung
         * as the figure.
         */
        public Bank getBankPlace() {
            // Gated here so the invariant holds for every constructor.
            return isBankMeasured() ? bank : null;
        }
    }

    /**
     * A bank the player passes on a leg without being told to stop at it.
     *
     * <p>Shown as an offer so the player can overrule the plan: they know how much they are
     * about to pick, and the sim only knows a flat reserve.
     */
    @Getter
    @AllArgsConstructor(access = AccessLevel.PACKAGE)
    public static final class Opportunity {

        /** Index of the arrival, into the list handed to {@link #plan}. */
        private final int index;
        /**
         * What the detour costs on the rung this player took, or null when it has no figure
         * (see {@link Demand#isBankMeasured()}).
         */
        private final Arrival.BankProximity cost;
        /**
         * Which bank this is, or null when the rung that reaches it has no figure.
         *
         * <p>Not {@code getBank()}: {@link Demand#getBank()} returns a grade, not a place.
         */
        private final Bank bankPlace;

        /**
         * Whether the player passes this bank between the landing and the patch, and so
         * banks on the way in, before the patches here are worked.
         *
         * <p>True wherever the rung carries a figure, because the figure is walked from the
         * landing to the bank and on to the patch. A bank graded only by its arrival could
         * lie on either side of the patch, so it is offered once the patches are worked.
         */
        public boolean isOnTheWayIn() {
            return cost != null;
        }
    }

    /**
     * One unbroken leg of the trip: what the player sets out from a bank carrying, and how
     * far they get before they need another.
     */
    @Getter
    @AllArgsConstructor(access = AccessLevel.PACKAGE)
    public static final class Leg {

        /**
         * Index of the first demand on this leg, into the list handed to {@link #plan}. The
         * leg runs to the arrival before the next leg's first, or to the trip's end.
         */
        private final int from;
        /**
         * Where the player banks before setting out, or null when nobody banks them onto
         * this leg.
         *
         * <p>Null on the first leg because the trip starts at a bank. Null on a later leg
         * means the previous leg ran out of room with no bank in reach, and
         * {@link #getOverflow()} says why.
         */
        private final Arrival bankAt;
        /**
         * What that bank costs to reach on the route the player is taking, or null when
         * nobody banks them onto this leg.
         *
         * <p>Stored rather than looked up from {@link #getBankAt()}: the same place can be a
         * free stop off one rung and a long detour off another.
         */
        private final Arrival.BankProximity bankCost;
        /**
         * Which bank that is, or null when the rung this player took to it has no figure.
         *
         * <p>Null whenever {@link #getBankCost()} is null: both come off an unmeasured rung.
         */
        private final Bank bankPlace;
        /**
         * Whether the trip stopped here sooner than the bag made it.
         *
         * <p>True when the split was moved back to reach a cheaper bank than the last one
         * the bag would have allowed. The player is told so that an early bank stop does not
         * look like a mistake.
         */
        private final boolean bankBroughtForward;
        /**
         * Whether the bag had room to go on, and the trip banks here for something the
         * player set off without.
         */
        private final boolean bankedToFetch;
        /** The fullest the bag gets on this leg, which is what had to fit. */
        private final int peakSlots;
        /**
         * Why this leg does not fit, or null when it does.
         *
         * <p>{@code getBankAt() == null && getFrom() > 0} implies this is non-null.
         */
        private final String overflow;
        /**
         * Whether the shortfall only eats into the room kept for the harvest, with every
         * item still fitting. False when nothing overflows.
         */
        private final boolean harvestRoomOnly;
        /**
         * Banks on this leg the trip is not stopping at, in the order they are passed.
         *
         * <p>Empty rather than null when there are none. Excludes the arrival this leg
         * starts from, which is where {@link #getBankAt()} already sends them.
         */
        private final List<Opportunity> passableBanks;
    }

    /**
     * Where the trip breaks, and where it could not be made to.
     *
     * <p>An overflowing leg with no bank in reach is reported on that leg, not silently
     * split, so the player can shed something or plan a second trip.
     */
    @Getter
    @AllArgsConstructor(access = AccessLevel.PACKAGE)
    public static final class Plan {

        private final List<Leg> legs;
        /**
         * The bank ahead at the first arrival, or null when it has none. Partway round, the
         * trip does not start at a bank, and this is the one the player reaches next.
         * {@link #plan} gives the bank passed on the way in; where the rung passes none, a
         * caller partway round may put in its place a bank the player already stands at.
         */
        private final Bank firstBank;
    }

    /**
     * Breaks the trip into legs that fit, banking as late as each leg allows.
     *
     * <p>Banking late avoids detours the player does not need. The trip starts at a bank,
     * so the first leg runs as far as it can.
     *
     * <p>Partway round the trip does not start at a bank, and the bag may lack something a
     * later arrival wants. The opening leg then ends at the last bank in time for it, so the
     * player fetches it there. With no bank that soon the legs stand as the bag alone cuts
     * them, and the caller sends the player to a bank first.
     *
     * @param stops every arrival being visited, in the order the circuit visits them
     * @param along what the player carries the whole way
     * @param fetchBy the latest arrival whose bank is in time for what the bag lacks, as an
     *     index into {@code stops}. Zero, or their number, ends no leg for it
     */
    public static Plan plan(List<Demand> stops, Collection<Fixture> along, int fetchBy) {
        // The seed box is charged only on a trip that plants seeds, as opposed to saplings,
        // the same condition CarryPlanner uses to list it.
        boolean seedsBoxed = along.contains(Fixture.SEED_BOX) && stops.stream().anyMatch(stop -> !stop.getSeeds().isEmpty());
        int carried = along.contains(Fixture.SEED_BOX) && !seedsBoxed ? along.size() - 1 : along.size();
        return new InventorySim(stops, carried, seedsBoxed, fetchBy).breakIntoLegs();
    }

    private Plan breakIntoLegs() {
        List<Leg> legs = new ArrayList<>();
        int from = 0;
        // These describe the next leg to be built: the iteration that chooses a cut sets
        // them one turn before that leg exists. A shortfall belongs to the leg the player
        // carries on into over-full.
        Demand bank = null;
        boolean broughtForward = false;
        boolean toFetch = false;
        String unbanked = null;
        boolean harvestRoomOnly = false;
        while (from < stops.size()) {
            // Never before `from`, so every turn advances and the loop terminates.
            int to = furthestThatFits(from);
            // The opening leg stops short of the first thing the bag lacks, where a bank
            // stands in time to fetch it.
            boolean fetches = from == 0 && fetchBy <= to && latestBankIn(1, fetchBy) > 0;
            if (fetches) {
                to = fetchBy - 1;
            }
            // One arrival alone exceeds the bag. Nothing to split, so report it. A longer leg
            // is within WORKING_SLOTS already.
            int wanted = peakOver(from, to);
            boolean impossible = wanted > SLOTS;
            boolean last = to + 1 >= stops.size();
            int latest = impossible || last ? -1 : latestBankIn(from + 1, to + 1);
            // A cut to fetch stays at the last bank in time: an earlier one would leave that
            // bank on the new leg to hand the items over, and stop the player twice.
            int cut = latest < 0 ? -1 : fetches ? latest : orAcheaperBankNoLater(from, latest);
            // A leg ends before its cut, not at `to`. The bank arrival opens the next leg,
            // since its demands come out of the bank. Ending at `to` would put arrivals on
            // two legs and charge their saplings twice.
            int end = cut < 0 ? to : cut - 1;
            String name = stops.get(from).getAt().getDisplayName();
            if (impossible) {
                // An earlier shortfall and this one can both apply; report both.
                unbanked = (unbanked == null ? "" : unbanked + " ") + name + " alone needs " + wanted + " inventory slots.";
                harvestRoomOnly = false;
            }
            // The bank's cost is null where the rung has no figure; see Demand#isBankMeasured.
            legs.add(new Leg(from, bank == null ? null : bank.getAt(), bank != null && bank.isBankMeasured() ? bank.getBank() : null,
                    bank == null ? null : bank.getBankPlace(), broughtForward, toFetch, peakOver(from, end), unbanked, harvestRoomOnly,
                    passableBanksIn(from, end)));
            unbanked = null;
            harvestRoomOnly = false;
            if (cut < 0 && !impossible && !last) {
                // The next arrival does not fit and no bank is in reach. Name both ends.
                // Exceeding SLOTS is a real shortfall. Eating into the harvest reserve only
                // means picking less, and must not be reported as a full bag.
                harvestRoomOnly = peakOver(from, to + 1) <= SLOTS;
                String full = stops.get(to + 1).getAt().getDisplayName();
                unbanked = (harvestRoomOnly ? "Your inventory has no room left for the harvest at " : "Your inventory fills at ")
                        + full + ". No bank lies between " + name + " and " + full + ".";
            }
            from = end + 1;
            bank = cut < 0 ? null : stops.get(cut);
            broughtForward = cut < latest;
            toFetch = fetches;
        }
        // Only the first arrival: from -1, since passableBanksIn skips the one it starts from.
        List<Opportunity> first = passableBanksIn(-1, stops.isEmpty() ? -1 : 0);
        return new Plan(legs, first.isEmpty() ? null : first.get(0).getBankPlace());
    }

    /**
     * The last arrival this leg can reach before the bag is fuller than it holds.
     *
     * <p>Never before {@code from}. A first arrival over {@link #WORKING_SLOTS} on its own but
     * within {@link #SLOTS} is tight, not impossible, so it is a leg of one. A longer leg is
     * never less full, so the search can stop at the first that does not fit.
     */
    private int furthestThatFits(int from) {
        int to = from;
        while (to + 1 < stops.size() && peakOver(from, to + 1) <= WORKING_SLOTS) {
            to++;
        }
        return to;
    }

    /**
     * The fullest the bag gets over one leg, walked rather than counted.
     *
     * <p>Order matters: seeds and payments leave as they are spent, and produce arrives as
     * it is picked. Within one arrival the harvest comes first, because a patch must be
     * emptied before it takes a seed.
     */
    private int peakOver(int from, int to) {
        // Withdrawn before setting out: one slot per kind, for the whole leg's worth. A
        // planted sapling leaves its empty pot in the bag, so each costs its slot the whole
        // leg, planted or not. Barbarian Training can destroy the pot, but the player can
        // turn that setting off and nothing reports it. Assuming the pots gone would plan
        // legs that overflow in the field; assuming they stay costs at most a spare bank stop.
        Set<Crop> seedsLeft = EnumSet.noneOf(Crop.class);
        int saplings = 0;
        for (int i = from; i <= to; i++) {
            seedsLeft.addAll(stops.get(i).getSeeds());
            saplings += stops.get(i).getSaplings();
        }
        Set<Integer> paymentsLeft = paymentsFrom(from, to);

        List<Integer> itemsGoneAt = itemsGoneAt(to);
        Set<Crop> picked = EnumSet.noneOf(Crop.class);
        // Setting off: from the trip's starting bank on the opening leg, otherwise from the
        // bank at the leg's first arrival, reached already.
        int peak = carried + itemsHeldAt(itemsGoneAt, from == 0 ? -1 : from) + seedSlots(seedsLeft.size())
                + paymentsLeft.size() + saplings;
        for (int i = from; i <= to; i++) {
            Demand stop = stops.get(i);
            // Peak read after picking and before spending: the fullest moment at an arrival
            // is the harvest in hand with this stop's seed and payment still held.
            picked.addAll(stop.getProduce());
            peak = Math.max(peak, carried + itemsHeldAt(itemsGoneAt, i) + seedSlots(seedsLeft.size())
                    + paymentsLeft.size() + saplings + picked.size());

            // Spent on the way out. Nothing below raises the total, so the peak is not re-read.
            seedsLeft.removeAll(stop.getSeeds());
            paymentsLeft = paymentsFrom(i + 1, to);
        }
        return peak;
    }

    /** The fee items paid from stop {@code from} to stop {@code to}: a stack stays until its last fee. */
    private Set<Integer> paymentsFrom(int from, int to) {
        Set<Integer> fees = new HashSet<>();
        for (int i = from; i <= to; i++) {
            fees.addAll(stops.get(i).getProtections());
        }
        return fees;
    }

    /**
     * The tools and travel items in the bag on a leg, one slot each.
     *
     * <p>Each comes out at the bank of the leg that first needs it, as the seeds do, and
     * stays to the end of the trip, because nothing is deposited. A travel item is needed
     * from the arrival before the one it reaches. A stack of tablets alone leaves the bag,
     * at the last arrival this leg's withdrawal reaches: each bank fetches only its own
     * stretch's tablets, so a later use comes out of a later bank.
     *
     * @return each item a leg ending at {@code to} has withdrawn by its end, as the arrival
     *     it is gone at
     */
    private List<Integer> itemsGoneAt(int to) {
        Map<Integer, Integer> firstNeeded = new HashMap<>();
        Map<Integer, Integer> lastSpent = new HashMap<>();
        for (int i = 0; i < stops.size(); i++) {
            Demand stop = stops.get(i);
            for (int item : stop.getTools()) {
                firstNeeded.merge(item, i, Math::min);
            }
            for (int item : stop.getTravel()) {
                firstNeeded.merge(item, Math.max(0, i - 1), Math::min);
            }
            // Up to the arrival after the leg, whose tablet is spent reaching the next
            // bank. Tablets for beyond it are fetched there.
            if (i <= to + 1) {
                for (int item : stop.getSpentOnTheWay()) {
                    lastSpent.merge(item, i, Math::max);
                }
            }
        }
        List<Integer> goneAt = new ArrayList<>();
        for (Map.Entry<Integer, Integer> needed : firstNeeded.entrySet()) {
            if (needed.getValue() <= to) {
                goneAt.add(lastSpent.getOrDefault(needed.getKey(), Integer.MAX_VALUE));
            }
        }
        return goneAt;
    }

    /** How many of those items are in the bag while standing at this arrival, -1 for the first bank. */
    private static int itemsHeldAt(List<Integer> goneAt, int arrival) {
        return (int) goneAt.stream().filter(gone -> gone > arrival).count();
    }

    /**
     * What a leg's seed kinds cost in slots. With the box along, only kinds beyond
     * {@link SeedBox#KINDS_HELD} cost a slot; the box's own slot is charged with the fixtures.
     */
    private int seedSlots(int kinds) {
        return seedsBoxed ? Math.max(0, kinds - SeedBox.KINDS_HELD) : kinds;
    }

    /**
     * The latest arrival in this window the player can bank at, or -1 when none can.
     *
     * <p>Latest rather than cheapest, so the leg count stays minimal; a {@code FAR} bank
     * still counts. {@link #orAcheaperBankNoLater} then moves the cut to a cheaper bank
     * where that costs no extra leg. An arrival whose bank grades {@code NONE} is never a
     * candidate.
     */
    private int latestBankIn(int from, int to) {
        for (int i = to; i >= from; i--) {
            if (stops.get(i).getBank() != Arrival.BankProximity.NONE) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Every bank on a leg the trip is walking past.
     *
     * <p>Starts at {@code from + 1}: the leg's first arrival is where it was banked onto (or,
     * on the opening leg, the trip's starting bank).
     *
     * <p>Unmeasured rungs come back with a null cost rather than being dropped.
     *
     * <p>Not gated on how full the bag is. These rows are offers: banking is convenient when
     * passing, and the player judges whether to take one.
     *
     * <p>Only banks the trip genuinely walks past are offered. A measured route is judged on
     * its walked tiles, the floor change included, against {@link #OFFERED_WITHIN_TILES}.
     * Offering a bank needs the figure, not the grade: the {@code FAR} grade spans banks on the
     * way and banks that are an errand, and choosing where the trip breaks can work in grades.
     * An unmeasured bank is offered only when the arrival's constant says it is on the way,
     * because that constant grades the whole arrival.
     *
     * <p>This narrows only what is <em>offered</em>. A forced break still uses
     * {@link #latestBankIn}, which may pick a real detour.
     */
    private List<Opportunity> passableBanksIn(int from, int to) {
        List<Opportunity> passed = new ArrayList<>();
        for (int i = from + 1; i <= to; i++) {
            Demand stop = stops.get(i);
            if (stop.isBankMeasured() ? Arrival.BankProximity.costInTiles(stop.bankTiles, stop.bankUpstairs) <= OFFERED_WITHIN_TILES
                    : stop.getBank().onTheWay()) {
                passed.add(new Opportunity(i, stop.isBankMeasured() ? stop.getBank() : null, stop.getBankPlace()));
            }
        }
        return List.copyOf(passed);
    }

    /**
     * The same cut, moved back to a better bank when moving it costs the trip nothing.
     *
     * <p>{@link #latestBankIn} minimises the number of legs and ignores walking cost. This
     * moves the cut to an earlier, cheaper bank <b>as long as the trip does not gain a leg
     * by cutting sooner</b>.
     *
     * <p>Only a strictly better <em>grade</em> moves the cut, never a few tiles inside one.
     * Grades exist for measured and unmeasured rungs alike, so both compare on equal terms.
     * Ties keep the later arrival.
     */
    private int orAcheaperBankNoLater(int from, int cut) {
        Arrival.BankProximity best = stops.get(cut).getBank();
        if (best == Arrival.BankProximity.AT_ARRIVAL) {
            return cut;
        }
        int allowed = legsFrom(cut);
        int chosen = cut;
        for (int i = cut - 1; i > from; i--) {
            Arrival.BankProximity here = stops.get(i).getBank();
            if (here.compareTo(best) < 0 && legsFrom(i) <= allowed) {
                best = here;
                chosen = i;
            }
        }
        return chosen;
    }

    /**
     * How many legs the rest of the trip takes from here, cutting as late as it can.
     *
     * <p>The yardstick for {@link #orAcheaperBankNoLater}. Deliberately the plain
     * latest-bank walk, not a recursive copy of the caller, so it terminates and is
     * deterministic. Latest-bank cutting gives the minimal count.
     */
    private int legsFrom(int start) {
        int legs = 0;
        int from = start;
        while (from < stops.size()) {
            int to = furthestThatFits(from);
            legs++;
            if (to + 1 >= stops.size()) {
                break;
            }
            int cut = latestBankIn(from + 1, to + 1);
            from = cut < 0 ? to + 1 : cut;
        }
        return legs;
    }
}
