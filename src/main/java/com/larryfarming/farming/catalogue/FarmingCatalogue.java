package com.larryfarming.farming.catalogue;

import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.model.*;
import java.util.*;
import java.util.stream.Collectors;
import lombok.Value;

/**
 * Every farm run, encoded: its stops, the routes to each, and the crops it plants.
 *
 * <p>Each run is assembled from its family in {@link Families} and its sites in
 * {@link Site}, read from the stops table, which fails to load on any patch, crop or
 * capability it does not know.
 *
 * <p>Everything here is data. Deciding which runs are due, which rung a player can take
 * and what to show them belongs elsewhere.
 */
public final class FarmingCatalogue {

    private FarmingCatalogue() {
    }

    /** Assembled once, so every caller sees the same run objects. */
    private static final List<FarmingRun> RUNS = RunAssembler.assemble();

    private static final SeedPolicy SEED_POLICY = Seeds.policy();

    private static final Map<RunId, List<FarmingRun>> RUNS_BY_ID = Collections.unmodifiableMap(RUNS.stream()
            .collect(Collectors.groupingBy(FarmingRun::getId, () -> new EnumMap<>(RunId.class), Collectors.toUnmodifiableList())));

    /**
     * Every variant of each run, in run-id order. The herb run is in the catalogue once per
     * spellbook.
     */
    public static Map<RunId, List<FarmingRun>> runsById() {
        return RUNS_BY_ID;
    }

    /** The map regions of the patches at this arrival; empty for none. */
    public static Set<Integer> regionsAt(Arrival arrival) {
        return RUNS.stream().flatMap(run -> run.getStops().stream()).filter(stop -> stop.getArrival() == arrival)
                .flatMap(stop -> stop.getPatches().stream()).map(PatchRef::getRegionId).collect(Collectors.toSet());
    }

    /**
     * This run's stops in the order {@link Site} declares them. Reordering a run's walk
     * does not move this order, so a list the player reads, such as a crop grid, draws
     * from it to keep one fixed order.
     */
    public static List<RunStop> stopsInRegistryOrder(FarmingRun run) {
        return Site.values().stream().filter(site -> site.family() == run.getId() && site.books().contains(run.getSpellbook()))
                .map(site -> site.stop(run.getSpellbook())).filter(run.getStops()::contains).collect(Collectors.toUnmodifiableList());
    }

    /** A site the player may drop from a run: its key, its name, and one of its stops. */
    @Value
    public static class SiteSwitch {
        /** The {@code FarmingKeys} key that holds whether the runs visit it. */
        String key;
        /** Named for a player, as the run's settings list it: "Weiss". */
        String label;
        /** The site's stop on any book, for the gates every book's stop shares. */
        RunStop stop;
    }

    /**
     * The sites of this run the player may drop, in the order {@link Site} declares them,
     * which never moves. Empty for a run with no such sites.
     */
    public static List<SiteSwitch> siteSwitches(RunId run) {
        return Site.values().stream().filter(site -> site.switchKey() != null && site.family() == run)
                .map(site -> new SiteSwitch(site.switchKey(), site.switchLabel(), site.anyStop())).collect(Collectors.toUnmodifiableList());
    }

    /** The keys of {@link #siteSwitches}, in the same order, read without allocating. */
    public static List<String> siteKeys(RunId run) {
        return SITE_KEYS.getOrDefault(run, List.of());
    }

    private static final Map<RunId, List<String>> SITE_KEYS = Arrays.stream(RunId.values()).collect(Collectors.toMap(run -> run,
            run -> siteSwitches(run).stream().map(SiteSwitch::getKey).collect(Collectors.toUnmodifiableList())));

    /**
     * The key of the switchable site this patch belongs to, or null when it has none. A herb
     * farm's picked patches belong to its herb site, so they go only where it goes.
     */
    public static String siteKey(PatchRef patch) {
        return SITE_KEYS_BY_PATCH.get(patch);
    }

    private static final Map<PatchRef, String> SITE_KEYS_BY_PATCH = collectSiteKeysByPatch();

    private static Map<PatchRef, String> collectSiteKeysByPatch() {
        Map<PatchRef, String> keys = new HashMap<>();
        // A farm's patches share its herb patch's map region, and the stops table lists each
        // herb site before its farm's picks.
        Map<Integer, String> farms = new HashMap<>();
        for (Site site : Site.values()) {
            int region = site.patch().getRegionId();
            String key = FarmingKeys.PICKS.containsKey(site.name()) ? farms.get(region) : site.switchKey();
            if (key != null) {
                for (PatchRef patch : site.patches()) {
                    keys.put(patch, key);
                }
                if (site.family() == RunId.HERB) {
                    farms.put(region, key);
                }
            }
        }
        return Collections.unmodifiableMap(keys);
    }

