package com.larryfarming.farming.model;

import java.util.*;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;

/**
 * One way of reaching a {@link Destination}: a spell on a particular spellbook, or a
 * tablet that works from any of them.
 *
 * <p>A spell costs only runes but needs the right book open. A tablet is a consumable but
 * works on any book. The planner chooses between them against live state.
 *
 * <p>A third kind is a spell reached through Spellbook Swap: two casts, both paid in runes,
 * which a rung asks for by name ({@link #afterSwap}).
 */
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class TeleportMeans {

    public enum Kind {
        SPELL,
        TABLET
    }

    private final Kind kind;
    /** What to call this in an instruction: "Catherby Teleport", "Camelot teleport tablet". */
    private final String displayName;
    /** The book this spell lives on, or {@link Spellbook#ANY} for a tablet. */
    private final Spellbook spellbook;
    private final int magicLevel;
    /** The quest behind the spell or tablet, or null when there is none. */
    private final String questName;
    /** What each cast costs, in the order they are made: one for a spell, two for a swap, none for a tablet. */
    private final List<Map<Rune, Integer>> casts;
    /** The tablet's item ID, or 0 for a spell. */
    private final int itemId;
    /** The spell's icon in the game's spellbook, or 0 for a tablet. */
    private final int spriteId;
    /** The spell cast after the swap, or null when this is not a swap. */
    private final TeleportMeans swappedSpell;

    /**
     * A teleport spell.
     *
     * @param questName the quest it is locked behind, or null when only the level gates it
     * @param spriteId  the spell's icon in the game's spellbook
     * @param runes     what one cast costs, each rune with its count
     */
    public static TeleportMeans spell(String displayName, Spellbook spellbook, int magicLevel,
            String questName, int spriteId, Map<Rune, Integer> runes) {
        if (runes.isEmpty()) {
            throw new IllegalArgumentException(displayName + ": a teleport spell costs runes");
        }
        return new TeleportMeans(Kind.SPELL, displayName, spellbook, magicLevel, questName,
                List.of(Collections.unmodifiableMap(new EnumMap<>(runes))), 0, spriteId, null);
    }

    /**
     * A teleport tablet, usable on any spellbook once a quest is finished. Breaking one asks
     * for no Magic level.
     *
     * @param questName the quest the tablet refuses to work without, or null for none
     */
    public static TeleportMeans tablet(String displayName, int itemId, String questName) {
        return new TeleportMeans(Kind.TABLET, displayName, Spellbook.ANY, 0, questName, List.of(), itemId, 0, null);
    }

    /**
     * Two casts as one way there: {@code swap}, which opens another book for a single
     * spell, then {@code spell} from that book.
     *
     * <p>Reads as the swap for its book, level, quest and icon, since the player casts it
     * first and from the book they are on. The two casts' costs stay apart, since one
     * combination rune cannot pay towards both. {@link #getSwappedSpell()} keeps the second
     * spell's own level and quest.
     */
    public static TeleportMeans afterSwap(TeleportMeans swap, TeleportMeans spell) {
        if (!swap.isSpell() || !spell.isSpell() || swap.isSwap() || spell.isSwap()) {
            throw new IllegalArgumentException("a swap joins two plain spells");
        }
        if (swap.getSpellbook() == spell.getSpellbook()) {
            throw new IllegalArgumentException(spell.getDisplayName() + " is on the book the swap is cast from");
        }
        return new TeleportMeans(Kind.SPELL, swap.getDisplayName() + ", then " + spell.getDisplayName(),
                swap.getSpellbook(), swap.getMagicLevel(), swap.getQuestName(), List.of(swap.casts.get(0), spell.casts.get(0)), 0,
                swap.getSpriteId(), spell);
    }

    public boolean isSpell() {
        return kind == Kind.SPELL;
    }

    public boolean isTablet() {
        return kind == Kind.TABLET;
    }

    /** Whether this is a swap followed by a spell from another book; see {@link #afterSwap}. */
    public boolean isSwap() {
        return swappedSpell != null;
    }
}
