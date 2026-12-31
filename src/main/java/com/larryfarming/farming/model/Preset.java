package com.larryfarming.farming.model;

import com.larryfarming.data.Tables;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.CropData;
import java.util.*;
import lombok.AccessLevel;
import lombok.Getter;

/**
 * One full set of answers to the choices a farmer could reasonably make differently: which
 * crops to plant, how the herb rotation ranks its seeds, what the Farming Guild is kept for,
 * and which run goes first.
 *
 * <p>Holds opinions only. Game facts (levels, unlocks, growth times, diary bonuses) are read
 * from the game or the catalogue, never from here.
 *
 * <p>Two kinds of opinion live here. The ones the player can change are the
 * {@link #preferences() settings}, which "Reset to the default route" puts back. The rest
 * are fixed; the planner reads each from {@link #DEFAULT}.
 */
@Getter
public final class Preset {

    /**
     * The Farming level each run's level wait holds it for. Base levels: a garden pie's boost
     * does not end the wait.
     */
    public static final Map<RunId, Integer> WAIT_LEVELS = Map.of(RunId.HERB, 82, RunId.CORAL, 99);

    /** The default route, which an untouched install runs on. */
    public static final Preset DEFAULT = new Preset(Tables.byName("/com/larryfarming/preset.tsv", 2));

    /**
     * Every herb, best first. Ranked by experience per seed including the time to gather
     * secondaries, so it disagrees with level order: snapdragon sits below irit.
     */
    private final List<Crop> herbRanking;

    /**
     * Herbs ranked at or above the cutoff that still start unticked. Torstol tops the
     * ranking but is hard to gather in bulk, so it is kept for hard contracts.
     */
    private final Set<Crop> herbsKeptForContracts;

    /** The worst herb worth planting: it and every herb ranked above it start ticked. */
    private final Crop herbCutoff;

    /**
     * How many good seeds a herb run plants, in the patches with the best yield bonus. The
     * other patches take the worst seed at or above the cutoff, so the scarce seeds go
     * where they yield most.
     */
    private final int goodSeedsPerRun;

    /**
     * The herbs pre-planted in the Farming Guild patch, ahead of a contract, and left ripe
     * there: medium and hard contracts both ask for them. The first wins a tie.
     */
    private final List<Crop> preplantHerbs;

    /**
     * Whether a ticked magic goes only to the Falador tree patch once the elite Falador
     * diary protects it, while every other tree patch takes the ticked trees below magic.
     * Before the diary a ticked magic is planted at every tree patch.
     */
    private final boolean magicAtFaladorWithEliteDiary;

    /** Every run, most valuable first, for ordering runs that are due together. */
    private final List<RunId> runPriority;

    /**
     * The player's settings as this preset sets them, filled once while the preset is read.
     * Each value is documented on its {@link FarmingPreferences} field.
     *
     * <p>Private and never handed out: a setter called on it would change the defaults
     * every later {@link #preferences()} builds. Holding the builder does not initialise
     * {@link FarmingPreferences}, whose {@code HERB_CHOICES} reads {@link #DEFAULT}.
     */
    @Getter(AccessLevel.NONE)
    private final FarmingPreferences.FarmingPreferencesBuilder settings;