    /** The pick that chooses this stop's crop, or null for a stop that isn't picked. */
    public static PatchPick pickOf(RunStop stop) {
        return PICKS_BY_PATCH.get(stop.primaryPatch());
    }

    /** Every picked patch and its pick, in the stops table's order. */
    public static Map<PatchRef, PatchPick> picksByPatch() {
        return PICKS_BY_PATCH;
    }

    private static final Map<PatchRef, PatchPick> PICKS_BY_PATCH = collectPicksByPatch();

    private static Map<PatchRef, PatchPick> collectPicksByPatch() {
        Map<PatchRef, PatchPick> picks = new LinkedHashMap<>();
        for (Site site : Site.values()) {
            PatchPick pick = FarmingKeys.PICKS.get(site.name());
            if (pick != null) {
                picks.put(site.patch(), pick);
            }
        }
        return Collections.unmodifiableMap(picks);
    }

    /**
     * The crops this stop may grow, best first: the default crop and any the player may
     * tick in its place, or for a picked stop every crop of its patch. Empty for a stop the
     * run's seeds fill.
     */
    public static List<Crop> cropChoices(RunStop stop) {
        if (!stop.isFixedCrop()) {
            return List.of();
        }
        if (stop.isPicked()) {
            return CropData.plantableIn(stop.patchType());
        }
        List<Crop> family = CropChoices.forPatch(stop.patchType());
        return family.contains(stop.getFixedCrop()) ? family : List.of(stop.getFixedCrop());
    }

    /**
     * How many herb runs pass between visits to this stop while it grows this crop.
     *
     * <p>The stop's own figure is the one source for its default crop, and answers for a
     * stop with no choice. {@link CropChoices} carries the figure only for the crops a
     * player may switch on in the default crop's place.
     */
    public static int everyNthRun(RunStop stop, Crop crop) {
        if (crop == null || crop == stop.getFixedCrop()) {
            return stop.getEveryNthRun();
        }
        int ofCrop = CropChoices.everyNthRun(crop);
        return ofCrop > 0 && cropChoices(stop).contains(crop) ? ofCrop : stop.getEveryNthRun();
    }

    public static SeedPolicy seedPolicy() {
        return SEED_POLICY;
    }

    /**
     * Some way to stand at a fairy ring, the half of every fairy ring rung that the player's
     * items and switches decide. The same instance every chain uses, so the planner can find
     * it inside a rung.
     */
    public static Requirement toAfairyRing() {
        return CatalogueLoader.loaded().toAfairyRing;
    }

    /**
     * Every approach a rung's walk leaves out: the ways onto the fairy rings and the spirit
     * trees, each with its walk from landing to network. The planner adds the walk of the way
     * in this account takes, which is why a ladder with such a rung is ranked per account.
     */
    public static Collection<Approach> approaches() {
        return CatalogueLoader.loaded().approaches.values();
    }

    /**
     * How to reach an arrival when several of its patches are being worked at once, or
     * empty when the lead stop's own chain serves.
     *
     * <p>Most arrivals need no combined chain. The exception is an arrival whose landing
     * spots fall between its patches, so the rung closest to one is furthest from the other.
     * Combined chains do not replace the stops' own chains: a trip working one patch still
     * uses that patch's ranking.
     *
     * <p>Empty is the common answer, not an error. Never hand the empty list to a route
     * resolver: it would report the place unreachable. Fall back to the lead stop's chain.
     */
    public static List<TravelOption> combinedRoute(Arrival arrival) {
        return CatalogueLoader.loaded().combined.get(arrival);
    }

    /**
     * Every Farming Guild patch a contract can name, which is everywhere a contracted crop
     * could be growing.
     *
     * <p>The spirit tree and anima patch are left out because no contract
     * asks for them.
     *
     * <p>The scheduler reads these patches to tell whether a contract has grown: the
     * contract varbits name the assigned crop but not whether it is ready.
     */
    public static List<PatchRef> contractPatches() {
        return CatalogueLoader.loaded().contractPatches;
    }

    /**
     * The patch that settles this capability, or null if it is not a patch question.
     *
     * <p>A few capabilities are patch states: a grown spirit tree is a travel option, and a
     * usable Weiss herb patch proves the fire of nourishment is lit. {@code PatchSight}
     * reads them. Only the spirit trees a chain offers a rung for count.
     */
    public static PatchRef patchFor(Capability capability) {
        return CatalogueLoader.loaded().patchFor.get(capability);
    }
}
