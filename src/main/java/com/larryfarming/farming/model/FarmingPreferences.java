package com.larryfarming.farming.model;

import com.google.common.primitives.Ints;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.engine.farming.PatchType;
import com.larryfarming.farming.catalogue.CropData;
import java.util.*;
import java.util.stream.Collectors;
import lombok.*;
import lombok.experimental.Accessors;

/**
 * What the player is willing to plant, and what they would rather leave alone.
 *
 * <p>Every crop the player has a say in carries one tick. Herbs and the three tree families
 * are ticked crop by crop: a patch takes the best ticked crop the player has the seed for,
 * and a family with nothing ticked is switched off. Every other crop the catalogue grows
 * takes the same tick as a plain on/off switch.
 *
 * <p>The defaults are {@link Preset#DEFAULT}'s, so an untouched install plants what the
 * runs are written for.
 *
 * <p>Ticks are hard: an unticked crop is never suggested, even when that leaves a patch
 * empty and a run unproposed. The Farming Guild herb patch is the exception: a contract's
 * crop and a {@linkplain #preplantsGuildHerb pre-planted herb} go in unticked.
 *
 * <p>Some settings plant nothing themselves but change how the planner ranks and paces:
 * the favourite herb, where the best herb seeds go, which run goes first, and whether a
 * run waits for every patch.
 */
@EqualsAndHashCode
@Getter
@AllArgsConstructor(access = AccessLevel.PRIVATE)
@Builder(toBuilder = true, builderMethodName = "", buildMethodName = "unsettled")
@Accessors(fluent = true)
public final class FarmingPreferences {

    /**
     * Every herb the player ticks, best first by the preset's ranking.
     *
     * <p>The herb ranking is by experience and disagrees with level order at three places,
     * so the order here is not the Farming level's.
     *
     * <p>Torstol is here though the preset leaves it unticked, kept for hard contracts.
     */
    public static final List<Crop> HERB_CHOICES = Preset.DEFAULT.getHerbRanking();

    /**
     * The tree families ticked crop by crop. Each one's choices are every crop its patch takes,
     * best first, which for trees is level order, so no tree is missing a tick.
     */
    private static final Set<PatchType> TREE_FAMILIES = EnumSet.of(PatchType.TREE, PatchType.FRUIT_TREE, PatchType.HARDWOOD_TREE);

    private final Set<Crop> enabled;

    /**
     * Whether a fruit tree is worth stopping at purely to pick it. Off by default: a living
     * fruit tree keeps its fruit until the next visit, and the fruit alone does not repay
     * the trip. Replanting is offered regardless of this setting.
     */
    private final boolean picksFruitInPassing;

    /**
     * The travel methods the player has switched off. Each refusal is hard and covers every
     * use: a stop that only a refused method reaches loses that rung. See
     * {@link TravelMethod}.
     */
    private final Set<TravelMethod> travelOff;

    /**
     * The sites the player has dropped from their runs, by {@link FarmingKeys#SITES} key. A
     * dropped site is silenced as a switched-off crop is: gone from the walkthrough, the runs
     * list and the timers.
     */
    private final Set<String> sitesOff;

    /**
     * The sites this account is seen unable to reach yet, by key: a fact about the account,
     * not a setting, so it is never saved. Only {@link #dropsEverySiteOf} reads it, so a run
     * whose every reachable site is dropped switches off; a shut site still keeps its stop.
     * Empty until the engine reads the account.
     */
    private final Set<String> sitesShut;

    /**
     * What the player says their house holds, as the {@link HouseItem} capabilities. A
     * declaration counts only until the item has been seen; what was seen wins, and the
     * declaration stays saved.
     */
    private final Set<Capability> houseDeclared;

    /**
     * The herb the rotation ranks above every other, or null for the preset's ranking.
     * Always a ticked herb: a favourite the player cannot plant would rank nothing.
     */
    private final Crop favouriteHerb;

    /** Whether every herb patch takes the best seeds, not only the yield-bonus ones. */
    private final boolean plantsBestSeedsEverywhere;

    /** Whether the herb run goes first among runs due together. */
    private final boolean herbRunFirst;

    /** Whether a run waits until every patch on it needs a visit before it is due. */
    private final boolean waitsForEveryPatch;

    /** Whether the fruit tree run waits until the player owns a sapling for every patch. */
    private final boolean fruitTreesWaitForSaplings;

    /** Whether a grown fruit tree is felled for a sapling no worse than itself. */
    private final boolean replantsGrownTrees;

