package com.larryfarming.farming.detection;

import com.google.common.collect.Sets;
import com.larryfarming.engine.ItemCounts;
import com.larryfarming.engine.RunePouch;
import com.larryfarming.farming.model.Rune;
import com.larryfarming.model.PlayerState;
import java.util.*;
import lombok.RequiredArgsConstructor;

/**
 * Pays for a trip's spells the way the game does, with the runes that take the least packing.
 *
 * <p>A combination rune counts as one of each of its two runes within a single cast: a dust
 * rune pays the air and the earth of one Teleport to House, or one air of a Camelot Teleport
 * with its earth wasted. So casts are paid one at a time, in the order the trip makes them: two
 * spells' costs added together would let one rune pay for both, and a Camelot Teleport can use
 * up the dust that a later spell wanted for its earth.
 *
 * <p>The game spends a combination rune first only while both its runes are owed, then plain
 * runes, then combination runes for what is left. So a Lumbridge Teleport takes one dust and two
 * air from a bag of both, and three dust from a bag with no air or earth runes. Of two kinds that
 * would pay alike, the one {@link Rune} declares first goes first.
 *
 * <p>One purse serves every stretch of a trip, so no two stretches spend the same rune.
 */
@RequiredArgsConstructor
public final class RunePurse {

    /**
     * The combination runes a player can let Larry take out of the bank: every one but aether,
     * which costs far more than the soul and cosmic runes it stands for.
     */
    static final Set<Rune> FETCHABLE = Collections.unmodifiableSet(EnumSet.range(Rune.MIST, Rune.LAVA));

    private final PlayerState state;
    /**
     * The combination runes that may come out of the bank, from
     * {@link CapabilityResolver#runesToFetch}. Any already packed pay whether allowed or not,
     * since the game spends them whatever the player would rather keep.
     */
    private final Set<Rune> allowed;
    /** The runes in the bag and the pouch once the list is packed, empty until the first payment picks them. */
    private Map<Rune, Integer> bag = Map.of();
    /** What is left of {@link #bag}. */
    private final Map<Rune, Integer> left = new EnumMap<>(Rune.class);

    /**
     * The runes these casts take, a shortfall included as the plain rune that is missing.
     *
     * <p>The first payment picks which runes to fetch, so it must be for the whole trip.
     *
     * @param casts what each cast costs, in the order they are made
     */
    public Map<Rune, Integer> pay(List<Map<Rune, Integer>> casts) {
        if (bag.isEmpty()) {
            pack(casts);
            refill();
        }
        Map<Rune, Integer> taken = new EnumMap<>(Rune.class);
        Map<Rune, Integer> owed = payAll(casts, left, taken);
        taken.forEach((rune, count) -> left.merge(rune, -count, Integer::sum));
        owed.forEach((rune, count) -> taken.merge(rune, count, Integer::sum));
        return taken;
    }

    /** Puts every spent rune back, keeping the runes picked, to walk the same trip again. */
    public void refill() {
        left.putAll(bag);
    }

    /**
     * The first plain rune the player has too few of for all these casts, or null when none is
     * short. Counts every rune as unspent.
     */
    public Rune shortOf(List<Map<Rune, Integer>> casts) {
        return payAll(casts, carrying(allowed, true), new EnumMap<>(Rune.class)).keySet().stream().findFirst().orElse(null);
    }

