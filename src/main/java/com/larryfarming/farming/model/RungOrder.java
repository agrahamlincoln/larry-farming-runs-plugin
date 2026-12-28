package com.larryfarming.farming.model;

import java.util.*;
import java.util.function.IntFunction;
import java.util.function.IntUnaryOperator;
import java.util.stream.Collectors;
import java.util.stream.IntStream;

/**
 * The order a ladder's rungs are tried in: quickest first, over the whole route as the player
 * takes it. A route's figure is its walked tiles plus two for each tick it spends not running
 * ({@link TravelOption#getTicks}), with a margin added to a rung that spends a consumable.
 *
 * <ul>
 * <li>Rungs within {@link #TIE_BAND} of the lowest figure not yet placed are tied, and
 * a tie goes to the cheaper rung: free, then a charge, then a consumable. Equal cost keeps
 * the order the ladder lists them in.</li>
 * <li>A rung with no figure keeps its place: it follows the last of the measured rungs listed
 * above it, or leads when none is.</li>
 * <li>A floor, which starts wherever the player is, comes last.</li>
 * </ul>
 *
 * <p>The tie band is anchored on the lowest figure in it rather than chained from rung to
 * rung, so a tie never spans more than the band, and which rungs tie depends on their figures
 * alone, not on the order they are listed in. This is a grouping, not a comparator: two
 * rungs within the band of each other can still fall in different ties.
 */
public final class RungOrder {

    /** Figures this far apart or less are tied. */
    public static final int TIE_BAND = 3;
    /**
     * The default route's margin: tiles added to the figure of a rung that spends a
     * consumable, six seconds of running. With the tie band on top, such a rung leads only by
     * saving more than twenty-three tiles. The player sets their own under Travel.
     */
    public static final int SPEND_MARGIN = 20;

    private RungOrder() {
    }

    /**
     * The ladder ranked by the figures given, which may differ from the rungs' own.
     *
     * @param walk each rung's figure by its index in the ladder: tiles,
     *     {@link TravelOption#UNMEASURED} or {@link TravelOption#FLOOR}
     * @param cost each rung's cost by its index; a rung with a measured figure has one
     * @param margin tiles a rung that spends a consumable must save to lead
     */
    public static List<TravelOption> rank(List<TravelOption> ladder, IntUnaryOperator walk, IntFunction<TravelOption.Cost> cost, int margin) {
        int size = ladder.size();
        int[] walks = new int[size];
        List<Integer> measured = new ArrayList<>(size);
        for (int i = 0; i < size; i++) {
            walks[i] = walk.applyAsInt(i);
            if (walks[i] != TravelOption.UNMEASURED && walks[i] != TravelOption.FLOOR) {
                measured.add(i);
                // A spending rung is ranked by its figure plus the margin it must clear.
                walks[i] += cost.apply(i) == TravelOption.Cost.CONSUMABLE ? margin : 0;
            }
        }
        measured.sort(Comparator.<Integer>comparingInt(i -> walks[i]).thenComparingInt(i -> i));
        int from = 0;
        while (from < measured.size()) {
            int anchor = walks[measured.get(from)];
            int to = from;
            while (to < measured.size() && walks[measured.get(to)] - anchor <= TIE_BAND) {
                to++;
            }
            measured.subList(from, to).sort(Comparator.<Integer>comparingInt(i -> cost.apply(i).ordinal()).thenComparingInt(i -> i));
            from = to;
        }
        // The measured rungs are in rank. Each rung gets a place to sort by: a measured rung
        // twice its rank, which leaves the odd places between for the unmeasured rungs.
        int[] place = new int[size];
        for (int rank = 0; rank < measured.size(); rank++) {
            place[measured.get(rank)] = 2 * rank;
        }
        // Each unmeasured rung goes after the last-ranked measured rung listed above it, or
        // leads when none is, and the floors at the end.
        int lastAbove = -2;
        for (int i = 0; i < size; i++) {
            if (walks[i] == TravelOption.FLOOR) {
                place[i] = Integer.MAX_VALUE;
            } else if (walks[i] == TravelOption.UNMEASURED) {
                place[i] = lastAbove + 1;
            } else {
                lastAbove = Math.max(lastAbove, place[i]);
            }
        }
        // The sort is stable, so rungs sharing a place keep the order the ladder lists them in.
        return IntStream.range(0, size).boxed().sorted(Comparator.comparingInt(i -> place[i])).map(ladder::get)
                .collect(Collectors.toList());
    }

    /** The cost of a route made of two parts: the dearer of the two. */
    public static TravelOption.Cost dearer(TravelOption.Cost a, TravelOption.Cost b) {
        if (a == null) {
            return b;
        }
        if (b == null) {
            return a;
        }
        return a.compareTo(b) >= 0 ? a : b;
    }
}
