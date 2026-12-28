package com.larryfarming.farming.detection;

import java.util.Map;

/**
 * Where the player's house is, read from the game.
 *
 * <p>A rung that needs POH_IN_&lt;town&gt; is a house teleport, which only helps if the house
 * is in that town.
 *
 * <p>Varbit 2187 ({@code POH_HOUSE_LOCATION}) holds the town. Zero means no house: client
 * script 3809 refuses the Construction lamp option with "You must own a house" on zero.
 * The town values are the keys of the game's own list of house locations, enum 252.
 *
 * <p>A house is in exactly one place, so once the varbit has been read every question has
 * an answer: any value but the town's own is a no.
 */
public final class HouseLocation {

    private HouseLocation() {
    }

    public static final int HOUSE_LOCATION_VARBIT = 2187;

    /** What the varbit reads for a player who owns no house. */
    public static final int NO_HOUSE = 0;

    /** Whether the player owns a house at all, or null when the varbit has not been read. */
    public static Boolean ownsHouse(Map<Integer, Integer> varbits) {
        Integer value = varbits.get(HOUSE_LOCATION_VARBIT);
        return value == null ? null : value != NO_HOUSE;
    }
}