    /**
     * Picks the bag that takes the least packing to pay for the trip: fewest runes missing, then
     * fewest stacks the player has not packed. So runes already packed that cover the trip are
     * used as they are, whatever the bank holds. On a tie the packed runes are used first, then
     * the kinds the player allowed before plain ones, so withdrawing a whole stack rarely changes
     * the choice.
     *
     * <p>Plain runes are added one kind at a time until the casts, replayed from the first, run
     * short of none the bank has. One added for a late cast is spent on an early one, which can
     * spare a combination rune that covers the next shortage. Not every mix of plain runes is
     * tried.
     */
    private void pack(List<Map<Rune, Integer>> casts) {
        Map<Rune, Integer> packed = carrying(Set.of(), false);
        Map<Rune, Integer> owned = carrying(allowed, true);
        long least = Long.MAX_VALUE;
        // Every set of the banked kinds, at most 64, with plain runes as needed and then with all of
        // them, since one that never runs short can still spare a combination rune a later cast needs.
        for (Set<Rune> kinds : Sets.powerSet(Sets.filter(allowed, rune -> owned.get(rune) > packed.get(rune)))) {
            for (boolean plain : new boolean[]{false, true}) {
                Map<Rune, Integer> carried = carrying(kinds, plain);
                Map<Rune, Integer> taken = new EnumMap<>(Rune.class);
                Map<Rune, Integer> owed = payAll(casts, carried, taken);
                Rune next;
                while ((next = owed.keySet().stream().filter(rune -> carried.get(rune) < owned.get(rune)).findFirst().orElse(null)) != null) {
                    carried.put(next, Math.min(owned.get(next), carried.get(next) + owed.get(next)));
                    taken.clear();
                    owed = payAll(casts, carried, taken);
                }
                // One number, where each measure outweighs all those after it: runes missing, new
                // stacks, packed stacks left unused, new stacks of plain runes, runes to take out.
                long packing = 1_000_000_000_000L * owed.values().stream().mapToInt(Integer::intValue).sum();
                for (Map.Entry<Rune, Integer> rune : taken.entrySet()) {
                    int had = packed.get(rune.getKey());
                    packing += Math.max(0, rune.getValue() - had)
                            + (had > 0 ? -100_000_000 : rune.getKey().isCombination() ? 10_000_000_000L : 10_001_000_000L);
                }
                if (packing < least) {
                    least = packing;
                    bag = carried;
                }
            }
        }
    }

    /**
     * How many of each rune are on the player or in their pouch, wherever the pouch is, with all
     * the bank has of these combination runes and, if asked, of the plain ones.
     */
    private Map<Rune, Integer> carrying(Set<Rune> kinds, boolean plain) {
        Map<Rune, Integer> runes = new EnumMap<>(Rune.class);
        // A pouch the player no longer owns still reads as full.
        Map<Integer, Integer> pouch = ItemCounts.ownsAny(state, RunePouch.POUCH_ITEM_IDS) ? state.getRunePouch() : Map.of();
        for (Rune rune : Rune.values()) {
            int id = rune.getItemId();
            runes.put(rune, kinds.contains(rune) || plain && !rune.isCombination() ? ItemCounts.countOwned(state, id)
                    : Math.max(ItemCounts.countCarried(state, id), pouch.getOrDefault(id, 0)));
        }
        return runes;
    }

    private static Map<Rune, Integer> payAll(List<Map<Rune, Integer>> casts, Map<Rune, Integer> held, Map<Rune, Integer> taken) {
        Map<Rune, Integer> owed = new EnumMap<>(Rune.class);
        for (Map<Rune, Integer> cast : casts) {
            payOne(cast, held, taken).forEach((rune, count) -> owed.merge(rune, count, Integer::sum));
        }
        return owed;
    }

    /**
     * Pays for one cast.
     *
     * @param held  how many of each rune there were before anything in {@code taken}
     * @param taken the runes used so far, which this cast's are added to
     * @return the plain runes still owed, empty when the cast is paid for
     */
    static Map<Rune, Integer> payOne(Map<Rune, Integer> cost, Map<Rune, Integer> held, Map<Rune, Integer> taken) {
        Map<Rune, Integer> owed = new EnumMap<>(Rune.class);
        owed.putAll(cost);
        // Combination runes that pay two of the runes owed, then plain runes, then combination runes that pay one.
        for (int pays : new int[]{2, 0, 1}) {
            for (Rune rune : Rune.values()) {
                // Only as far as both are owed: what is left of one is for a later pass to pay.
                int least = Integer.MAX_VALUE;
                int paid = 0;
                for (Rune plain : rune.getCountsAs()) {
                    int due = owed.getOrDefault(plain, 0);
                    least = due > 0 ? Math.min(least, due) : least;
                    paid += due > 0 ? 1 : 0;
                }
                if (paid == 0 || (rune.isCombination() ? paid : 0) != pays) {
                    continue;
                }
                int count = Math.min(least, held.getOrDefault(rune, 0) - taken.getOrDefault(rune, 0));
                if (count > 0) {
                    taken.merge(rune, count, Integer::sum);
                    rune.getCountsAs().forEach(plain -> owed.computeIfPresent(plain, (key, due) -> due > count ? due - count : null));
                }
            }
        }
        return owed;
    }
}
