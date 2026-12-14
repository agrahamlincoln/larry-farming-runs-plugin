package com.larryfarming.farming.model;

import com.larryfarming.data.Tables;
import java.util.*;
import lombok.Getter;
import lombok.RequiredArgsConstructor;

/**
 * A way of travelling the player can switch off in the side panel: one teleport item, a
 * family of them, or a group of spells or tablets.
 *
 * <p>Switched off, the method is never used, wherever a route would take it: a switched-off
 * quest cape reaches neither a fairy ring nor anywhere else. A ladder then falls to its next
 * rung, and a stop whose only rungs need the method is skipped with the switch named. The
 * combination runes are the exception, below.
 *
 * <p>Each method covers a group of {@link Capability capabilities}, except those that cover a
 * teleport to a place rather than an item: each place's tablet, and Spellbook Swap. Switching
 * a tablet off leaves the spell to the same place. A combination rune's switch covers none
 * either: it says only whether the bank's may be taken.
 *
 * <p>Networks the player walks onto (spirit trees, gliders, charter ships, minecarts) and
 * the house's own location are not methods: nothing is spent on them.
 *
 * <p>Each method's key, names, group and capabilities come from the travel methods table.
 * The panel draws the squares in a fold per {@link Group}, each group in declared order.
 */
public enum TravelMethod {
    RING_OF_WEALTH,
    AMULET_OF_GLORY,
    GAMES_NECKLACE,
    COMBAT_BRACELET,
    SKILLS_NECKLACE,
    RING_OF_DUELING,
    RING_OF_THE_ELEMENTS,
    DIGSITE_PENDANT,
    NECKLACE_OF_PASSAGE,
    SLAYER_RING,
    XERICS_TALISMAN,
    KHAREDSTS_MEMOIRS,
    PENDANT_OF_ATES,
    SAILORS_AMULET,
    COWBELL_AMULET,
    TELEPORT_CRYSTAL,
    CHRONICLE,
    QUETZAL_WHISTLE,
    ROYAL_SEED_POD,
    ECTOPHIAL,
    BASALT,
    MOKHAIOTL_WAYSTONE,
    SEED_OF_GROWTH,
    GHOMMALS_HILT,
    EXPLORERS_RING,
    ARDOUGNE_CLOAK,
    KANDARIN_HEADGEAR,
    RADAS_BLESSING,
    MORYTANIA_LEGS,
    DIARY_CAPE,
    QUEST_CAPE,
    SKILL_CAPES,
    CONSTRUCTION_CAPE,
    MYTHICAL_CAPE,
    // One switch a scroll: a player may spend a kind they have plenty of and keep a scarce one.
    TAI_BWO_SCROLL,
    DIGSITE_SCROLL,
    WATSON_SCROLL,
    LUMBERYARD_SCROLL,
    FELDIP_SCROLL,
    MOS_LE_HARMLESS_SCROLL,
    /** Spellbook Swap, and so every spell borrowed from another book for one cast. */
    SPELLBOOK_SWAP,
    /** The Minigame Teleport, cast or from the Grouping tab: one cooldown for both. */
    MINIGAME_TELEPORT,
    /** The standard book's Lumbridge Home Teleport. */
    HOME_TELEPORT,
    // Combination runes taken from the bank to pay for spells, a switch each as for scrolls.
    // Off, the ones already packed still pay: the game spends them regardless.
    MIST_RUNES,
    DUST_RUNES,
    MUD_RUNES,
    SMOKE_RUNES,
    STEAM_RUNES,
    LAVA_RUNES,
    // One switch a tablet, as for scrolls. A place's spell still counts with its tablet off.
    CATHERBY_TABLET,
    CAMELOT_TABLET,
    VARROCK_TABLET,
    LUMBRIDGE_TABLET,
    FALADOR_TABLET,
    ARDOUGNE_TABLET,
    HOUSE_TABLET,
    FISHING_GUILD_TABLET,
    KHAZARD_TABLET,
    BARBARIAN_TABLET,
    FENKENSTRAIN_TABLET,
    SALVE_GRAVEYARD_TABLETS,
    DRAYNOR_MANOR_TABLET,
    HARMONY_TABLET,
    KHARYRLL_TABLET,
    CIVITAS_TABLET,
    KOUREND_CASTLE_TABLET,
    TROLLHEIM_TABLET,
    SENNTISTEN_TABLET,
    /** The redirected house tab to Brimhaven, a carried item rather than a place's tablet. */
    BRIMHAVEN_TABLET,
    YANILLE_TABLET,
    TAVERLEY_TABLET,
    HOSIDIUS_TABLET,
    HOUSE_PORTALS,
    HOUSE_FAIRY_RING,
    HOUSE_JEWELLERY_BOX,
    MOUNTED_XERICS_TALISMAN,
    MOUNTED_DIGSITE_PENDANT,
    MOUNTED_GLORY;

    static {
        Rows.TABLE.requireAll(values());
    }

    private static final Map<Capability, TravelMethod> BY_CAPABILITY = byCapability();

    /** The config key that switches it, true while it may be used. */
    @Getter
    private final String key;
    /** Named for a player: "Necklace of passage". */
    @Getter
    private final String label;
    private final String inSentence;
    /** The fold the method's square sits in on the side panel. */
    @Getter
    private final Group group;
    /**
     * The capabilities this method covers, the one drawn on its square first unless it has
     * an icon item. Empty for a combination rune, and for a method that covers a place's
     * tablet or spell rather than an item.
     */
    @Getter
    private final List<Capability> capabilities;
    /** The item its square draws in place of its first capability's, or 0 for none. */
    @Getter
    private final int iconItemId;
    /** The word on its square when the item drawn is not the thing itself, or null. */
    @Getter
    private final String tag;

    TravelMethod() {
        Tables.Row row = Rows.TABLE.of(name());
        this.key = row.text(1);
        this.group = row.constant(Group.class, 2);
        this.label = row.text(3);
        this.inSentence = row.text(4);
        this.capabilities = row.constants(Capability.class, 5);
        int[] icon = row.integers(6);
        this.iconItemId = icon.length > 0 ? icon[0] : 0;
        this.tag = row.optionalText(8);
    }

    /**
     * The travel methods table, held apart so the constructors can read it; see
     * {@link Tables#byName}.
     */
    private static final class Rows {
        static final Tables.Named TABLE = Tables.byName("/com/larryfarming/travel-methods.tsv", 9);
    }

    private static Map<Capability, TravelMethod> byCapability() {
        Map<Capability, TravelMethod> map = new EnumMap<>(Capability.class);
        for (TravelMethod method : values()) {
            for (Capability capability : method.capabilities) {
                if (map.put(capability, method) != null) {
                    throw new IllegalStateException(capability + " is in two travel methods");
                }
            }
        }
        return Collections.unmodifiableMap(map);
    }

    /** The method this capability belongs to, or null when no switch covers it. */
    public static TravelMethod of(Capability capability) {
        return BY_CAPABILITY.get(capability);
    }

    /** The panel's folds of travel squares, by title, in the order drawn. */
    @RequiredArgsConstructor
    public enum Group {
        JEWELLERY("Jewellery"),
        ITEMS("Other items"),
        REWARDS("Capes and diary rewards"),
        SPELLS("Spells and scrolls"),
        RUNES("Combination runes"),
        TABLETS("Teleport tablets"),
        HOUSE("House");

        @Getter
        private final String label;
    }

    /** Why a route needing it is not taken: "you switched off the slayer ring". */
    public String switchedOffReason() {
        return "you switched off " + inSentence;
    }
}
