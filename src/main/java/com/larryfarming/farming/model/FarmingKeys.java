package com.larryfarming.farming.model;

import com.larryfarming.data.Tables;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.CropData;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The config keys of every farming setting, spelled once.
 *
 * <p>The side panel writes these keys, the plugin listens for them, and the planner reads
 * them, all through this class. None is a {@code @ConfigItem}, so none shows on RuneLite's
 * settings page.
 */
public final class FarmingKeys {

    // Switches that plant nothing.
    public static final String PICK_FRUIT_IN_PASSING = "pickFruitInPassing";
    // Travel methods' keys come from the travel methods table: TravelMethod.getKey().
    // What the player says their house holds is keyed by each HouseItem: HouseItem.getKey().

    /**
     * Every site's key, each true while the run includes the site, in the stops table's
     * order: its {@code switch} lines. Callers read it as a set. Each key is named for its
     * place rather than derived from the site's key. The herb run's extras have their crop
     * switches or their picks instead.
     */
    public static final List<String> SITES;

    /**
     * The allotments and flower patches whose crop the player picks, in the stops table's
     * order: its {@code pick} lines. Keyed by site.
     */
    public static final Map<String, PatchPick> PICKS;

    static {
        List<String> sites = new ArrayList<>();
        Map<String, PatchPick> picks = new LinkedHashMap<>();
        String site = null;
        for (Tables.Row row : Tables.read("/com/larryfarming/stops.tsv")) {
            switch (row.text(0)) {
                case "site":
                    site = row.text(1);
                    break;
                case "switch":
                    sites.add(row.text(1));
                    break;
                // Under the site it picks for: the pick's key, the "For compost" key or - for a
                // patch with no bin, the farm, the picker's title, and the crop switches read
                // while the pick is unsaved.
                case "pick":
                    picks.put(site, new PatchPick(site, row.text(1), row.optionalText(2), row.text(3), row.text(4),
                            row.constants(Crop.class, 5)));
                    break;
            }
        }
        SITES = List.copyOf(sites);
        PICKS = Collections.unmodifiableMap(picks);
    }

    /** A pick's value when the patch plants nothing. */
    public static final String OFF = "OFF";

    // How the planner ranks and paces. The favourite herb and the herb to pre-plant each hold
    // a herb's Crop name, or NO_FAVOURITE; the others are booleans.
    public static final String FAVOURITE_HERB = "favouriteHerb";
    public static final String PREPLANT_GUILD_HERB = "preplantGuildHerb";
    public static final String PREPLANT_HERB = "preplantHerb";
    public static final String BEST_SEEDS_EVERYWHERE = "bestSeedsInEveryPatch";
    public static final String HERB_RUN_FIRST = "herbRunFirst";
    public static final String WAIT_FOR_EVERY_PATCH = "waitForEveryPatch";
    public static final String FRUIT_TREES_WAIT_FOR_SAPLINGS = "fruitTreesWaitForSaplings";
    public static final String REPLANT_GROWN_TREES = "replantGrownTrees";
    public static final String REPLANT_WITH_LOWER_TREES = "replantWithLowerTrees";
    public static final String PAY_TO_CLEAR_TREES = "payToClearTrees";
    public static final String COMPOST_WITH_FERTILE_SOIL = "compostWithFertileSoil";
    /** Each run's switch to wait for its {@link Preset#WAIT_LEVELS} level. Booleans. */
    public static final Map<RunId, String> LEVEL_WAITS = Map.of(RunId.HERB, "herbRunsWaitForLevel",
            RunId.CORAL, "coralWaitsForLevel");
    /**
     * Each run's switch to pay the farmers to protect what it plants. Booleans. The herb run's
     * covers its allotments, bushes and cactus.
     */
    public static final Map<RunId, String> PAYS = Map.of(RunId.REGULAR_TREE, "treeRunPays", RunId.FRUIT_TREE, "fruitTreeRunPays",
            RunId.HARDWOOD, "hardwoodRunPays", RunId.CALQUAT, "calquatRunPays", RunId.HERB, "herbRunPays",
            RunId.SEAWEED, "seaweedRunPays", RunId.CORAL, "coralRunPays");

    // The compost thresholds hold whole numbers.
    public static final String MAKE_COMPOST_BELOW = "makeCompostBelow";
    public static final String STOP_COMPOST_AT = "stopCompostAt";
    /**
     * The longest run after a teleport a route may ask for on every run that does not grow
     * slowly, in whole seconds.
     */
    public static final String LONGEST_RUN_SECONDS = "longestRunSeconds";
    /** The same limit for the runs that grow slowly (trees, Hespori and anima), which come round far less often. */
    public static final String LONGEST_TREE_RUN_SECONDS = "longestTreeRunSeconds";
    /** How much quicker a route that spends a consumable must be to be taken, in whole seconds. */
    public static final String TELEPORT_SAVES_SECONDS = "teleportSavesSeconds";
    /**
     * The shared switch for every teleport tablet. While it is saved off every tablet is
     * off, whatever its own switch says. Otherwise each tablet's own switch decides.
     */
    public static final String TELEPORT_TABLETS = "useTeleportTablets";

    /** The favourite herb's value when there is none, and the herb to pre-plant's when none is named. */
    public static final String NO_FAVOURITE = "none";

    /** Each crop's tick, for every crop {@link FarmingPreferences#hasAswitch} accepts. */
    public static final Map<Crop, String> CROPS = Collections.unmodifiableMap(CropData.values().stream()
            .filter(data -> !data.getConfigKey().isEmpty())
            .collect(Collectors.toMap(CropData::getCrop, CropData::getConfigKey, (first, second) -> first, () -> new EnumMap<>(Crop.class))));

    private static final Set<String> ALL = allKeys();

    private FarmingKeys() {
    }

    private static Set<String> allKeys() {
        Set<String> all = new HashSet<>(CROPS.values());
        all.addAll(List.of(PICK_FRUIT_IN_PASSING, FAVOURITE_HERB, PREPLANT_GUILD_HERB, PREPLANT_HERB, BEST_SEEDS_EVERYWHERE, HERB_RUN_FIRST,
                WAIT_FOR_EVERY_PATCH, FRUIT_TREES_WAIT_FOR_SAPLINGS, REPLANT_GROWN_TREES, REPLANT_WITH_LOWER_TREES, PAY_TO_CLEAR_TREES,
                COMPOST_WITH_FERTILE_SOIL,
                MAKE_COMPOST_BELOW, STOP_COMPOST_AT, LONGEST_RUN_SECONDS, LONGEST_TREE_RUN_SECONDS, TELEPORT_SAVES_SECONDS, TELEPORT_TABLETS));
        for (TravelMethod method : TravelMethod.values()) {
            all.add(method.getKey());
        }
        all.addAll(SITES);
        all.addAll(LEVEL_WAITS.values());
        all.addAll(PAYS.values());
        for (PatchPick pick : PICKS.values()) {
            all.add(pick.getKey());
            if (pick.getCompostKey() != null) {
                all.add(pick.getCompostKey());
            }
        }
        for (HouseItem item : HouseItem.all()) {
            all.add(item.getKey());
        }
        return Collections.unmodifiableSet(all);
    }

    /** Every key a farming setting is saved under. */
    public static Set<String> all() {
        return ALL;
    }
}