    /** Whether a grown bush or cactus is dug up for a fresh one. Off, it is picked and kept. */
    private final boolean replantsBushes;

    /**
     * Whether a herb sack that is not silklined is packed, and one is a goal for a player with
     * no sack. It holds 30 of each grimy herb, fewer than a run can pick; a silklined sack
     * holds 100 and is packed either way.
     */
    private final boolean packsPlainHerbSack;

    /** Whether a tree that would make way for its own kind makes way for a worse sapling too. */
    private final boolean plantsLowerTrees;

    /** Whether the gardener clears every grown tree for a fee, so no trip packs an axe. */
    private final boolean paysToClearTrees;

    /**
     * Whether the Farming Guild herb patch is pre-planted for contracts: a herb a contract
     * could ask for goes in ahead and is left ripe. Off, the patch is picked and replanted
     * every visit.
     */
    private final boolean preplantsGuildHerb;

    /**
     * The herb pre-planted in the guild patch, or null for whichever of
     * {@link Preset#getPreplantHerbs} the player holds more seeds of. Always one of those.
     */
    private final Crop preplantHerb;

    /**
     * Whether a contract takes its Farming Guild patch from another crop still alive in it.
     * Off, the contract waits for that crop to finish.
     */
    private final boolean clearsForContracts;

    /** Whether crops up to a garden pie's boost above the player's Farming level are planted. */
    private final boolean boostsWithGardenPie;

    /**
     * The levels a garden pie adds to what this account can plant: zero with
     * {@link #boostsWithGardenPie} off, or with no pie owned or packed this trip. A fact
     * about the account, not a setting, so it is never saved. Zero until the engine reads the account.
     */
    @With
    private final int plantingBoost;

    /** The runs that wait for their {@link Preset#WAIT_LEVELS} Farming level. */
    private final Set<RunId> levelWaits;

    /** The runs whose farmers are paid to protect what goes in; see {@link FarmingKeys#PAYS}. */
    private final Set<RunId> paysFarmers;

    /**
     * Whether patches are treated with Fertile Soil cast with volcanic ash, which needs the
     * Ash covered tome read, instead of carried ultracompost.
     */
    private final boolean compostsWithFertileSoil;

    /**
     * The compost stock, in patches it can treat, below which the bins are worked again.
     * Always a whole step, from {@link #COMPOST_STEP} up to one step below {@link #COMPOST_MOST}.
     */
    private final int makeCompostBelow;

    /**
     * The compost stock at which the bins are left alone. Always a step above
     * {@link #makeCompostBelow}, and at most {@link #COMPOST_MOST}.
     */
    private final int stopCompostAt;

    /** The compost thresholds move in steps of this many patches, starting at one step. */
    public static final int COMPOST_STEP = 100;

    /**
     * The longest run after a teleport a route may ask for on every run but those that grow
     * slowly, in whole seconds, from {@link #RUN_LEAST_SECONDS} up to {@link #RUN_MOST_SECONDS}.
     */
    private final int longestRunSeconds;

    /**
     * {@link #longestRunSeconds} for the runs that grow slowly ({@link PatchType#growsSlowly}):
     * trees, Hespori and anima come round once in hours or days, so a longer walk to one costs
     * the player less.
     */
    private final int longestTreeRunSeconds;

    /**
     * How much quicker a route that spends a consumable (runes, a tablet, a scroll) must be
     * than one that spends none before it is taken, in whole seconds up to
     * {@link #SAVES_MOST_SECONDS}. At 0 only a tie goes to the route that spends less.
     */
    private final int teleportSavesSeconds;

    /** The most a spent teleport can be asked to save: 100 tiles. */
    public static final int SAVES_MOST_SECONDS = 30;

    /** The shortest limit offered: 33 tiles, a short run from the landing. */
    public static final int RUN_LEAST_SECONDS = 10;
    /** The longest limit offered: 200 tiles, a minute's run. */
    public static final int RUN_MOST_SECONDS = 60;

    /** The highest compost threshold: the tool leprechaun holds 1,000 of each compost. */
    public static final int COMPOST_MOST = 1000;

    /** Each picked patch's crop, by site ({@link FarmingKeys#PICKS}); a patch missing plants nothing. */
    private final Map<String, Crop> picks;

    /** The picked allotments that plant for compost, by site. */
    private final Set<String> forCompost;

    /**
     * The picked patches whose crop the player chose, by site, as against the preset's. A
     * crop the player chose says why it isn't planting; the preset's stays quiet.
     */
    private final Set<String> picksChosen;

