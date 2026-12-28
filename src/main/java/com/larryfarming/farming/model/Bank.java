package com.larryfarming.farming.model;

import com.larryfarming.data.Tables;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import net.runelite.api.coords.WorldPoint;

/**
 * A bank Larry names: one a {@link TravelOption}'s detour figure was walked to, or one a
 * player partway round may be standing at.
 *
 * <p>Lets a row name the bank rather than the arrival: some Ortus Farm rungs bank in Civitas
 * illa Fortis and others at the Hunter Guild, none at Ortus Farm.
 *
 * <p><b>On the rung, beside the tiles</b>, because one arrival's rungs can land near different
 * banks, as Ortus Farm's do. An {@link Arrival} names one bank only for a player with no rung
 * to read.
 *
 * <p>Each bank on a rung was identified by walking the route to it, by being the town's
 * only bank, or (Civitas illa Fortis) by checking in game.
 */
@Getter
@RequiredArgsConstructor
public enum Bank {

    /**
     * Falador east, for the park and the farm alike. The walk to this bank reproduces the
     * park and farm detour figures to within a few tiles.
     */
    FALADOR_EAST("Falador east"),

    /** Varrock east, which reproduces the detour figures; the west bank is out by thirty tiles. */
    VARROCK_EAST("Varrock east"),

    /** Canifis, the only bank in the town. */
    CANIFIS("Canifis"),

    /** Al Kharid, the only bank in the city. */
    AL_KHARID("Al Kharid"),

    /** Ardougne south, for the cloak and fairy ring Monastery rungs; the north bank is further. */
    ARDOUGNE_SOUTH("Ardougne south"),

    /**
     * Ardougne north, for the farm. The cloak lands on the farm patch, so the detour is an
     * out-and-back: 87 tiles to this bank against 131 to the south bank.
     */
    ARDOUGNE_NORTH("Ardougne north"),

    /** Hosidius, the only bank in the town. */
    HOSIDIUS("Hosidius"),

    /**
     * The Farming Guild's bank chest, in the middle tier. Covers every rung to the guild; the
     * north-wing bank is only a few seconds away.
     */
    FARMING_GUILD("Farming Guild bank chest"),

    /** Catherby, the only bank in the town, and the one both the herb and fruit figures cross. */
    CATHERBY("Catherby"),

    /**
     * Lumbridge Castle, on the second floor.
     *
     * <p>Its rungs use {@code banksUpstairs}: the walked tiles count the ground floor only,
     * so they miss two flights of stairs.
     */
    LUMBRIDGE_CASTLE("Lumbridge Castle"),

    /** Lletya, reached from the teleport crystal's landing. */
    LLETYA("Lletya"),

    /** The Museum Camp chest; named a chest because it is one. */
    MUSEUM_CAMP("Museum Camp bank chest"),

    /** Gnome Stronghold south, dead on the route from the spirit tree to the tree patch. */
    GNOME_STRONGHOLD_SOUTH("Gnome Stronghold south"),

    /**
     * Civitas illa Fortis west, for the Ortus Farm rungs that land away from the Hunter
     * Guild: the Civitas teleport, the house's Civitas portal and fairy ring AJP. Identified
     * in game.
     */
    CIVITAS_ILLA_FORTIS_WEST("Civitas illa Fortis west"),

    /**
     * The Hunter Guild's bank chest, for the Ortus Farm rungs that land at the guild. Anyone
     * can use the chest; only the banker beside it asks for guild membership.
     */
    HUNTER_GUILD("Hunter Guild bank chest"),

    /** Auburnvale, the only bank in the town, between the quetzal landing and the belladonna patch. */
    AUBURNVALE("Auburnvale"),

    /** The bank buffalo on the east side of Nemus Retreat, the only bank there. */
    NEMUS_RETREAT("Nemus Retreat"),

    // No rung's detour is measured to the banks from here on. They are listed for a player
    // partway round who is in one's map region, whether they came to bank or are passing.
    //
    // Falador west is left out: it shares a map region with the park's tree patch, so a player
    // at the patch would be sent past the nearer east bank.
    GRAND_EXCHANGE("the Grand Exchange"),
    VARROCK_WEST("Varrock west"),
    EDGEVILLE("Edgeville"),
    DRAYNOR_VILLAGE("Draynor Village"),
    SEERS_VILLAGE("Seers' Village"),
    CASTLE_WARS("Castle Wars bank chest"),
    FEROX_ENCLAVE("Ferox Enclave bank chest");

    /**
     * Player-facing: a place to follow "Bank at" ("Falador east"), or a bank chest that
     * names itself ("Museum Camp bank chest"). Qualified only where a town has more than
     * one bank.
     */
    private final String displayName;

    /** The tiles in front of this bank's booths or chest, from the bank table. */
    public List<WorldPoint> tiles() {
        return Tiles.BY_BANK.getOrDefault(name(), List.of());
    }

    /** Whether any of this bank's tiles is in the map region; false for an unknown region. */
    public boolean isIn(Integer region) {
        return tiles().stream().anyMatch(tile -> Objects.equals(tile.getRegionID(), region));
    }

    /** The bank table by the bank's name, loaded on first use. */
    private static final class Tiles {
        static final Map<String, List<WorldPoint>> BY_BANK = Tables.read("/com/larryfarming/banks.tsv", 2).stream()
                .collect(Collectors.groupingBy(row -> row.text(0), Collectors.mapping(row -> {
                    int[] at = row.integers(1);
                    return new WorldPoint(at[0], at[1], at[2]);
                }, Collectors.toUnmodifiableList())));
    }

    /** "Bank at Falador east", or the chest's own name, which already says "bank". */
    public String getRowTitle() {
        return displayName.endsWith("bank chest") ? displayName : "Bank at " + displayName;
    }
}