    /** Read from the preset table, one row per field, keyed by the field's name. */
    private Preset(Tables.Named row) {
        herbRanking = row.of("herbRanking").constants(Crop.class, 1);
        herbsKeptForContracts = setOf(row.of("herbsKeptForContracts"), Crop.class);
        herbCutoff = row.of("herbCutoff").constant(Crop.class, 1);
        goodSeedsPerRun = row.of("goodSeedsPerRun").integer(1);
        preplantHerbs = row.of("preplantHerbs").constants(Crop.class, 1);
        magicAtFaladorWithEliteDiary = isOn(row, "magicAtFaladorWithEliteDiary");
        runPriority = row.of("runPriority").constants(RunId.class, 1);
        if (runPriority.size() != RunId.values().length || !EnumSet.copyOf(runPriority).equals(EnumSet.allOf(RunId.class))) {
            throw row.of("runPriority").error("run priority must name every run once");
        }
        if (!herbRanking.contains(herbCutoff)) {
            throw row.of("herbCutoff").error("herb cutoff " + herbCutoff + " is unranked");
        }
        // The herbs ticked: the cutoff and every herb ranked above it but those kept for contracts.
        EnumSet<Crop> on = EnumSet.copyOf(herbRanking.subList(0, herbRanking.indexOf(herbCutoff) + 1));
        on.removeAll(herbsKeptForContracts);
        // The tree-family crops ticked: regular, fruit and hardwood trees.
        on.addAll(row.of("treesOn").constants(Crop.class, 1));
        // The crops switched on outright: the extras a run plants in passing, and whole runs.
        on.addAll(row.of("switchedOn").constants(Crop.class, 1));
        String sites = row.of("sitesOff").text(1);
        settings = new FarmingPreferences.FarmingPreferencesBuilder().enabled(on)
                .picksFruitInPassing(isOn(row, "picksFruitInPassing"))
                .travelOff(setOf(row.of("travelOff"), TravelMethod.class))
                .sitesOff(sites.isEmpty() ? Set.of() : Set.of(sites.split(" ")))
                .houseDeclared(setOf(row.of("houseDeclared"), Capability.class))
                .favouriteHerb(row.of("favouriteHerb").optionalConstant(Crop.class, 1))
                .plantsBestSeedsEverywhere(isOn(row, "goodSeedsInEveryPatch"))
                .herbRunFirst(isOn(row, "herbRunFirst"))
                .waitsForEveryPatch(isOn(row, "waitsForEveryPatch"))
                .fruitTreesWaitForSaplings(isOn(row, "fruitTreesWaitForSaplings"))
                .replantsGrownTrees(isOn(row, "replantsGrownTrees"))
                .replantsBushes(isOn(row, "replantsBushes"))
                .preplantsGuildHerb(isOn(row, "preplantsGuildHerb"))
                .levelWaits(setOf(row.of("levelWaits"), RunId.class))
                .paysFarmers(setOf(row.of("paysFarmers"), RunId.class))
                .compostsWithFertileSoil(isOn(row, "compostsWithFertileSoil"))
                .makeCompostBelow(row.of("makeCompostBelow").integer(1))
                .stopCompostAt(row.of("stopCompostAt").integer(1))
                .longestRunSeconds(row.of("longestRunSeconds").integer(1))
                .longestTreeRunSeconds(row.of("longestTreeRunSeconds").integer(1))
                .teleportSavesSeconds(row.of("teleportSavesSeconds").integer(1))
                .picks(picks(row.of("patchPicks")))
                .forCompost(forCompost(row.of("forCompost")));
        row.requireAllRead();
    }

    /** SITE:CROP pairs separated by single spaces, each a crop the site's patch grows. */
    static Map<String, Crop> picks(Tables.Row row) {
        Map<String, Crop> picks = new HashMap<>();
        for (String pair : row.text(1).split(" ")) {
            String[] parts = pair.split(":");
            Crop crop;
            try {
                crop = Crop.valueOf(parts[1]);
            } catch (IllegalArgumentException | ArrayIndexOutOfBoundsException e) {
                throw row.error("a pick is SITE:CROP, not " + pair);
            }
            PatchPick pick = pickAt(row, parts[0]);
            if (!CropData.plantableIn(pick.getPatchType()).contains(crop)) {
                throw row.error(parts[0] + " can't grow " + crop);
            }
            picks.put(parts[0], crop);
        }
        return Collections.unmodifiableMap(picks);
    }

    /** Sites separated by single spaces, each an allotment with a pick. */
    static Set<String> forCompost(Tables.Row row) {
        String sites = row.text(1);
        if (sites.isEmpty()) {
            return Set.of();
        }
        for (String site : sites.split(" ")) {
            if (pickAt(row, site).getCompostKey() == null) {
                throw row.error(site + " has no compost bin beside it");
            }
        }
        return Set.of(sites.split(" "));
    }

    /** The pick at this site, or an error naming the row when the site has none. */
    private static PatchPick pickAt(Tables.Row row, String site) {
        PatchPick pick = FarmingKeys.PICKS.get(site);
        if (pick == null) {
            throw row.error("no patch at " + site + " has a pick");
        }
        return pick;
    }

    /** A switch's value in the preset table; the other is {@link Tables#EMPTY}. */
    private static final String YES = "yes";

    /** Whether the row of this name switches its setting on. */
    private static boolean isOn(Tables.Named row, String name) {
        return row.of(name).flag(1, YES);
    }

    private static <E extends Enum<E>> Set<E> setOf(Tables.Row row, Class<E> type) {
        EnumSet<E> set = EnumSet.noneOf(type);
        set.addAll(row.constants(type, 1));
        return Collections.unmodifiableSet(set);
    }

    /** Where this run sorts among runs due together; lower goes first, starting at 1. */
    public int priorityOf(RunId run) {
        return runPriority.indexOf(run) + 1;
    }

    /**
     * Where this run sorts with the herb run lifted to the top, or not: the herb run takes
     * 1 and every run it passed moves down one, so the rest keep their order.
     */
    public int priorityOf(RunId run, boolean herbsFirst) {
        int preset = priorityOf(run);
        if (!herbsFirst) {
            return preset;
        }
        if (run == RunId.HERB) {
            return 1;
        }
        return preset < priorityOf(RunId.HERB) ? preset + 1 : preset;
    }

    /** The settings this preset sets, as the planner reads them. */
    public FarmingPreferences preferences() {
        return settings.build();
    }
}