    /**
     * The picked patches that plant nothing and say nothing for now, by site, and the
     * settings still show their pick. A pick is quiet while the account can't plant its
     * preset crop yet. It is also quiet while its farm's compost thermostat holds it: the
     * thermostat is off, the bank is unseen, or Larry leaves the bin beside it this run with
     * a crop standing in the patch (the bin rotting, full, short of potion, ash or buckets,
     * or at Ortus Farm with no bottomless bucket).
     */
    private final Set<String> picksQuiet;

    /**
     * Collects the choices and settles them into a set that holds together.
     *
     * <p>There is no public builder(): a fresh one would switch everything off.
     * defaults().toBuilder() starts from the default route.
     */
    public static class FarmingPreferencesBuilder {

        /**
         * The preferences as given, with what cannot stand put right: a key or crop the settings
         * don't know is dropped, a favourite that is no ticked herb reads as none, and every
         * figure is held in its range. Settling twice changes nothing, so a builder can be
         * built from again.
         */
        public FarmingPreferences build() {
            longestRunSeconds = Ints.constrainToRange(longestRunSeconds, RUN_LEAST_SECONDS, RUN_MOST_SECONDS);
            longestTreeRunSeconds = Ints.constrainToRange(longestTreeRunSeconds, RUN_LEAST_SECONDS, RUN_MOST_SECONDS);
            teleportSavesSeconds = Ints.constrainToRange(teleportSavesSeconds, 0, SAVES_MOST_SECONDS);
            enabled = copy(Crop.class, enabled);
            travelOff = copy(TravelMethod.class, travelOff);
            // Sorted, so equal preferences print alike; filtered, so a stray key cannot make two
            // identical sets of choices unequal.
            sitesOff = known(sitesOff, FarmingKeys.SITES);
            sitesShut = known(sitesShut, FarmingKeys.SITES);
            houseDeclared = HouseItem.all().stream().map(HouseItem::getCapability).filter(houseDeclared::contains)
                    .collect(Collectors.toUnmodifiableSet());
            // An immutable list throws on a null lookup.
            if (favouriteHerb != null && !(HERB_CHOICES.contains(favouriteHerb) && enabled.contains(favouriteHerb))) {
                favouriteHerb = null;
            }
            if (preplantHerb != null && !Preset.DEFAULT.getPreplantHerbs().contains(preplantHerb)) {
                preplantHerb = null;
            }
            levelWaits = copy(RunId.class, levelWaits);
            paysFarmers = copy(RunId.class, paysFarmers);
            // The pair stays valid whatever was saved: the low threshold leaves room for one
            // step above it, and the high one is always above the low one.
            makeCompostBelow = toStep(makeCompostBelow, COMPOST_STEP, COMPOST_MOST - COMPOST_STEP);
            stopCompostAt = toStep(stopCompostAt, makeCompostBelow + COMPOST_STEP, COMPOST_MOST);
            // Sorted, less any site the settings don't know, any patch picked for nothing and any
            // crop its patch can't grow.
            Map<String, Crop> picked = new TreeMap<>(picks);
            picked.keySet().retainAll(FarmingKeys.PICKS.keySet());
            picked.entrySet().removeIf(pick -> pick.getValue() == null
                    || !CropData.plantableIn(FarmingKeys.PICKS.get(pick.getKey()).getPatchType()).contains(pick.getValue()));
            picks = Collections.unmodifiableMap(picked);
            forCompost = knownPicks(forCompost);
            picksChosen = knownPicks(picksChosen);
            picksQuiet = knownPicks(picksQuiet);
            return unsettled();
        }
    }

    /** A threshold rounded down to a whole step and held between the two bounds. */
    private static int toStep(int value, int least, int most) {
        return Ints.constrainToRange(value / COMPOST_STEP * COMPOST_STEP, least, most);
    }

    private static Set<String> knownPicks(Set<String> sites) {
        return known(sites, FarmingKeys.PICKS.keySet());
    }

    private static <E extends Enum<E>> Set<E> copy(Class<E> type, Set<E> from) {
        EnumSet<E> copy = EnumSet.noneOf(type);
        copy.addAll(from);
        return Collections.unmodifiableSet(copy);
    }

    /** These keys less any the settings don't know, sorted. */
    private static Set<String> known(Set<String> keys, Collection<String> known) {
        Set<String> copy = new TreeSet<>(keys != null ? keys : Set.of());
        copy.retainAll(known);
        return Collections.unmodifiableSet(copy);
    }

