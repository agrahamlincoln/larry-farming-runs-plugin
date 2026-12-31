package com.larryfarming.farming.catalogue;

import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.model.*;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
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
    private static final List<FarmingRun> RUNS = Families.ALL.stream().map(FarmingCatalogue::assemble)
            .collect(Collectors.toUnmodifiableList());

    /** The one claim is Falador's magic, which the preset can switch off. */
    private static final List<Claim> CLAIMS = Preset.DEFAULT.isMagicAtFaladorWithEliteDiary() ? Site.values().stream()
            .filter(site -> site.claim() != null).map(site -> new Claim(site.patch(), site.claim()))
            .collect(Collectors.toUnmodifiableList()) : List.of();

    private static final Map<RunId, List<FarmingRun>> RUNS_BY_ID = Collections.unmodifiableMap(RUNS.stream()
            .collect(Collectors.groupingBy(FarmingRun::getId, () -> new EnumMap<>(RunId.class), Collectors.toUnmodifiableList())));

    /**
     * The family's run with its stops added; the family itself holds none. A run lists its
     * sites in the circuit's seat order, by the seat of each site's arrival, and at one
     * arrival in the order {@link Site} declares them, since the sort is stable.
     */
    private static FarmingRun assemble(FarmingRun family) {
        return family.toBuilder().stops(sitesOf(family).sorted(Comparator.comparingInt(site -> seat(site.arrival())))
                .map(site -> site.stop(family.getSpellbook())).collect(Collectors.toList())).build();
    }

    /** The sites of this run's family that its book works, in the order {@link Site} declares them. */
    private static Stream<Site> sitesOf(FarmingRun run) {
        return Site.values().stream().filter(site -> site.family() == run.getId() && site.books().contains(run.getSpellbook()));
    }

    /**
     * Where this arrival sits on the circuit. Lower comes first. Seats run 0..n-1 with no
     * gaps, and every {@link Arrival} has one.
     *
     * <p>The seats are the order a farm trip visits places in, authored once over every arrival
     * so a player walks the same learnable circuit each time, on every spellbook. Lunar keeps it
     * too: every Lunar herb stop is a teleport that works from anywhere, and the circuit keeps
     * walked neighbours from other families together. A trip is this order with the arrivals it
     * has no work at removed. The order is fixed; the travel is not.
     */
    public static int seat(Arrival arrival) {
        return CatalogueLoader.loaded().seats.get(arrival);
    }

    /**
     * Every variant of each run, in run-id order. The herb run is in the catalogue once per
     * spellbook.
     */
    public static Map<RunId, List<FarmingRun>> runsById() {
        return RUNS_BY_ID;
    }

    /** The map regions of the patches at this arrival; empty for none. */
    public static Set<Integer> regionsAt(Arrival arrival) {
        return Site.values().stream().filter(site -> site.arrival() == arrival).flatMap(site -> site.patches().stream())
                .map(PatchRef::getRegionId).collect(Collectors.toSet());
    }

    /**
     * This run's stops in the order {@link Site} declares them. Reordering a run's walk
     * does not move this order, so a list the player reads, such as a crop grid, draws
     * from it to keep one fixed order.
     */
    public static List<RunStop> stopsInRegistryOrder(FarmingRun run) {
        return sitesOf(run).map(site -> site.stop(run.getSpellbook())).filter(run.getStops()::contains).collect(Collectors.toUnmodifiableList());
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
        // A picked site shares its key with the one patch it works.
        FarmingKeys.PICKS.forEach((site, pick) -> picks.put(PatchRef.named(site), pick));
        return Collections.unmodifiableMap(picks);
    }

    /**
     * Herb runs between visits, from each crop's growth time against a herb's 80 minutes
     * (4 × 20 minutes). Growth times are the wiki's: whiteberries and poison ivy 8 × 20 (Bush
     * patch, Seeds); cactus 7 × 80 and potato cactus 7 × 10 (Special patches, Cactus
     * patches). A bush or cactus is replanted each visit, so its growth time, not its
     * regrowth, sets the pacing; a kept plant is visited when its produce has restocked. The
     * picked allotments and flower patches need no figure: every crop of theirs grows within
     * a herb run.
     *
     * <p>A bush or cactus crop missing here is offered nowhere. A figure is read only where the
     * crop stands in for the default crop: a stop's own default crop takes the stop's figure
     * ({@link #everyNthRun}), so the catalogue has one source for it.
     */
    private static final Map<Crop, Integer> EVERY_NTH_RUN = Map.of(Crop.WHITEBERRIES, 2,
            Crop.POISON_IVY, 2, Crop.POTATO_CACTUS, 1, Crop.CACTUS, 7);

    /**
     * The crops this kind of patch offers in place of the default crop, best first by Farming
     * level, or empty. The anima plants share a level, so they keep the crop table's order; a
     * player who ticks several plants the first of them they hold seeds for.
     */
    private static List<Crop> alternatives(PatchType type) {
        return CropData.plantableIn(type).stream().filter(crop -> type == PatchType.ANIMA || EVERY_NTH_RUN.containsKey(crop))
                .collect(Collectors.toUnmodifiableList());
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
        List<Crop> family = alternatives(stop.patchType());
        return family.contains(stop.getFixedCrop()) ? family : List.of(stop.getFixedCrop());
    }

    /**
     * How many herb runs pass between visits to this stop while it grows this crop.
     *
     * <p>The stop's own figure is the one source for its default crop, and answers for a
     * stop with no choice. {@link #EVERY_NTH_RUN} carries the figure only for the crops a
     * player may switch on in the default crop's place.
     */
    public static int everyNthRun(RunStop stop, Crop crop) {
        if (crop == null || crop == stop.getFixedCrop()) {
            return stop.getEveryNthRun();
        }
        return cropChoices(stop).contains(crop) ? EVERY_NTH_RUN.getOrDefault(crop, stop.getEveryNthRun()) : stop.getEveryNthRun();
    }

    /** The crops some patches keep for themselves once disease cannot touch them there. */
    public static List<Claim> claims() {
        return CLAIMS;
    }

    /**
     * Some way to stand at a fairy ring, the half of every fairy ring rung that the player's
     * items and switches decide. The same instance every chain uses, so the planner can find
     * it inside a rung.
     */
    public static Requirement toAfairyRing() {
        return CatalogueLoader.loaded().approaches.get(CatalogueLoader.FAIRY_RING_APPROACH).getWay();
    }

    /**
     * Every approach a rung's walk leaves out: the ways onto the fairy rings and the spirit
     * trees, each with its walk from landing to network. The planner adds the walk of the way
     * in this account takes, which is why a ladder with such a rung is ranked per account.
     */
    public static Collection<Approach> approaches() {
        return Collections.unmodifiableCollection(CatalogueLoader.loaded().approaches.values());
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
        return Collections.unmodifiableList(CatalogueLoader.loaded().contractPatches);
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
