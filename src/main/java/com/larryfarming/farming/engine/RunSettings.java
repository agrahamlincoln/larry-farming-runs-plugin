package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.catalogue.*;
import com.larryfarming.engine.ItemCounts;
import com.larryfarming.farming.detection.*;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.*;
import com.larryfarming.snapshot.*;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import lombok.AccessLevel;
import lombok.RequiredArgsConstructor;

/**
 * The farming settings the panel draws under each run, read off the run's structure and the
 * player's preferences, plus the travel switches.
 *
 * <p>A run's controls follow from what defines it, the same test {@link PlantingGate} uses
 * to switch it off: the herb rotation and each tree family take a tick per crop, and a run
 * of one switchable crop takes one checkbox. Calquat has site switches as well, so it opens
 * like the tree runs, onto one square for its crop. A run of several switchable crops, the
 * anima plants or coral's frags, takes a square per crop.
 *
 * <p>Each control carries its {@link FarmingKeys} key, because the snapshot takes it to the
 * panel, which passes a click back to the plugin unread.
 *
 * <p>An instance holds one run's values while its settings are drawn; every public method
 * is static.
 */
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public final class RunSettings {

    /** A switched-off run's status in {@code FarmingAdvice.switchedOff}. */
    public static final String STATUS_OFF = "OFF";

    /** The Farming levels a bite of garden pie adds. */
    static final int GARDEN_PIE_BOOST = 3;

    private final RunId id;
    private final FarmingPreferences prefs;
    /** {@link #farmingLevel}. A crop above it is locked, unless the garden pie the player plants on reaches it. */
    private final int level;
    /** A checkbox per site this run may drop. */
    private final List<FarmingSettingChoice> sites;
    private final boolean castsFertileSoil;
    /** {@link #quietPicks} for these preferences, this player and this sight. */
    private final Set<String> quiet;
    private final CompostStock compost;

    /**
     * The runs the player has switched off, as rows for the panel to draw dimmed. The panel puts
     * them after the scheduled runs, in priority order among themselves.
     */
    public static List<FarmingRunStatus> switchedOff(FarmingPreferences prefs) {
        List<FarmingRunStatus> off = new ArrayList<>();
        FarmingCatalogue.runsById().forEach((id, variants) -> {
            if (!PlantingGate.silencesWholeRun(variants.get(0), prefs)) {
                return;
            }
            // Named, so a run whose crop switches are still on does not read as plainly off.
            String detail = prefs.dropsEverySiteOf(FarmingCatalogue.siteKeys(id)) ? "no patches on" : "off";
            off.add(new FarmingRunStatus(id.name(), id.getDisplayName(), STATUS_OFF, detail, 0L, id.getIconItemId(), false, false));
        });
        off.sort(Comparator.comparingInt(s -> RunId.valueOf(s.getRunId()).getPriority()));
        return off;
    }

    /**
     * The settings behind every run that has any.
     *
     * @param sight what the patches were last seen holding, which settles whether some
     *     sites are open, such as Weiss once its patch has been seen
     * @param quiet {@link #quietPicks} for these preferences, this player and this sight
     */
    public static List<FarmingRunSettings> forRuns(FarmingPreferences prefs, PlayerState state, PatchSight sight,
            CompostStock compost, Set<String> quiet) {
        int level = farmingLevel(state);
        List<FarmingRunSettings> all = new ArrayList<>();
        FarmingCatalogue.runsById().forEach((id, variants) -> {
            // A checkbox per site the run may drop, in the registry's fixed order. A site the
            // account cannot reach yet is locked: its own gate is shut, as Harmony is before
            // the elite Morytania diary, or the place itself is, as Weiss is before its fire.
            // A locked site's tip says what opens it, since a padlock alone leaves the player
            // guessing.
            List<FarmingSettingChoice> sites = new ArrayList<>();
            for (FarmingCatalogue.SiteSwitch site : FarmingCatalogue.siteSwitches(id)) {
                String why = whyShut(site.getStop(), state, sight);
                sites.add(new FarmingSettingChoice(site.getKey(), site.getLabel(), 0, null, 0,
                        prefs.visits(site.getKey()), false, why != null).withTip(why));
            }
            FarmingRunSettings settings = new RunSettings(id, prefs, level, sites,
                    FertileSoil.couldCast(state), quiet, compost).forRun(variants);
            if (settings == null) {
                return;
            }
            // Offered where a crop in the block is in a pie's reach, or to be switched off. A
            // run drawn as one checkbox on its row stays one.
            if (settings.getShape() == FarmingRunSettings.Shape.SEEDS && (prefs.boostsWithGardenPie()
                    || Stream.concat(Stream.of(settings.getChoices(), settings.getExtras()),
                            Stream.ofNullable(settings.getPatchPicks()).flatMap(List::stream).map(FarmingPatchPick::getOptions))
                            .flatMap(List::stream).anyMatch(crop -> crop.getLevel() > level && crop.getLevel() <= level + GARDEN_PIE_BOOST))) {
                List<FarmingSettingChoice> switches = new ArrayList<>(settings.getSwitches());
                switches.add(checkbox(FarmingKeys.BOOST_WITH_GARDEN_PIE, "Plant on a garden pie boost", prefs.boostsWithGardenPie())
                        .withTip("Plant crops up to 3 Farming levels above yours by eating a garden pie at the patch."
                                + " Applies to every run."));
                settings = settings.toBuilder().switches(switches).build();
            }
            all.add(settings);
        });
        return all;
    }

    /** Null for a run the player has no say over. */
    private FarmingRunSettings forRun(List<FarmingRun> variants) {
        // Jane decides what the contract grows, so its block holds no crop.
        if (id == RunId.CONTRACT) {
            return seeds(List.of()).switches(List.of(checkbox(FarmingKeys.CLEAR_FOR_CONTRACTS, "Dig up crops for contracts",
                    prefs.clearsForContracts()).withTip("Clear a crop still growing in the Farming Guild when a contract"
                            + " needs its patch. Off, the contract waits for the crop to finish."))).build();
        }
        FarmingRun run = variants.get(0);
        if (run.getSeedPatchType() != null) {
            return forNamedSeeds(run.getSeedPatchType());
        }
        return PlantingGate.rotationFamilyOf(run) == PatchType.HERB ? herbs(variants)
                : aSquarePerCrop(switchableFixedCrops(variants), "Plant one of");
    }

    /**
     * A run naming its own seeds: a tick per crop of a tree family or of coral, or its one
     * crop.
     */
    private FarmingRunSettings forNamedSeeds(PatchType family) {
        List<Crop> trees = FarmingPreferences.familyChoices(family);
        if (!trees.isEmpty()) {
            List<FarmingSettingChoice> switches = ownSwitches();
            if (family == PatchType.FRUIT_TREE) {
                switches.addAll(0, List.of(checkbox(FarmingKeys.PICK_FRUIT_IN_PASSING, "Pick fruit from trees you pass",
                        prefs.picksFruitInPassing()), checkbox(FarmingKeys.FRUIT_TREES_WAIT_FOR_SAPLINGS,
                        "Wait for a sapling for every patch", prefs.fruitTreesWaitForSaplings()),
                        checkbox(FarmingKeys.REPLANT_GROWN_TREES, "Replant grown trees", prefs.replantsGrownTrees())
                                .withTip("Chop down a grown tree and replant it when you have a sapling as good or better,"
                                        + " to earn its health check again.")));
            }
            switches.add(checkbox(FarmingKeys.REPLANT_WITH_LOWER_TREES, "Replant with lower trees", prefs.plantsLowerTrees())
                    .withTip("When a grown tree is due to be replanted, use any sapling you have, even a lower-level one."
                            + " Applies to every tree run."));
            switches.add(checkbox(FarmingKeys.PAY_TO_CLEAR_TREES, "Pay to clear grown trees", prefs.paysToClearTrees())
                    .withTip("Pay the gardener 200 coins to clear a grown tree, so you bring no axe and get no logs."
                            + " Applies to every tree run."));
            // The tree drawn, not its sapling: every sapling shares one pot sprite.
            return seeds(byLevel(trees).stream().map(crop -> toggle(crop, crop.getItemId(), null)).collect(Collectors.toList()))
                    .choicesCaption("Trees to plant").switches(switches).build();
        }
        List<Crop> crops = CropData.plantableIn(family);
        return crops.stream().allMatch(FarmingPreferences::hasAswitch) ? aSquarePerCrop(byLevel(crops), "Frags to plant") : null;
    }

    /** The crops in Farming level order, lowest first, as every grid draws them. */
    private static List<Crop> byLevel(List<Crop> crops) {
        return crops.stream().sorted(Comparator.comparingInt(c -> CropData.forCrop(c).getFarmingLevel())).collect(Collectors.toList());
    }

    /**
     * The herb grid in Farming level order and the crops the run plants in passing.
     */
    private FarmingRunSettings herbs(List<FarmingRun> variants) {
        // The herb drawn, not its seed: every herb seed is the same pile of seeds. The tags
        // are longer than the bag's one-letter ones, since here they are the only name.
        List<Crop> herbs = byLevel(FarmingPreferences.HERB_CHOICES);
        List<FarmingSettingChoice> seeds = herbs.stream()
                .map(herb -> toggle(herb, herb.getItemId(), CropData.forCrop(herb).getGridTag())).collect(Collectors.toList());
        // The inventory's own tags. Only herbs and saplings draw one in the bag, but here each
        // extra stands beside the herbs and wants a name.
        List<FarmingSettingChoice> extras = storedTagToggles(switchableFixedCrops(variants));
        // The level wait and the spell are each drawn only where they do something: the wait
        // below the level it waits for, and the spell for a player who could cast it.
        List<FarmingSettingChoice> switches = ownSwitches();
        switches.add(checkbox(FarmingKeys.PREPLANT_GUILD_HERB, "Pre-plant a herb for contracts", prefs.preplantsGuildHerb())
                .withTip("Plant a herb in the Farming Guild and leave it ripe until a contract asks for one."));
        switches.add(checkbox(FarmingKeys.REPLANT_BUSHES, "Replant grown bushes and cactus", prefs.replantsBushes())
                .withTip("Dig up a grown bush or cactus and plant a fresh one, to earn its health check again."
                        + " Off, it is picked and left standing, and needs no seed."));
        switches.add(checkbox(FarmingKeys.PACK_PLAIN_HERB_SACK, "Pack a plain herb sack", prefs.packsPlainHerbSack())
                .withTip("A plain herb sack holds 30 of each grimy herb. A silklined one is packed either way."));
        if (castsFertileSoil) {
            switches.add(checkbox(FarmingKeys.COMPOST_WITH_FERTILE_SOIL,
                    "Cast Fertile Soil with volcanic ash", prefs.compostsWithFertileSoil()));
        }
        List<FarmingPatchPick> patchPicks = patchPicks();
        // The thresholds, the stock and the paused line show only while some allotment would
        // plant for compost. The thresholds come last, so the stock sits under them and their
        // coming and going moves no other row.
        boolean composting = patchPicks.stream().anyMatch(FarmingPatchPick::isComposting);
        List<FarmingSettingPick> picks = new ArrayList<>();
        // No favourite, then every herb the grid ticks, in the grid's order.
        picks.add(herbPick(FarmingKeys.FAVOURITE_HERB, "Favourite herb", "None", herbs,
                prefs.favouriteHerb(), "Planted before your other herbs"));
        picks.add(new FarmingSettingPick(FarmingKeys.BEST_SEEDS_EVERYWHERE, "Best seeds in", FarmingSettingPick.Shape.CHIPS, List.of(
                        new FarmingSettingPick.Option("false", "Bonus patches", "The few patches with the biggest yield bonus"),
                        new FarmingSettingPick.Option("true", "All", null)), String.valueOf(prefs.plantsBestSeedsEverywhere()), null));
        // Drawn only while the guild patch is pre-planted: whichever the player holds more
        // seeds of, then each herb the preset pre-plants.
        if (prefs.preplantsGuildHerb()) {
            picks.add(herbPick(FarmingKeys.PREPLANT_HERB, "Herb to pre-plant", "Most seeds", Preset.DEFAULT.getPreplantHerbs(),
                    prefs.preplantHerb(), null));
        }
        String stocked = null;
        if (composting) {
            stocked = compost.stockedLine(prefs.makeCompostBelow());
            // Each offers only steps that keep "Stop at" above "Restock below", so the saved
            // pair is the pair in force.
            picks.add(steps(FarmingSettingPick.Shape.DROPDOWN, FarmingKeys.MAKE_COMPOST_BELOW, "Restock below",
                    FarmingPreferences.COMPOST_STEP, prefs.stopCompostAt() - FarmingPreferences.COMPOST_STEP, prefs.makeCompostBelow(),
                    "Make compost again when your stock drops below this many uses"));
            picks.add(steps(FarmingSettingPick.Shape.DROPDOWN, FarmingKeys.STOP_COMPOST_AT, "Stop at",
                    prefs.makeCompostBelow() + FarmingPreferences.COMPOST_STEP, FarmingPreferences.COMPOST_MOST, prefs.stopCompostAt(),
                    "Stop making compost once you have this many uses"));
        }
        return seeds(seeds).choicesCaption("Herbs to plant").extras(extras).patchPicks(patchPicks)
                .switches(switches).picks(picks).paused(composting ? compost.pausedLine(prefs.makeCompostBelow()) : null)
                .stocked(stocked).stockedTip(stocked == null ? null : String.format(Locale.ENGLISH,
                        "Stop making compost until your stock drops below %,d", prefs.makeCompostBelow())).build();
    }

    /**
     * A dropdown naming one herb or none: the {@code none} entry, then each herb.
     *
     * @param named the herb picked, or null for none
     */
    private static FarmingSettingPick herbPick(String key, String label, String none, Collection<Crop> herbs, Crop named, String hint) {
        List<FarmingSettingPick.Option> options = new ArrayList<>();
        options.add(new FarmingSettingPick.Option(FarmingKeys.NO_FAVOURITE, none, null));
        for (Crop herb : herbs) {
            options.add(new FarmingSettingPick.Option(herb.name(), herb.getDisplayName(), null));
        }
        return new FarmingSettingPick(key, label, FarmingSettingPick.Shape.DROPDOWN, options,
                named == null ? FarmingKeys.NO_FAVOURITE : named.name(), hint);
    }

    /**
     * Each step from {@code least} to {@code most}: a slider of seconds, or a dropdown of
     * compost uses.
     */
    private static FarmingSettingPick steps(FarmingSettingPick.Shape shape, String key, String label, int least, int most, int selected,
            String hint) {
        boolean slider = shape == FarmingSettingPick.Shape.SLIDER;
        List<FarmingSettingPick.Option> steps = new ArrayList<>();
        for (int step = least; step <= most; step += slider ? 1 : FarmingPreferences.COMPOST_STEP) {
            steps.add(new FarmingSettingPick.Option(String.valueOf(step), String.format(Locale.ENGLISH, slider ? "%d s" : "%,d", step), null));
        }
        return new FarmingSettingPick(key, label, shape, steps, String.valueOf(selected), hint);
    }

    /**
     * Each allotment and flower patch, in the stops table's order, which groups them by farm.
     * Each offers Off, then every crop of its patch in level order. A quiet preset pick shows
     * as picked: it plants once the account can. A farm whose herb patch is switched off or
     * shut to the account, as Harmony is before the elite Morytania diary, shows none: its
     * patches are worked only beside the herb patch.
     */
    private List<FarmingPatchPick> patchPicks() {
        List<FarmingPatchPick> picks = new ArrayList<>();
        FarmingCatalogue.picksByPatch().forEach((patch, pick) -> {
            String herb = FarmingCatalogue.siteKey(patch);
            if (sites.stream().anyMatch(site -> site.getKey().equals(herb) && (!site.isOn() || site.isLocked()))) {
                return;
            }
            Crop picked = prefs.picks().get(pick.getSite());
            List<FarmingSettingChoice> options = new ArrayList<>();
            options.add(new FarmingSettingChoice(FarmingKeys.OFF, "Off", 0, "OFF", 0, picked == null, false, false));
            for (Crop crop : byLevel(CropData.plantableIn(patch.type()))) {
                CropData data = CropData.forCrop(crop);
                options.add(new FarmingSettingChoice(crop.name(), crop.getDisplayName(), crop.getItemId(), data.getStoredTag(),
                        data.getFarmingLevel(), crop == picked, false, data.getFarmingLevel() > level + prefs.plantingBoost()));
            }
            picks.add(new FarmingPatchPick(pick.getFarm(), pick.getTitle(), pick.getKey(), pick.getCompostKey(),
                    prefs.plantsForCompost(pick.getSite()), CompostBins.composts(pick.getSite(), prefs, quiet), options));
        });
        return picks;
    }

    /**
     * The keys of every site this account certainly cannot work yet, the ones the sites list
     * locks. Empty for an unread state.
     */
    static Set<String> shutSites(PlayerState state, PatchSight sight) {
        Set<String> shut = new HashSet<>();
        for (RunId id : RunId.values()) {
            for (FarmingCatalogue.SiteSwitch site : FarmingCatalogue.siteSwitches(id)) {
                if (whyShut(site.getStop(), state, sight) != null) {
                    shut.add(site.getKey());
                }
            }
        }
        return shut;
    }

    /**
     * What keeps this account from working the stop, as one sentence for a player ("Needs the
     * elite Morytania diary"), or null when it certainly can or it is not yet known. An unread
     * answer leaves it open, so a login still being read locks nothing.
     */
    private static String whyShut(RunStop stop, PlayerState state, PatchSight sight) {
        if (state == null) {
            return null;
        }
        if (RunAvailability.of(stop.getGate(), state) == CapabilityState.LACK) {
            return StopRowWriter.capitalise(RunAvailability.shortfall(stop.getGate(), state));
        }
        Capability access = stop.getAccessGate();
        if (access == null) {
            return null;
        }
        CapabilityVerdict verdict = CapabilitySources.resolve(access, state, sight, HouseSight.unseen(), Set.of());
        return verdict.getState() == CapabilityState.LACK ? StopRowWriter.capitalise(verdict.getBecause()) : null;
    }

    /**
     * The travel sliders, each with a stop a second: the longest run after a teleport a route
     * may ask for, herb runs first and then the runs that grow slowly, and what a spent
     * teleport must save.
     */
    public static List<FarmingSettingPick> travelSliders(FarmingPreferences prefs) {
        FarmingSettingPick.Shape slider = FarmingSettingPick.Shape.SLIDER;
        return List.of(steps(slider, FarmingKeys.LONGEST_RUN_SECONDS, "Herb runs", FarmingPreferences.RUN_LEAST_SECONDS,
                        FarmingPreferences.RUN_MOST_SECONDS, prefs.longestRunSeconds(),
                        "Longest run from a teleport to a herb, allotment, flower, bush, cactus, mushroom, belladonna, seaweed, coral or contract patch"),
                steps(slider, FarmingKeys.LONGEST_TREE_RUN_SECONDS, "Tree runs", FarmingPreferences.RUN_LEAST_SECONDS,
                        FarmingPreferences.RUN_MOST_SECONDS, prefs.longestTreeRunSeconds(),
                        "Longest run from a teleport to a tree, fruit tree, calquat, hardwood, Hespori or anima patch"),
                steps(slider, FarmingKeys.TELEPORT_SAVES_SECONDS, "Spend to save", 0, FarmingPreferences.SAVES_MOST_SECONDS, prefs.teleportSavesSeconds(),
                        "Runes, tablets and scrolls must beat other routes by more than this"));
    }

    /** Which run leads when herbs and hardwood are due together: herbs or hardwood. */
    public static FarmingSettingPick runFirst(FarmingPreferences prefs) {
        return new FarmingSettingPick(FarmingKeys.HERB_RUN_FIRST, "Herbs and hardwood both ready", FarmingSettingPick.Shape.CHIPS, List.of(
                        new FarmingSettingPick.Option("true", "Herbs first", null),
                        new FarmingSettingPick.Option("false", "Hardwood first", null)), String.valueOf(prefs.herbRunFirst()), null);
    }

    /** Whether a run starts once one patch needs a visit, or holds back until all of them do. */
    public static FarmingSettingPick waitForEveryPatch(FarmingPreferences prefs) {
        return new FarmingSettingPick(FarmingKeys.WAIT_FOR_EVERY_PATCH, "Start a run once", FarmingSettingPick.Shape.CHIPS, List.of(
                        new FarmingSettingPick.Option("false", "Any patch is ready", null),
                        new FarmingSettingPick.Option("true", "All are ready", null)), String.valueOf(prefs.waitsForEveryPatch()), null);
    }

    /**
     * Every switchable crop the runs' fixed-crop stops may grow, in registry order rather
     * than route order so the grid never moves when a route does, each stop's crops lowest
     * level first as the grids draw them.
     */
    private static Set<Crop> switchableFixedCrops(List<FarmingRun> variants) {
        Set<Crop> crops = new LinkedHashSet<>();
        for (FarmingRun run : variants) {
            for (RunStop stop : FarmingCatalogue.stopsInRegistryOrder(run)) {
                if (!stop.isPlanting() || stop.isPicked()) {
                    continue;
                }
                for (Crop crop : byLevel(FarmingCatalogue.cropChoices(stop))) {
                    if (FarmingPreferences.hasAswitch(crop) && !FarmingPreferences.HERB_CHOICES.contains(crop)) {
                        crops.add(crop);
                    }
                }
            }
        }
        return crops;
    }

    /**
     * A run whose patches take any of several crops, as the anima plant and the coral frags
     * do: a square per crop, drawn as its seed with the inventory's tag, as the tree runs open.
     * Null for no crop.
     *
     * <p>A run of one switchable crop has no such grid. With no site switches and no switch of
     * its own it takes a checkbox on its row, drawn as its seed. Otherwise, as calquat and
     * seaweed do, it opens like the tree runs: its crop is one square, drawn as the crop
     * itself, above its switches.
     */
    private FarmingRunSettings aSquarePerCrop(Collection<Crop> crops, String caption) {
        if (crops.isEmpty()) {
            return null;
        }
        if (crops.size() > 1) {
            return seeds(storedTagToggles(crops)).choicesCaption(caption).build();
        }
        Crop crop = crops.iterator().next();
        if (sites.isEmpty() && ownSwitches().isEmpty()) {
            // The block's builder, redrawn as the one checkbox on the run's row, which lists no site.
            return seeds(List.of()).shape(FarmingRunSettings.Shape.SWITCH).sites(null)
                    .runSwitch(toggle(crop, CropData.forCrop(crop).getSeedItemId(), null)).build();
        }
        return seeds(List.of(toggle(crop, crop.getItemId(), null))).build();
    }

    /** A tick per crop, drawn as its seed with the inventory's tag. */
    private List<FarmingSettingChoice> storedTagToggles(Collection<Crop> crops) {
        return crops.stream().map(CropData::forCrop).map(data -> toggle(data.getCrop(), data.getSeedItemId(), data.getStoredTag()))
                .collect(Collectors.toList());
    }

    /**
     * A run's settings drawn as a block of seeds over its sites, with no extras, and no switch
     * but its own until the caller sets them.
     */
    private FarmingRunSettings.FarmingRunSettingsBuilder seeds(List<FarmingSettingChoice> choices) {
        return FarmingRunSettings.builder().runId(id.name()).shape(FarmingRunSettings.Shape.SEEDS).choices(choices)
                .sites(sites).extras(List.of()).switches(ownSwitches());
    }

    /**
     * The switches every run's block starts with: its {@link FarmingKeys#LEVEL_WAITS} switch
     * while the player is below its level, and its {@link FarmingKeys#PAYS} switch. A run with
     * either opens a block to show them.
     */
    private List<FarmingSettingChoice> ownSwitches() {
        List<FarmingSettingChoice> own = new ArrayList<>();
        Integer wait = Preset.WAIT_LEVELS.get(id);
        if (wait != null && level < wait) {
            own.add(checkbox(FarmingKeys.LEVEL_WAITS.get(id), "Wait for " + wait + " Farming", prefs.levelWaits().contains(id)));
        }
        if (FarmingKeys.PAYS.containsKey(id)) {
            own.add(checkbox(FarmingKeys.PAYS.get(id), "Pay the farmers", prefs.paysFarmers().contains(id))
                    .withTip("Pay the farmers to protect what you plant, with what you already own."));
        }
        return own;
    }

    /** One crop's tick, drawn as the item given: a click writes the opposite of what is set. */
    private FarmingSettingChoice toggle(Crop crop, int itemId, String tag) {
        CropData data = CropData.forCrop(crop);
        return new FarmingSettingChoice(FarmingKeys.CROPS.get(crop), crop.getDisplayName(), itemId, tag != null ? tag : data.getTag(),
                data.getFarmingLevel(), prefs.allows(crop), false, data.getFarmingLevel() > level + prefs.plantingBoost());
    }

    private static FarmingSettingChoice checkbox(String key, String label, boolean on) {
        return new FarmingSettingChoice(key, label, 0, null, 0, on, false, false);
    }

    /**
     * The picked patches whose crop is the preset's and the account can't plant: above its
     * Farming level, or certainly out of the seed with none of the crop in the patch to
     * pick. They say nothing until the account can plant them. A crop the player picked
     * keeps its reasons.
     */
    static Set<String> quietPicks(FarmingPreferences prefs, PlayerState state, PatchSight sight) {
        Set<String> quiet = new HashSet<>();
        for (Map.Entry<PatchRef, PatchPick> picked : FarmingCatalogue.picksByPatch().entrySet()) {
            String site = picked.getValue().getSite();
            Crop crop = prefs.picks().get(site);
            CropData data = crop == null ? null : CropData.forCrop(crop);
            if (data == null || prefs.picksChosen().contains(site)) {
                continue;
            }
            PatchPrediction seen = sight.at(picked.getKey());
            boolean standing = seen != null && seen.getCrop() == crop;
            if (FixedCrops.belowLevel(state, data, prefs)
                    || !standing && SeedSelector.definitelyOutOf(crop, state, data.getSeedsPerPatch(), prefs)) {
                quiet.add(site);
            }
        }
        return quiet;
    }

    /**
     * The player's Farming level, or one far above every crop's when the game has not
     * reported it, so an unread level locks nothing and a boost added to it cannot overflow.
     */
    static int farmingLevel(PlayerState state) {
        if (state == null || state.getSkills() == null || !state.getSkills().containsKey(Skill.FARMING)) {
            return Short.MAX_VALUE;
        }
        return state.getSkillLevel(Skill.FARMING);
    }

    // --- Travel --------------------------------------------------------------

    /**
     * The travel squares in a fold per group, each group in {@link TravelMethod}'s order,
     * which never moves. A click writes the opposite of what is set. A square for a method
     * the player has nothing for is marked missing; a house method greys only when the house
     * holds none of it, seen or declared.
     */
    public static List<FarmingSettingGroup> travelGroups(FarmingPreferences prefs, PlayerState state, HouseSight house) {
        List<FarmingSettingGroup> groups = new ArrayList<>();
        for (TravelMethod.Group group : TravelMethod.Group.values()) {
            List<FarmingSettingChoice> inGroup = new ArrayList<>();
            for (TravelMethod method : TravelMethod.values()) {
                if (method.getGroup() != group) {
                    continue;
                }
                int sprite = method == TravelMethod.SPELLBOOK_SWAP ? Teleports.SPELLBOOK_SWAP.getSpriteId()
                        : method.getCapabilities().isEmpty() ? 0 : Teleports.iconFor(method.getCapabilities().get(0));
                boolean missing = !owns(method, state, house, prefs.houseDeclared());
                inGroup.add(new FarmingSettingChoice(method.getKey(), method.getLabel(),
                        // Its icon item, otherwise its first capability's.
                        sprite > 0 ? 0 : method.getIconItemId() > 0 ? method.getIconItemId() : CarryItems.iconFor(method.getCapabilities().get(0)),
                        method.getTag(), 0, prefs.uses(method), missing, false, sprite,
                        missing ? missingNote(method, state, house, prefs.houseDeclared()) : null, false, null));
            }
            groups.add(new FarmingSettingGroup(group.getLabel(), inGroup));
        }
        return groups;
    }

    /**
     * Why a missing square is missing, where "None seen yet" would mislead: furniture the house
     * was seen without, or a diary reward whose tier is not earned. A player holding Explorer's
     * ring 1 owns the ring, but no route can use it.
     */
    private static String missingNote(TravelMethod method, PlayerState state, HouseSight house, Set<Capability> houseDeclared) {
        List<Capability> capabilities = method.getCapabilities();
        if (capabilities.isEmpty()) {
            return null;
        }
        // Furniture the house was seen without, every piece of it.
        if (capabilities.stream().allMatch(capability -> CapabilitySources.houseSighting(capability, house) == HouseSighting.ABSENT)) {
            return capabilities.size() == 1 ? "Not built" : "None built";
        }
        Capability first = capabilities.get(0);
        return DiaryRewards.earnedBy(first) == null ? null
                : StopRowWriter.capitalise(CapabilitySources.resolve(first, state, PatchSight.blind(), house, houseDeclared).getBecause());
    }

    /**
     * Whether the player has anything this method uses: one of its items, the one tablet or
     * rune it switches, or Spellbook Swap's level and quest. An unread answer counts as owned,
     * so an unopened bank never greys a square. A house item counts as owned while declared and
     * not seen otherwise.
     */
    private static boolean owns(TravelMethod method, PlayerState state, HouseSight house, Set<Capability> houseDeclared) {
        if (state == null) {
            return true;
        }
        if (method == TravelMethod.SPELLBOOK_SWAP) {
            // Whether Spellbook Swap's Magic level and quest are met. A quest not yet read
            // leaves it open, as an unread bank does an item.
            TeleportMeans swap = Teleports.SPELLBOOK_SWAP;
            if (state.getSkills() != null && state.getSkills().containsKey(Skill.MAGIC)
                    && state.getSkillLevel(Skill.MAGIC) < swap.getMagicLevel()) {
                return false;
            }
            QuestStatus quest = state.getQuests().get(swap.getQuestName());
            return quest == null || quest == QuestStatus.COMPLETED;
        }
        // A place's tablet and a combination rune draw the one item they switch.
        if (method.getCapabilities().isEmpty()) {
            return state.getBankLastSeen() == null || ItemCounts.ownsAny(state, method.getIconItemId());
        }
        return method.getCapabilities().stream().anyMatch(capability ->
                CapabilitySources.resolve(capability, state, PatchSight.blind(), house, houseDeclared).getState() != CapabilityState.LACK);
    }

    // --- The house -----------------------------------------------------------

    /**
     * Every house item as a row under its group, in {@link HouseItem}'s order, and how much
     * of the house Larry has seen. An item Larry has seen is settled by the sighting and
     * takes no click; an item a level or quest rules out is locked, seen or not, unless seen
     * built. Every other item is the player's declaration.
     */
    public static FarmingHouse house(FarmingPreferences prefs, PlayerState state, HouseSight house) {
        Map<HouseItem.Group, List<FarmingSettingChoice>> rows = new EnumMap<>(HouseItem.Group.class);
        boolean nexusUnseen = false;
        for (HouseItem item : HouseItem.all()) {
            Capability capability = item.getCapability();
            HouseSighting sighting = CapabilitySources.houseSighting(capability, house);
            boolean built = sighting == HouseSighting.BUILT;
            boolean outOfReach = !built && CapabilitySources.isHouseItemOutOfReach(capability, state);
            int level = outOfReach ? CapabilitySources.houseItemLevelShort(capability, state) : 0;
            boolean locked = outOfReach || sighting == HouseSighting.ABSENT;
            if (item.getGroup() == HouseItem.Group.NEXUS && sighting == HouseSighting.UNSEEN) {
                nexusUnseen = true;
            }
            rows.computeIfAbsent(item.getGroup(), g -> new ArrayList<>())
                    .add(new FarmingSettingChoice(item.getKey(), item.getLabel(), 0, null, level,
                            built || prefs.declares(item), false, locked, 0, null, sighting != HouseSighting.UNSEEN, null));
        }
        List<FarmingSettingGroup> groups = new ArrayList<>(rows.size());
        rows.forEach((group, items) -> groups.add(new FarmingSettingGroup(group.getLabel(), List.copyOf(items))));
        // A scan by a lower scanner asks for a visit too: it never looked for every feature.
        FarmingHouse.Sight sight = house == null || house.getScanner() < HouseFeature.SCANNER ? FarmingHouse.Sight.NOT_SEEN
                : nexusUnseen ? FarmingHouse.Sight.NEXUS_NOT_SEEN : FarmingHouse.Sight.SEEN;
        return new FarmingHouse(sight, List.copyOf(groups));
    }
}
