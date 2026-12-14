package com.larryfarming.farming.model;

import java.util.*;
import lombok.Getter;

/**
 * A rune a teleport spell burns, named so a packing list can say "3 × Law rune" rather
 * than an item ID.
 *
 * <p>Lists only runes that appear in the cost of a spell some travel chain offers, not every
 * rune in the game, and the combination runes that can pay for them. A spell's cost names
 * plain runes only.
 *
 * <p>A sunfire rune also casts as a fire rune. It is left out: it is made from fire runes to
 * strengthen combat spells, and a teleport wastes it.
 */
@Getter
public enum Rune {

    AIR(556, "Air rune"),
    WATER(555, "Water rune"),
    EARTH(557, "Earth rune"),
    FIRE(554, "Fire rune"),
    LAW(563, "Law rune"),
    SOUL(566, "Soul rune"),
    ASTRAL(9075, "Astral rune"),
    COSMIC(564, "Cosmic rune"),
    NATURE(561, "Nature rune"),
    // MIST to LAVA are the elemental combinations, which RunePurse reads as a range.
    MIST(4695, "Mist rune", AIR, WATER),
    DUST(4696, "Dust rune", AIR, EARTH),
    MUD(4698, "Mud rune", WATER, EARTH),
    SMOKE(4697, "Smoke rune", AIR, FIRE),
    STEAM(4694, "Steam rune", WATER, FIRE),
    LAVA(4699, "Lava rune", EARTH, FIRE),
    AETHER(30843, "Aether rune", COSMIC, SOUL);

    private final int itemId;
    private final String displayName;
    /** The plain runes one of these counts as in a single cast: itself, or a combination rune's two. */
    private final List<Rune> countsAs;

    Rune(int itemId, String displayName, Rune... parts) {
        this.itemId = itemId;
        this.displayName = displayName;
        this.countsAs = parts.length == 0 ? List.of(this) : List.of(parts);
    }

    /**
     * The item ids of every rune that pays for something this one does, itself included: dust is
     * like air, and like smoke. Empty for an item that is no rune here.
     */
    public static Set<Integer> idsLike(int itemId) {
        Set<Integer> ids = new HashSet<>();
        for (Rune rune : values()) {
            if (rune.itemId == itemId) {
                Arrays.stream(values()).filter(other -> !Collections.disjoint(rune.countsAs, other.countsAs))
                        .forEach(other -> ids.add(other.itemId));
            }
        }
        return ids;
    }

    public boolean isCombination() {
        return countsAs.size() > 1;
    }
}
