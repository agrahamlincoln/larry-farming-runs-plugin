package com.larryfarming.farming.detection;

import net.runelite.api.gameval.ItemID;
import com.larryfarming.engine.ItemCounts;
import com.larryfarming.farming.catalogue.CarryItems;
import com.larryfarming.farming.catalogue.Teleports;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.ItemStack;
import com.larryfarming.model.PlayerState;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Notices a teleport spent on the way to the next stop, so the plan stops asking for it.
 *
 * <p>The cast takes the runes, the tablet or a ring's last charge out of the bag before the
 * player lands. Without this watch, the next plan would see them gone and send the player to
 * the bank for more, all the way from the landing to the patch.
 *
 * <p><b>Spent, then landed.</b> A tick whose losses match one teleport's whole cost marks
 * it spent at once, so the bank row never flashes the runes back while the player is in the
 * air. Losses that fit several count only when they pay in full for the spell the plan asked
 * for. The player must then land: a jump to a region that does not border the last one within
 * {@link #LANDING_TICKS}. Runes or a ring that leave without one went somewhere else, and the
 * mark is dropped.
 *
 * <p><b>Paid until the stop is worked.</b> Once landed, the teleport stays paid while the
 * plan's next stop is the one it was cast for, or that stop's route lands where the cast
 * did while the player is still in or beside the region it landed in. A player who has
 * walked off to a patch is no longer where the cast put them, so the next stop prices its
 * own way there. A route can go on from the landing by a glider or a fairy ring, which a
 * jump alone would read as a second teleport. Another spent teleport replaces the mark, the
 * trip ending forgets it, and {@link #MAX_TICKS} ends one the player wandered off from.
 *
 * <p>Losses in a tick when the bank changed are never a teleport: that is the player
 * banking.
 *
 * <p>No RuneLite types.
 */
public final class TravelWatch {

    /**
     * A teleport lands three or four ticks after its cast, a minigame teleport 22 and a home
     * teleport up to 25. Thirty allows for lag.
     */
    static final int LANDING_TICKS = 30;

    /** Ten minutes. No stop is that far from the place its teleport lands. */
    static final int MAX_TICKS = 1000;

    private static final Set<Rune> ELEMENTAL = EnumSet.of(Rune.AIR, Rune.WATER, Rune.EARTH, Rune.FIRE);

    /**
     * Teleports used without leaving the bag: a minigame or home teleport, a scroll read from
     * the book, and those the game counts by the day, whose last use still pays for its stop.
     */
    private static final List<Capability> IN_PLACE = Arrays.stream(Capability.values())
            .filter(capability -> CapabilitySources.hasCooldown(capability) || CapabilitySources.isStoredInBook(capability)
                    || CapabilitySources.USES_SPENT_BY_VARBIT.containsValue(capability))
            .collect(Collectors.toList());

    private Map<Integer, Integer> carriedBefore;
    /** Each of {@link #IN_PLACE}'s {@link CapabilitySources#useMark}, as last read. */
    private long[] usesBefore;
    private List<ItemStack> bankBefore;
    private Integer regionBefore;

    private TravelTaken spent = TravelTaken.NONE;
    /** The arrival the teleport pays for: the next one when it was spent, or a later one whose route lands where the cast did. */
    private String spentFor;
    private int ticksSinceSpent;
    private boolean landed;
    /**
     * The region the teleport landed in: non-null exactly while {@link #landed} is true. A tick
     * with no region reads as away from it, so the mark never moves on to another stop
     * unchecked.
     */
    private Integer landedIn;
    /** The arrival a fare was paid on the way to, until another stop is next. */
    private String farePaidFor;
    private int coinsBefore;

    /** The teleport spent and the fare paid on the way to the next stop, or {@link TravelTaken#NONE}. */
    public TravelTaken taken() {
        return spent.withFareFor(farePaidFor);
    }

    /** The arrival the teleport was spent for, or null with none spent. */
    public String takenFor() {
        return spentFor;
    }

    /** Forget the teleport and every reading, as at logout. */
    public void clear() {
        forget();
        farePaidFor = null;
        coinsBefore = 0;
        carriedBefore = null;
        usesBefore = null;
        bankBefore = null;
        regionBefore = null;
    }

    /**
     * One game tick.
     *
     * @param heading the arrival the plan sends the player to next, or null for none
     * @param landing where that stop's route lands, or null for a route taken on an item.
     *     A teleport spent for one stop stays paid for the next while this is its place and
     *     the player is in or beside the region it landed in: the Falador park tree and the
     *     Falador farm are a walk apart, not two casts
     * @param patchRegions the map regions of that stop's patches
     * @param coinsAsked the coins the packing list asks for, which no fare exceeds
     * @return whether {@link #taken()} or {@link #takenFor()} changed
     */
    public boolean tick(PlayerState state, String heading, Destination landing, Set<Integer> patchRegions, int coinsAsked) {
        TravelTaken was = taken();
        String wasFor = spentFor;
        // What the player has on them of every rune, tablet and travel item a route can spend.
        Map<Integer, Integer> carried = new HashMap<>();
        for (int id : WATCHED) {
            int held = ItemCounts.countCarried(state, id);
            if (held > 0) {
                carried.put(id, held);
            }
        }
        Integer region = state.getRegionId();
        boolean jumped = regionBefore != null && region != null && !bordering(regionBefore, region);
        boolean banked = bankBefore != null && state.getBank() != bankBefore;

        if (!spent.isNone()) {
            ticksSinceSpent++;
            boolean movedOn = !stillPaidFor(heading, landing, region);
            if (!landed && jumped) {
                landed = true;
                landedIn = region;
            } else if (!landed && ticksSinceSpent > LANDING_TICKS || movedOn || ticksSinceSpent > MAX_TICKS) {
                forget();
            }
        }
        TravelTaken now = carriedBefore != null && !banked ? spentBetween(carriedBefore, carried, landing) : TravelTaken.NONE;
        // These take nothing from the bag: a cooldown starting, the book holding one scroll
        // fewer, or a day's use counted, is the cast. Scrolls taken out of the book land in the bag instead.
        long[] uses = IN_PLACE.stream().mapToLong(capability -> CapabilitySources.useMark(capability, state)).toArray();
        for (int i = 0; usesBefore != null && i < uses.length; i++) {
            if (uses[i] > usesBefore[i] && !cameIntoTheBag(IN_PLACE.get(i), carried)) {
                now = TravelTaken.using(IN_PLACE.get(i));
            }
        }
        if (!now.isNone()) {
            spent = now;
            spentFor = heading;
            ticksSinceSpent = 0;
            landed = jumped;
            landedIn = jumped ? region : null;
        }
        // One cooldown serves many places (Castle Wars by Grouping, the Lunar home): only a
        // landing beside the stop's patches was the cast for it.
        if (landed && spent.getItems().stream().anyMatch(CapabilitySources::hasCooldown)
                && patchRegions.stream().noneMatch(patch -> bordering(patch, landedIn))) {
            forget();
        }
        // The Hunter cape's Feldip and Wilderness teleports share one daily count, and only the
        // first is on a route. The Wilderness starts at y 3520, the 55th row of regions.
        if (landed && spent.used(Capability.HUNTER_CAPE_FELDIP) && (landedIn & 0xFF) >= 55) {
            forget();
        }

        // Coins that leave on the way, with no bank open, pay a fare: a gardener is paid at
        // the patches, where no fare is owed any more. More than the list asks for was
        // spent on something else.
        int coins = ItemCounts.countCarried(state, ItemID.COINS);
        if (!Objects.equals(heading, farePaidFor)) {
            farePaidFor = null;
        }
        if (coins < coinsBefore && coinsBefore - coins <= coinsAsked && !banked && heading != null && !patchRegions.contains(region)) {
            farePaidFor = heading;
        }
        coinsBefore = coins;
        usesBefore = uses;
        carriedBefore = carried;
        bankBefore = state.getBank();
        regionBefore = region;
        return !taken().equals(was) || !Objects.equals(spentFor, wasFor);
    }

    /**
     * Judges the mark again against the next stop of a plan built this tick, with no tick
     * counted. {@link #tick} judged it against the stop on screen, before the plan was built.
     * A stop the mark no longer pays for prices its own teleport in that same tick's plan.
     *
     * @return whether the mark went
     */
    public boolean retarget(PlayerState state, String heading, Destination landing) {
        if (spent.isNone() || stillPaidFor(heading, landing, state.getRegionId())) {
            return false;
        }
        forget();
        return true;
    }

    /**
     * Whether the mark still pays for this next stop. It moves the mark on to that stop when
     * the stop's route lands where the cast did and the player is still in the air, or in or
     * beside the region it landed in.
     */
    private boolean stillPaidFor(String heading, Destination landing, Integer region) {
        // Before the landing, no next stop says nothing: the plan may not be rebuilt yet.
        // After it, no next stop means the trip is done, and a mark left over would pay for
        // the first stop of the next one.
        boolean movedOn = heading == null ? landed : !heading.equals(spentFor);
        // In the air the cast is for whichever stop it lands at: one made in the tick before
        // the stop on screen is finished belongs to the stop after it.
        if (movedOn && landing != null && spent.reached(landing)
                && (!landed || region != null && bordering(landedIn, region))) {
            spentFor = heading;
            return true;
        }
        return !movedOn;
    }

    private void forget() {
        spent = TravelTaken.NONE;
        spentFor = null;
        ticksSinceSpent = 0;
        landed = false;
        landedIn = null;
    }

    /**
     * The teleport whose whole cost these losses are, or {@link TravelTaken#NONE}.
     *
     * <p>A spell matches when every rune lost is one it takes, in exactly its amount, and
     * every rune but the elementals was lost: a staff or tome pays those. A combination rune
     * lost pays for both its runes. A tablet matches on one tablet gone. A travel item matches
     * when one of its forms is gone and none came in its place: a ring crumbling on its last
     * charge, not a ring of dueling (8) becoming a (7), which the plan still counts as a ring.
     *
     * @param landing where the next stop's route lands, or null. Three dust, a steam and a law
     *     rune are the whole cost of Varrock and of Falador alike, so a cast paid in full that
     *     fits several spells is taken for the one the plan asked for
     */
    static TravelTaken spentBetween(Map<Integer, Integer> before, Map<Integer, Integer> after, Destination landing) {
        Map<Rune, Integer> runesLost = new HashMap<>();
        for (Rune rune : Rune.values()) {
            int lost = lost(before, after, rune.getItemId());
            if (lost > 0) {
                runesLost.put(rune, lost);
            }
        }
        Set<Destination> places = EnumSet.noneOf(Destination.class);
        Set<String> means = new HashSet<>();
        boolean asPlanned = false;
        for (Destination destination : Destination.values()) {
            for (TeleportMeans way : Teleports.to(destination)) {
                if (way.isSpell() ? paidFor(way.getCasts().get(0), runesLost, false) : way.isTablet() && lost(before, after, way.getItemId()) == 1) {
                    places.add(destination);
                    means.add(way.getDisplayName());
                    asPlanned |= destination == landing && way.isSpell() && paidFor(way.getCasts().get(0), runesLost, true);
                }
            }
        }
        // One spell or tablet, which may reach two places (Varrock and the Grand Exchange).
        // A law rune alone, with a staff paying the rest, fits half the standard book: that
        // is no telling which, and a wrong guess drops a teleport the player still needs.
        if (means.size() == 1) {
            return TravelTaken.to(places);
        }
        if (asPlanned) {
            return TravelTaken.to(Set.of(landing));
        }
        if (!means.isEmpty()) {
            return TravelTaken.NONE;
        }
        // A travel item a teleport can use up, marked so in the packing table.
        for (Capability capability : Capability.values()) {
            CarryItems.Carry carry = CarryItems.forCapability(capability);
            if (carry != null && carry.isUsedUp() && usedUp(carry.getItemIds(), before, after)) {
                return TravelTaken.using(capability);
            }
        }
        return TravelTaken.NONE;
    }

    /**
     * Whether these losses are one cast of this cost.
     *
     * @param inFull true to refuse a cost a staff would have to help pay
     */
    private static boolean paidFor(Map<Rune, Integer> cost, Map<Rune, Integer> lost, boolean inFull) {
        if (lost.isEmpty()) {
            return false;
        }
        Map<Rune, Integer> used = new EnumMap<>(Rune.class);
        Set<Rune> unpaid = RunePurse.payOne(cost, lost, used).keySet();
        // A staff pays all of an element or none of it.
        return used.equals(lost) && unpaid.stream().allMatch(rune -> !inFull && ELEMENTAL.contains(rune)
                && lost.keySet().stream().noneMatch(gone -> gone.getCountsAs().contains(rune)));
    }

    private static boolean usedUp(int[] forms, Map<Integer, Integer> before, Map<Integer, Integer> after) {
        int lost = 0;
        for (int id : forms) {
            int change = after.getOrDefault(id, 0) - before.getOrDefault(id, 0);
            if (change > 0) {
                return false;
            }
            lost -= change;
        }
        return lost == 1;
    }

    private static int lost(Map<Integer, Integer> before, Map<Integer, Integer> after, int id) {
        return before.getOrDefault(id, 0) - after.getOrDefault(id, 0);
    }

    /** Whether more of this capability's loose items are carried than last tick. */
    private boolean cameIntoTheBag(Capability capability, Map<Integer, Integer> carried) {
        CarryItems.Carry loose = CarryItems.forCapability(capability);
        return loose != null && Arrays.stream(loose.getItemIds())
                .anyMatch(id -> carried.getOrDefault(id, 0) > carriedBefore.getOrDefault(id, 0));
    }

    /** Whether two map regions touch, sides or corners: walking crosses only these. */
    static boolean bordering(int a, int b) {
        return Math.abs((a >> 8) - (b >> 8)) <= 1 && Math.abs((a & 0xFF) - (b & 0xFF)) <= 1;
    }

    private static final int[] WATCHED = watched();

    private static int[] watched() {
        Set<Integer> ids = new TreeSet<>(Teleports.tabletIds());
        for (Rune rune : Rune.values()) {
            ids.add(rune.getItemId());
        }
        Arrays.stream(Capability.values()).map(CarryItems::forCapability).filter(Objects::nonNull)
                .forEach(carry -> Arrays.stream(carry.getItemIds()).forEach(ids::add));
        return ids.stream().mapToInt(Integer::intValue).toArray();
    }
}