    /** The default route's settings, which an untouched install runs on. */
    public static FarmingPreferences defaults() {
        return Preset.DEFAULT.preferences();
    }

    /** Seconds of running as walked tiles, at a run's two tiles a 0.6-second tick. */
    public static int tiles(int seconds) {
        return seconds * 10 / 3;
    }

    /** Whether this travel method may be used. Every one but the combination runes is on by default. */
    public boolean uses(TravelMethod method) {
        return !travelOff.contains(method);
    }

    /** Whether the runs visit the site with this key. Every site is visited by default. */
    public boolean visits(String siteKey) {
        return !sitesOff.contains(siteKey);
    }

    /**
     * Whether the player has dropped every one of these sites they can reach, and at least
     * one: a site the account is seen unable to reach counts as dropped, so it cannot hold a
     * run open on its own. False for no sites, and while none is dropped.
     */
    public boolean dropsEverySiteOf(List<String> sites) {
        boolean anyDropped = false;
        for (String site : sites) {
            if (sitesOff.contains(site)) {
                anyDropped = true;
            } else if (!sitesShut.contains(site)) {
                return false;
            }
        }
        return anyDropped;
    }

    /**
     * The same preferences, with these sites known to be out of the account's reach. See
     * {@link #sitesShut}.
     */
    public FarmingPreferences withSitesShut(Set<String> shut) {
        return known(shut, FarmingKeys.SITES).equals(sitesShut) ? this : toBuilder().sitesShut(shut).build();
    }

    /** The same preferences with these picked patches quiet. See {@link #picksQuiet}. */
    public FarmingPreferences withPicksQuiet(Set<String> quiet) {
        return knownPicks(quiet).equals(picksQuiet) ? this : toBuilder().picksQuiet(quiet).build();
    }

    /** The crop this picked patch plants, or null for none or for a quiet preset crop. */
    public Crop pickAt(String site) {
        return picksQuiet.contains(site) ? null : picks.get(site);
    }

    /** Whether this picked allotment plants for compost. */
    public boolean plantsForCompost(String site) {
        return forCompost.contains(site);
    }

    /** Whether the player says their house holds this. Nothing is declared by default. */
    public boolean declares(HouseItem item) {
        return houseDeclared.contains(item.getCapability());
    }

    /**
     * A herb ranking with the favourite moved to the top and the rest left in order. The
     * ranking itself when there is no favourite.
     */
    public List<Crop> favouriteFirst(List<Crop> ranking) {
        if (favouriteHerb == null || !ranking.contains(favouriteHerb)) {
            return ranking;
        }
        List<Crop> ranked = new ArrayList<>(ranking);
        ranked.removeIf(herb -> herb == favouriteHerb);
        ranked.add(0, favouriteHerb);
        return List.copyOf(ranked);
    }

    /** Where this run sorts among runs due together; lower goes first, starting at 1. */
    public int priorityOf(RunId run) {
        return Preset.DEFAULT.priorityOf(run, herbRunFirst);
    }

    /**
     * The crops ticked one by one for this family, best first: the herbs, or a tree
     * family's crops. Empty for a family whose crops are plain switches or have no tick.
     */
    public static List<Crop> familyChoices(PatchType type) {
        if (type == PatchType.HERB) {
            return HERB_CHOICES;
        }
        return TREE_FAMILIES.contains(type) ? CropData.plantableIn(type) : List.of();
    }

    /**
     * Whether this family is one the player has switched off entirely: a family ticked crop
     * by crop with nothing ticked. Other patch types (bushes, flowers) answer
     * false: {@link #allows} covers them.
     */
    public boolean isFamilyOff(PatchType type) {
        List<Crop> choices = familyChoices(type);
        return !choices.isEmpty() && Collections.disjoint(enabled, choices);
    }

    /**
     * Whether this crop is one the player still wants planted. A crop with no tick answers
     * true: the player has no say in it.
     */
    public boolean allows(Crop crop) {
        return !hasAswitch(crop) || enabled.contains(crop);
    }

    /** Whether the player is offered a say in this crop at all. */
    public static boolean hasAswitch(Crop crop) {
        return FarmingKeys.CROPS.containsKey(crop);
    }

    /**
     * The ticked crops of a ranking, in the ranking's order. A crop with no tick is never in
     * the answer, so a ranking that names one cannot plant it.
     *
     * @param ranking every crop a patch could take, best first
     */
    public List<Crop> ticked(List<Crop> ranking) {
        List<Crop> wanted = new ArrayList<>(ranking);
        wanted.retainAll(enabled);
        return List.copyOf(wanted);
    }
}
