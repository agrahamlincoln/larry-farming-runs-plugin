package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.catalogue.*;
import com.larryfarming.farming.detection.*;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import com.larryfarming.model.Skill;
import com.larryfarming.snapshot.*;
import java.util.*;
import lombok.extern.slf4j.Slf4j;

/**
 * Which farming runs are worth doing, and in what order.
 *
 * <p>Ordered by the value of each run rather than by whichever timer
 * expired first: an idle hardwood patch costs more than an idle herb patch, because it is
 * the best farming experience in the game on the longest cadence.
 * {@link FarmingPreferences#priorityOf} holds that ranking, which the player can lead with
 * the herb run.
 *
 * <p>A run is due when any one of its patches needs a visit, or, for a player who waits
 * for every patch, once none is still growing or any is diseased or dead.
 *
 * <p>Pure: everything it needs arrives as arguments, including the current second.
 */
@Slf4j
public final class RunScheduler {

    private RunScheduler() {
    }

    // Whether checking the patch's health completes a contract for it, rather than picking
    // the produce: PatchType.isHealthCheckRequired. A contract for a crop with a health
    // check completes on the check, so a jangerberry bush finishes its contract before its
    // berries are picked. A crop without one completes once the patch is fully harvested. A
    // crop whose health is already checked cannot satisfy a contract handed out afterwards;
    // that contract needs one grown from seed.

    /**
     * How a contract waiting on a crop elsewhere begins its detail when its reserved herb patch
     * has work. The guild row's own work line already names that work, so the row never
     * borrows a detail that starts with this.
     */
    static final String HERB_PATCH_WORK = "guild herb patch: ";

    static final String HAND_IN = "hand the contract to Guildmaster Jane";

    /** How a contract verdict that puts the contract's seed in its patch opens, or ends. */
    private static final String PLANT = "plant ";
    private static final String AND_REPLANT = " and replant";
    /** How the detail begins when the contract's crop is ready: the act that finishes it. */
    private static final String HARVEST_YOUR = "harvest your ";
    private static final String CHECK_YOUR = "check the health of your ";

    /** Everywhere a contracted crop could be growing. */
    private static final List<PatchRef> CONTRACT_PATCHES = FarmingCatalogue.contractPatches();

    /**
     * Every run, best first.
     *
     * @param openBook which spellbook the player is on, deciding which variant of a run
     *                 that has two gets scheduled. Null follows neither.
     * @param inputs carrying the current second, and already {@link FarmingInputs#seeing} the
     *               state
     * @param reached filled with the labels of the patches each run's plan visits, and of those
     *                at sites the player switched off, so no goal offers to open a patch the
     *                runs already reach or the player does not want
     */
    static List<FarmingRunStatus> schedule(PlayerState state, FarmingInputs inputs, Spellbook openBook, Map<RunId, Set<String>> reached) {
        FarmingPreferences prefs = inputs.getPreferences();
        // One resolver per book, cached across the schedule: a run written for another book
        // is measured on both, and building a resolver is the expensive half.
        Map<Spellbook, CapabilityResolver> resolvers = RunVariants.newResolverCache();
        List<FarmingRunStatus> statuses = new ArrayList<>();
        // One variant of each run. The herb run is in the catalogue once per spellbook, and
        // RunVariants picks between them on reachable patches.
        for (List<FarmingRun> variants : FarmingCatalogue.runsById().values()) {
            RunVariants.Choice choice = RunVariants.best(variants, state, openBook, null, inputs, resolvers);
            // A run with every crop switched off is one the player has said they do not do,
            // so it leaves the list.
            if (PlantingGate.silencesWholeRun(choice.getRun(), prefs)) {
                continue;
            }
            // Scoring the variant already planned it, so reuse those plans, and the resolver
            // they were planned with.
            CapabilityResolver resolver = resolvers.computeIfAbsent(choice.getPlanFor(), inputs::resolverOn);
            Set<String> visited = new HashSet<>();
            choice.getPlans().stream().filter(StopPlan::isVisit).forEach(plan -> plan.getStop().getPatches()
                    .forEach(patch -> visited.add(patch.getLabel())));
            for (RunStop stop : choice.getRun().getStops()) {
                String site = FarmingCatalogue.siteKey(stop.primaryPatch());
                if (site != null && !prefs.visits(site)) {
                    stop.getPatches().forEach(patch -> visited.add(patch.getLabel()));
                }
            }
            reached.put(choice.getRun().getId(), visited);
            statuses.add(statusOf(choice.getRun(), state, inputs, choice.getPlans(), resolver));
        }
        // Due runs first, then everything waiting, then the unseen, then the locked, last
        // because the player can do nothing about them on the run today. RunStatus declares its
        // verdicts in that order. Within a group, the player's run priority decides.
        statuses.sort(Comparator.comparing((FarmingRunStatus status) -> RunStatus.valueOf(status.getStatus()))
                .thenComparingInt(status -> prefs.priorityOf(RunId.valueOf(status.getRunId()))));
        return statuses;
    }

    private static FarmingRunStatus statusOf(FarmingRun run, PlayerState state,
            FarmingInputs inputs, List<StopPlan> plans, CapabilityResolver resolver) {
        FarmingPreferences prefs = inputs.getPreferences();
        long nowEpochSec = inputs.getNowEpochSec();
        UnlockGate gate = RunAvailability.gateOf(run, prefs, state);
        if (RunAvailability.of(gate, state) == CapabilityState.LACK) {
            return build(run, RunStatus.LOCKED, RunAvailability.shortfall(gate, state));
        }
        if (waitsForTheLevel(run.getId(), prefs, state)) {
            return build(run, RunStatus.PENDING, "from " + Preset.WAIT_LEVELS.get(run.getId()) + " Farming");
        }
        if (run.getId() == RunId.CONTRACT) {
            // The contract answers from the guild's varbits, and walks its stop only for the
            // herb patch a contract waiting elsewhere leaves owed a herb of its own. It needs no
            // reachability guard: the guild chain ends in a minecart rung open to everyone.
            FarmingRunStatus contract = contractStatus(run, state, inputs);
            CropData wanted = CropData.forCrop(inputs.getContractCrop());
            if (!RunStatus.PENDING.name().equals(contract.getStatus()) || wanted == null || wanted.getPatchType() == PatchType.HERB) {
                return contract;
            }
            // A contract waiting on a crop outside the herb patch leaves that patch owed a
            // pre-plant or a filler herb, and the contract's stop is the only one that visits
            // it. A herb left ripe there for a contract is no work.
            Tally tally = walkPatches(run, plans, inputs, state, false);
            return tally.actionable == 0 ? contract : build(run, RunStatus.DUE,
                    HERB_PATCH_WORK + dueDetail(tally));
        }

        String noRoute = noRouteDetail(run, plans, prefs, state, resolver);
        if (noRoute != null) {
            return build(run, RunStatus.LOCKED, noRoute);
        }

        Tally tally = walkPatches(run, plans, inputs, state, false);

        if (tally.seen == 0 && tally.unseen == 0) {
            // Nothing observed, and no unseen patch the player could plant. Nothing seen
            // is also nothing to be halfway round, so the trip is never unfinished, whatever
            // the extras say.
            return build(run, RunStatus.UNSEEN, UNSEEN_DETAIL);
        }

        // Whether the player is out on this run right now with something still to do at it.
        // Both halves are needed. "Something left" reads the woven-in extras, which stay out
        // of the due verdict but separate a finished trip from an abandoned one. "Out there"
        // needs recency, because a run can have an extra left undone for days (limpwurt seeds
        // never planted). Patches only report while the player stands beside them, so the last
        // observation records where they have actually been. A route proper never seen is
        // nothing to be halfway round, however fresh an extra.
        Tally extras = walkPatches(run, plans, inputs, state, true);
        // A planting still owed a fee counts on its own: the run's last planting takes it out
        // of DUE before the gardener is paid. It needs no recency of its own. A fee is owed
        // only for a crop seen going in this session, and only while the player stands at
        // its farm with the fee in the bag, which is when the stop's row is kept too.
        boolean unfinished = tally.seen > 0 && extras.actionable > 0
                && seenThisTrip(Math.max(tally.lastSeen, extras.lastSeen), nowEpochSec)
                || run.getStops().stream().anyMatch(stop -> Protection.owesAt(stop, inputs, state));

        // Waiting for every patch, one still growing holds the run back. Only a growing
        // crop can: an unseen patch and a seedless empty one have nothing to wait for, so
        // each is left out here as it is from the verdict below. A diseased or dead patch
        // never waits: a diseased crop dies on its next growth tick, and a dead one is a
        // patch growing nothing until it is cleared. The wait decides when a run starts, so
        // once any patch of it went in on this trip nothing holds it back: the player is out
        // on it. The rule asks this of the run, not of each crop, because a planting worked
        // back from its finish estimate can read as older than the trip, and one such crop
        // would end the run with patches still due. Stock packed for the run counts the same.
        boolean waits = prefs.waitsForEveryPatch();
        boolean urgent = tally.needsHelp + tally.needsClearing > 0;
        // Packed means this trip packed any form of a seed or sapling the run's patches take.
        // The player set off for the run, so a patch found growing on the way, planted where
        // Larry never saw it, drops only itself and not the rest of the run. Only the tree
        // runs name their own seed list, so every other run answers no. The herb run can't
        // tell its seeds from the guild patch's herb.
        boolean holding = tally.growing > 0 && tally.plantedThisTrip == 0
                && !(run.getSeedPatchType() != null && CropData.plantableIn(run.getSeedPatchType()).stream()
                        .anyMatch(crop -> !Collections.disjoint(inputs.getPackedThisTrip(), CropData.forCrop(crop).getPlantingForms())));
        // Short of a sapling for every patch, the fruit trees wait for more, unless a tree
        // is diseased or dead.
        String saplings = saplingsShort(run, tally, prefs, state);
        if (saplings != null && !urgent) {
            return build(run, RunStatus.PENDING, saplings, 0L, unfinished, false);
        }
        if (tally.actionable > 0 && (!waits || !holding || urgent)) {
            return build(run, RunStatus.DUE, dueDetail(tally), 0L, unfinished, false);
        }
        // The run comes due when its last patch does. A crop with no estimate leaves that
        // undated, rather than naming a time the run would still be waiting at.
        long readyAt = !waits ? tally.earliestReady : tally.undated > 0 ? 0L : tally.latestReady;
        // A crop growing with no estimate holds a waiting run back without a date. With
        // nothing growing there is no date either: with seedless patches the player needs
        // seeds, and "nothing waiting" would mislead.
        String detail = readyAt > 0 ? "ready in " + FarmingDurations.describe(readyAt - nowEpochSec)
                : waits && tally.growing > 0 ? "growing" : tally.seedless > 0 ? NOTHING_TO_PLANT : "nothing waiting";
        return build(run, RunStatus.PENDING, detail, readyAt, unfinished, false);
    }

    /** Whether this run waits for its {@link Preset#WAIT_LEVELS} Farming level, which the player is below. */
    static boolean waitsForTheLevel(RunId id, FarmingPreferences prefs, PlayerState state) {
        return prefs.levelWaits().contains(id) && state != null && state.getSkillLevel(Skill.FARMING) < Preset.WAIT_LEVELS.get(id);
    }

    /**
     * The fruit tree run's line while the player owns too few saplings for every patch due
     * one on this visit, such as "2 of 5 saplings", or null when they have enough, the
     * switch is off, or nothing proves the count.
     *
     * <p>A patch is due a sapling when it stands bare, holds a dead tree, which is cleared and
     * replanted, or holds a checked tree a sapling may replace, when grown trees are replanted. A tree kept for its
     * fruit is checked and picked, and felled only for a better one, so it needs none. Nor
     * does a diseased tree, which is cured, or a growing one. A run with a tree planted on
     * this trip is under way and never held, or planting the first sapling would end the
     * walkthrough.
     *
     * <p>A seed counts, since the player can grow a sapling from it before setting off. So
     * does any ticked sapling, though a standing tree takes only one as good as itself: five
     * checked dragonfruit trees and five saplings, one of them a palm, release the run, which
     * then plants four.
     */
    private static String saplingsShort(FarmingRun run, Tally tally, FarmingPreferences prefs, PlayerState state) {
        if (run.getSeedPatchType() != PatchType.FRUIT_TREE || !prefs.fruitTreesWaitForSaplings() || tally.plantedThisTrip > 0) {
            return null;
        }
        int patches = tally.bare + tally.needsClearing + tally.grownTrees;
        if (patches == 0) {
            return null;
        }
        int owned = SeedSelector.plantableAcross(prefs, PatchType.FRUIT_TREE, state);
        if (owned < 0 || owned >= patches) {
            return null;
        }
        return owned + " of " + patches + (patches == 1 ? " sapling" : " saplings");
    }

    /**
     * Why no stop on the run proper can be reached, or null when one can or might.
     *
     * <p>Reads the plans the variant was scored on, so it costs no second planning pass.
     * Only the route proper counts, as in {@link #walkPatches}: an extra is no reason to
     * go, so reaching one does not make the run possible. A stop the player switched off
     * is left out too, or a run would read as having no route because of the one stop the
     * player chose not to plant.
     *
     * <p>Every counted stop must be a definite refusal. A stop waiting on an unread fact
     * carries {@code UNKNOWN} confidence (see {@link RunPlanner#planStop}), and a guessed
     * route is a visit, so unread state never greys a run.
     *
     * <p>Names the fairy ring when a way to a ring is the one thing a route could fix: at
     * least one stop wants only that, and every other stop is shut by its access gate
     * (Fossil Island before Bone Voyage). Hardwood shows why: the Locus Oasis is reached
     * only by a fairy ring, and Fossil Island is shut to anyone without the barge.
     *
     * <p>Only when the ring rung certainly holds once a way to a ring is granted. Where the
     * network itself is unread (no staff seen, a quest not yet reported), switching an
     * approach on might still not open the run, so the detail says only "no route".
     *
     * @param resolver the one the plans were made with, to tell a stop shut by its access
     *     gate from one refused for want of a route, as {@link RunPlanner} does
     * @return {@link FarmingSkipReason#NO_FAIRY_RING_ROUTE}'s label when the fairy ring is
     *     the shared blocker; otherwise {@link #NO_ROUTE_DETAIL}
     */
    static String noRouteDetail(FarmingRun run, List<StopPlan> plans,
            FarmingPreferences prefs, PlayerState state, CapabilityResolver resolver) {
        boolean anyStop = false;
        boolean anyForWantOfAring = false;
        boolean onlyTheRing = true;
        for (StopPlan plan : plans) {
            RunStop stop = plan.getStop();
            if (stop.isOptional() || PlantingGate.silences(run, stop, prefs)) {
                continue;
            }
            // Whether the planner refused this stop for want of a route, with every rung a
            // definite no. "Not worth the trip" counts: the planner reaches it only when every
            // listed route has failed, so the walkthrough never sends the player there either.
            FarmingSkipReason reason = plan.getSkipReason();
            if (plan.isVisit() || plan.getConfidence() != CapabilityState.LACK || reason != FarmingSkipReason.NO_ROUTE
                    && reason != FarmingSkipReason.NO_ROUTE_LISTED && reason != FarmingSkipReason.NO_FAIRY_RING_ROUTE
                    && reason != FarmingSkipReason.NOT_WORTH_TRIP) {
                return null;
            }
            anyStop = true;
            // HAVE only: a ring rung that would certainly reach the stop if the player had a
            // way to stand at a ring. Stricter than the planner's own test, which also
            // accepts a network it cannot read yet.
            if (reason == FarmingSkipReason.NO_FAIRY_RING_ROUTE
                    && RunPlanner.withAwayToAring(stop, state, resolver) == CapabilityState.HAVE) {
                anyForWantOfAring = true;
            } else if (stop.getAccessGate() == null || resolver.resolve(stop.getAccessGate(), state).getState() != CapabilityState.LACK) {
                // Its access gate does not definitely keep the player out, whatever the route.
                onlyTheRing = false;
            }
        }
        if (!anyStop) {
            return null;
        }
        return anyForWantOfAring && onlyTheRing ? FarmingSkipReason.NO_FAIRY_RING_ROUTE.getLabel() : NO_ROUTE_DETAIL;
    }

    /**
     * Whether a patch last seen at {@code observedAtEpochSec} was seen within one trip's gap
     * of now. Zero means never seen.
     *
     * <p>This asks whether the player is out on a trip at all, and is shared with the
     * walkthrough, which reads a fresh sighting of a growing patch as the player being partway
     * round, so the runs list and the walkthrough agree on when a trip ends. Whether a crop
     * went in on this trip is a different question, answered from the whole trip's span by
     * {@code FarmingTracker.tripStartedAt}.
     */
    static boolean seenThisTrip(long observedAtEpochSec, long nowEpochSec) {
        return observedAtEpochSec > 0 && nowEpochSec - observedAtEpochSec <= FarmingTracker.ONE_TRIP_SECONDS;
    }

    /**
     * Whether nobody can yet say what the next contract will ask for.
     *
     * <p>True in the two windows where Jane has not named a crop: no contract taken
     * ({@link CapabilitySources#CONTRACT_PRODUCE_VARBIT} zero), and one finished but not
     * handed in ({@link CapabilitySources#CONTRACT_COMPLETE_VARBIT} set), after which the
     * next contract is a fresh roll.
     *
     * <p><b>False when the varbits have not arrived.</b> Reading silence as "no contract"
     * would hang the reserved patch's seed on a contract that may not exist.
     *
     * <p>Kept beside {@link #contractStatus}, which reads the same two varbits. Both read
     * them by the detection tables' ids, so they and the login scan cannot drift apart.
     */
    public static boolean nextContractCropUnknown(PlayerState state) {
        if (state == null) {
            return false;
        }
        Integer produce = state.getVarbits().get(CapabilitySources.CONTRACT_PRODUCE_VARBIT);
        if (produce == null) {
            return false;
        }
        if (produce == 0) {
            return true;
        }
        Integer complete = state.getVarbits().get(CapabilitySources.CONTRACT_COMPLETE_VARBIT);
        return complete != null && complete != 0;
    }

    /**
     * Whether working the contract's ripe crop finishes the contract on this visit, so Jane
     * names the next one before the player leaves. Read off the contract's own verdict.
     */
    static boolean finishesTheContract(FarmingInputs inputs) {
        return inputs.contractDetail().startsWith(HARVEST_YOUR) || inputs.contractDetail().startsWith(CHECK_YOUR);
    }

    /**
     * Whether the contract's verdict has the player plant its crop at the guild: into a patch
     * that is empty or holds another crop, finished or to be cleared, or after digging up a
     * dead one. It says so unless the player is known to be out of the seed.
     */
    static boolean plantsTheContract(FarmingInputs inputs) {
        return inputs.contractIsAboutThePatch() && (inputs.contractDetail().startsWith(PLANT) || inputs.contractDetail().endsWith(AND_REPLANT));
    }

    /**
     * The contract, answered from three sources because no one of them is enough: the
     * varbits say whether a contract exists and whether it is finished, and the plugin
     * decodes which crop it wants. Without the crop, reading the whole guild
     * would report a contract ready whenever any guild crop is.
     */
    private static FarmingRunStatus contractStatus(FarmingRun run, PlayerState state, FarmingInputs inputs) {
        long nowEpochSec = inputs.getNowEpochSec();
        Integer produce = state == null ? null : state.getVarbits().get(CapabilitySources.CONTRACT_PRODUCE_VARBIT);
        if (produce == null) {
            return build(run, RunStatus.UNSEEN, "contract not checked yet");
        }
        // The complete flag is set when the contract's finishing act is done, not when the
        // crop matures: it goes 0 to 1 as the last snape grass leaves the ground. Only the
        // walk to Jane is left. The act depends on the crop: see completedByCheck.
        if (nextContractCropUnknown(state)) {
            return build(run, RunStatus.DUE, produce == 0 ? "get a contract from Guildmaster Jane"
                    : HAND_IN);
        }

        Crop crop = inputs.getContractCrop();
        if (crop == null) {
            // A contract value the decoding table does not know, so the contract's patch is
            // unknown and nothing the player does here changes that.
            return build(run, RunStatus.UNSEEN, "contract crop not recognised");
        }

        CropData data = CropData.forCrop(crop);
        if (data == null) {
            // A crop CropData does not carry (easy-tier produce no run plants).
            // Nothing here can find its patch, so say only what is certain.
            log.debug("No crop data for farming contract produce {}", crop);
            return build(run, RunStatus.PENDING, CropNames.inSentence(crop) + " growing");
        }
        // From here the contract is read off the patch its crop actually goes in.
        //
        // A crop with a health check completes the contract on the check, which is the
        // GROWING state at the final stage (the "Check-health" reading). Once checked, the
        // patch turns HARVESTABLE and its crop can no longer satisfy a contract, so it falls
        // through to "plant one" even though the patch is not empty. For a crop without a
        // health check, HARVESTABLE is the crop waiting to be picked, and picking it
        // completes the contract.
        boolean completedByCheck = data.getPatchType().isHealthCheckRequired();
        String name = CropNames.inSentence(crop);
        // A contract accepts only the crop it names, so preferences and the seed ladder have
        // no say.
        boolean outOfSeed = SeedSelector.definitelyOutOf(crop, state, data.getSeedsPerPatch(), inputs.getPreferences());
        boolean seen = false;
        boolean needsCuring = false;
        boolean needsClearing = false;
        long soonest = 0;
        // A living crop of another kind in the contract's ground and when it finishes, zero
        // for no date, and whether a patch of the contract's kind can take its crop now.
        Crop inTheWay = null;
        long freeAt = 0;
        boolean free = false;

        // The guild patches the crop can be planted in: usually one, but two for an
        // allotment, and a contract fills whichever of the pair is free.
        for (PatchRef ref : CONTRACT_PATCHES) {
            if (ref.type() != data.getPatchType()) {
                continue;
            }
            PatchPrediction patch = inputs.patchAt(ref);
            if (patch == null) {
                continue;
            }
            seen = true;
            // Weeds, or another crop in the patch the contract wants. Either way there is no
            // contract crop here, so it reads as one still to plant. Unless the player clears
            // for contracts, a crop still alive is waited out, never dug up: growing, or
            // diseased, which a cure saves. Of two, the one finishing first is named.
            if (patch.getCrop() != crop) {
                if (inputs.getPreferences().clearsForContracts()
                        || patch.getState() != CropState.DISEASED && !StopSkipRules.isStillGrowing(patch)) {
                    free = true;
                } else {
                    long first = earlier(patch.getDoneEstimateEpochSec(), freeAt);
                    if (inTheWay == null || first != freeAt) {
                        inTheWay = patch.getCrop();
                    }
                    freeAt = first;
                }
                continue;
            }
            // Remembered rather than returned on, because the other patch of the same crop
            // may be ready, and harvesting it finishes the contract outright. Diseased and
            // dead are kept apart: a plant cure saves a diseased crop, and a dead one needs
            // a spade.
            if (patch.getState() == CropState.DISEASED) {
                needsCuring = true;
                continue;
            }
            if (patch.getState() == CropState.DEAD) {
                needsClearing = true;
                continue;
            }
            // Already checked, so spent for the contract whatever produce it still carries.
            if (completedByCheck && patch.getState() == CropState.HARVESTABLE) {
                continue;
            }
            if (patch.isReadyAt(nowEpochSec)) {
                // Not possessive: crop names mix singular and plural ("jangerberries's").
                return dueAtThePatch(run, (completedByCheck ? CHECK_YOUR : HARVEST_YOUR) + name);
            }
            soonest = earlier(patch.getDoneEstimateEpochSec(), soonest);
        }

        // Curing first: a diseased patch dies on the next growth tick, and a dead one
        // will keep.
        if (needsCuring) {
            return dueAtThePatch(run, "your " + name + " is diseased");
        }
        if (needsClearing) {
            // "And replant" only when they have the seed, as in the empty-patch branch
            // below. Still DUE either way: the patch is not free until it is dug.
            return dueAtThePatch(run, "dig up your dead " + name + (outOfSeed ? "" : AND_REPLANT));
        }
        if (soonest > 0) {
            return build(run, RunStatus.PENDING, "ready in " + FarmingDurations.describe(soonest - nowEpochSec), soonest, false, false);
        }
        if (inTheWay != null && !free) {
            return build(run, RunStatus.PENDING, "waiting on your " + CropNames.inSentence(inTheWay)
                    + (freeAt > nowEpochSec ? ", " + FarmingDurations.describe(freeAt - nowEpochSec) : ""), freeAt, false, false);
        }
        // The contract's patch is visible and its crop is not growing in it.
        if (seen) {
            // An empty patch is a reason to go only while the player has the seed, as for
            // every other run. Only a definite nothing counts, so an unopened bank still
            // sends them.
            return outOfSeed ? build(run, RunStatus.PENDING, "no " + CropNames.inSentence(data.getSeedName()))
                    : dueAtThePatch(run, PLANT + name + " at the guild");
        }
        // Not been to the guild since the plugin started, so there is nothing to read.
        return build(run, RunStatus.UNSEEN, "guild patches not checked yet");
    }

    /** What each of a run's patches is doing, rolled up. */
    private static final class Tally {
        int seen;
        int actionable;
        int ready;
        /** Diseased, and still savable with a plant cure. */
        int needsHelp;
        /** Dead, and waiting on a spade. */
        int needsClearing;
        int empty;
        /** Patches never seen, assumed empty, that the player has a seed for. */
        int unseen;
        /** Empty patches with no tree rooted in them, the ground a sapling goes into. */
        int bare;
        /** Patches standing empty that the player has no seed for. */
        int seedless;
        /** Of the empty patches with a seed: a fruit tree, calquat, bush or cactus picked bare. */
        int picked;
        /** Of the empty patches with a seed: a lumber tree checked and still standing. */
        int checked;
        /** Checked fruit trees the run chops down and replants. */
        int grownTrees;
        /** Crops still growing, with or without an estimate. */
        int growing;
        /** Growing crops with no estimate of when they finish. */
        int undated;
        /** Growing crops the player put in on this trip. */
        int plantedThisTrip;
        long earliestReady;
        /** When the last estimated crop finishes. */
        long latestReady;
        /** The most recent time any of these patches was actually observed. */
        long lastSeen;
    }

    /**
     * What the run's own patches are doing: the route proper, without the woven-in extras
     * and without stops this player cannot reach.
     *
     * <p>The extras are things to do while already out there, not reasons to go. An
     * unreachable patch is not somewhere the player can act. Both would otherwise make a
     * run report itself due off a patch nothing can clear.
     *
     * <p>Only reachability filters stops here, unlike the walkthrough. The runs list counts
     * down to a crop still growing, so dropping it would replace a due date with silence.
     *
     * @param extras false for the route proper, which makes the verdict; true for the
     *               woven-in stops alone. Two passes keep every {@link Tally} meaning one
     *               side only.
     */
    private static Tally walkPatches(FarmingRun run, List<StopPlan> plans,
            FarmingInputs inputs, PlayerState state, boolean extras) {
        FarmingPreferences prefs = inputs.getPreferences();
        Tally tally = new Tally();
        for (StopPlan plan : plans) {
            RunStop stop = plan.getStop();
            // Visited stops on this pass's side only. A silenced stop is a patch the player
            // switched off, not an empty patch.
            if (!plan.isVisit() || stop.isOptional() != extras || PlantingGate.silences(run, stop, prefs)) {
                continue;
            }
            boolean seedless = definitelyOutOfSeeds(run, stop, state, prefs);
            // Whether Larry knows of a seed for the stop, which an unseen patch needs; asked
            // only once a patch proves unseen, since the ladder costs a walk per stop.
            Boolean knownHere = null;
            for (PatchRef patch : stop.getPatches()) {
                PatchPrediction prediction = inputs.patchAt(patch);
                // A patch never seen, counted as empty ground. Anything planted before Larry was
                // watching finished long ago, so the visit pays either way, and a run that waited
                // to see the patch would never send the player to see it. Counted apart from the
                // patches seen empty, so the detail can say the emptiness is assumed.
                //
                // Only a stop that plants, and only with a seed Larry knows of: planting is all
                // there is to do at ground assumed empty, so without one the patch counts for
                // nothing, neither "nothing to plant" nor ground waiting, and the player is asked
                // to open the seed stores instead.
                //
                // Never bare ground for the sapling count: a tree planted before Larry was
                // watching still stands, so an unseen patch asks for no sapling, and a fruit tree
                // run never waits for saplings to cover patches nobody has seen.
                if (prediction == null) {
                    if (knownHere == null) {
                        knownHere = knowsAseedFor(run, stop, state, prefs);
                    }
                    if (knownHere) {
                        tally.unseen++;
                        tally.actionable++;
                    }
                    continue;
                }
                tally.seen++;
                tally.lastSeen = Math.max(tally.lastSeen, prediction.getObservedAtEpochSec());
                // An extra seen going in on this trip is done with, ripe or not: a limpwurt
                // ripens within a trip's span, and the walkthrough sends nobody back for it
                // while the herb beside it grows. Diseased, it still wants its cure.
                if (extras && inputs.getTripStartedAt() > 0 && prediction.getPlantedAtEpochSec() >= inputs.getTripStartedAt()
                        && prediction.getState() != CropState.DISEASED) {
                    continue;
                }
                // A checked fruit tree no sapling may replace is left standing, as the
                // walkthrough leaves it, whether in fruit or picked bare. Fruit picked in
                // passing is work all the same, and with no sapling owned at all the tree
                // goes on to be counted as ground with nothing to plant.
                PatchWork.Act act = PatchWork.at(prediction, stop, inputs);
                if (stop.patchType() == PatchType.FRUIT_TREE && (act == PatchWork.Act.HARVEST ? !prefs.picksFruitInPassing()
                        : act == null && prediction.isFellable() && !seedless)) {
                    int floor = CropAssigner.worstReplacement(prediction.getCrop(), patch, inputs);
                    if (choicesAt(run, stop, state, prefs).stream()
                            .noneMatch(crop -> CropAssigner.tierOf(crop, patch) <= floor && !SeedSelector.definitelyOutOf(crop, state, 1, prefs))) {
                        continue;
                    }
                }
                classify(prediction, stop, inputs, state, tally, seedless);
            }
        }
        return tally;
    }

    /**
     * Whether this stop has nothing the player could put in the ground.
     *
     * <p>The choices are exactly the ones the walkthrough allocates from, via
     * {@link SeedSelector#plantableFrom}. A wider list would let a run report itself due
     * and then name no crop at any stop. A stop with a fixed crop accepts only the crop
     * {@link FixedCrops#cropFor} chooses.
     *
     * <p>A player holding only magic saplings with only yew ticked is out of seeds here;
     * ticking magic fixes it.
     *
     * <p>A crop the player has switched off counts as one they cannot plant. Only a
     * definite nothing counts: an unopened bank is silence, and dropping a patch on
     * silence is the expensive mistake.
     */
    // Package-private: the walkthrough asks the same question of a single stop, and one
    // implementation keeps the two from disagreeing on the same screen.
    static boolean definitelyOutOfSeeds(FarmingRun run, RunStop stop, PlayerState state, FarmingPreferences prefs) {
        List<Crop> choices = choicesAt(run, stop, state, prefs);
        // A stop that plants nothing, such as the contract errand, cannot be short of seeds. A
        // fixed-crop stop with every crop switched off is, whatever the player owns.
        return stop.isPlanting() && (stop.isFixedCrop() && choices.isEmpty()
                || SeedSelector.definitelyOutOfAll(choices, state, CropData.seedsPerPatch(stop.patchType()), prefs));
    }

    /**
     * The crops this stop may take, best first. A fixed-crop stop takes the one it would
     * plant, which has already fallen past every ticked crop the player is out of. The
     * reserved guild patch also takes the preset's pre-plant herbs while the player pre-plants
     * it, ticked or not.
     */
    private static List<Crop> choicesAt(FarmingRun run, RunStop stop, PlayerState state, FarmingPreferences prefs) {
        if (stop.isFixedCrop()) {
            Crop crop = FixedCrops.cropFor(stop, prefs, state);
            return crop == null ? List.of() : List.of(crop);
        }
        List<Crop> ladder = new ArrayList<>(DiaryPlantings.ladderAt(SeedSelector.plantableFrom(prefs, run.getSeedPatchType(), stop.patchType()),
                stop, state, prefs));
        if (prefs.preplantsGuildHerb() && PatchPriority.isReservedForContracts(stop.primaryPatch())) {
            ladder.addAll(Preset.DEFAULT.getPreplantHerbs());
        }
        return ladder;
    }

    /**
     * Whether a store Larry has seen holds enough seed to fill one patch at this stop, over
     * the same choices as {@link #definitelyOutOfSeeds}. With the bank unopened, neither
     * holds.
     */
    static boolean knowsAseedFor(FarmingRun run, RunStop stop, PlayerState state, FarmingPreferences prefs) {
        return stop.isPlanting() && choicesAt(run, stop, state, prefs).stream()
                .anyMatch(crop -> SeedSelector.knownToHold(crop, state, CropData.seedsPerPatch(stop.patchType()), prefs));
    }

    /**
     * One patch, sorted into the roll-up. Every question about what is waiting at it goes
     * through {@link PatchWork}, which the walkthrough also reads, so the runs list and the
     * walkthrough on screen beside it agree.
     */
    private static void classify(PatchPrediction prediction, RunStop stop,
            FarmingInputs inputs, PlayerState player, Tally tally, boolean seedless) {
        FarmingPreferences prefs = inputs.getPreferences();
        CropState state = prediction.getState();
        PatchWork.Act act = PatchWork.at(prediction, stop, inputs);
        PatchType type = stop.patchType();
        // An anima plant dies at the end of its time, seen or not, and is cleared only to
        // plant the next one: with no seed for that, it is ground with nothing to plant.
        if (type == PatchType.ANIMA && act == PatchWork.Act.CLEAR_DEAD && seedless) {
            tally.empty++;
            tally.seedless++;
            return;
        }
        // Any other disease or death comes only from a direct observation, never a prediction.
        // Counted apart: a plant cure saves a diseased patch, and a dead one wants a spade.
        if (act == PatchWork.Act.CLEAR_DEAD || state == CropState.DISEASED) {
            if (state == CropState.DISEASED) {
                tally.needsHelp++;
            } else {
                tally.needsClearing++;
            }
            tally.actionable++;
            return;
        }
        // A checked fruit tree the run replants wants a sapling as bare ground does. One still
        // waiting on its check is worth the trip for the check alone, and so is ripe fruit the
        // player picks in passing, so neither is counted.
        if (prefs.replantsGrownTrees() && type == PatchType.FRUIT_TREE && prediction.isFellable()
                && !(prefs.picksFruitInPassing() && act == PatchWork.Act.HARVEST)) {
            tally.grownTrees++;
        }
        // A ripe or unchecked bush counts as ready below, though it comes out after.
        if (PatchWork.standsEmpty(prediction, stop, inputs) || act == null
                        && PatchWork.comesOut(prediction, stop, prefs, player)) {
            // An empty patch is as good a reason to go as a finished crop; see
            // RunStatus.DUE. A checked tree lands here rather than under "ready": it
            // decodes identically to its own stump, so it would read ready for ever. A bush
            // picked bare lands here too: with nothing to pick, it is dug up for a fresh one.
            tally.empty++;
            // Bare ground takes a sapling. A tree still rooted here is not bare ground; one the
            // run replants was counted above, in grownTrees.
            if (!prediction.isFellable()) {
                tally.bare++;
            }
            // An empty patch is a reason to go only while the player has a seed for it.
            // Recorded rather than dropped, so the detail can say why the run went quiet.
            if (seedless) {
                tally.seedless++;
            } else {
                tally.actionable++;
                // Named apart from bare ground, which is all "empty" means to the player.
                if (prediction.isFellable()) {
                    // A calquat bears fruit like a fruit tree, so picked bare it is picked.
                    if (type == PatchType.FRUIT_TREE || type == PatchType.CALQUAT) {
                        tally.picked++;
                    } else {
                        tally.checked++;
                    }
                } else if (prediction.getCrop() != Crop.WEEDS && (type == PatchType.BUSH
                                || type == PatchType.CACTUS)) {
                    tally.picked++;
                }
            }
            return;
        }
        if (prediction.isIdle()) {
            return;
        }
        if (act != null) {
            tally.ready++;
            tally.actionable++;
            return;
        }
        long done = prediction.getDoneEstimateEpochSec();
        tally.growing++;
        if (done <= 0) {
            tally.undated++;
        } else if (plantedThisTrip(prediction, done, inputs.getTripStartedAt())) {
            tally.plantedThisTrip++;
        }
        tally.earliestReady = earlier(done, tally.earliestReady);
        tally.latestReady = Math.max(tally.latestReady, done);
    }

    /**
     * Whether this growing crop went in on the trip the player is on now: seen this trip,
     * and finishing no sooner than a crop planted a trip's length ago would. A crop merely
     * passed on another run (Catherby's herb patch beside its fruit tree) was planted long
     * before, so it fails the second half.
     */
    private static boolean plantedThisTrip(PatchPrediction prediction, long done, long tripStart) {
        if (tripStart <= 0) {
            return false;
        }
        // Seen going in: exact, so no slack. A fruit tree passed on this trip and planted
        // two hours before on another would pass the estimate below, since its stage is
        // 160 minutes.
        if (prediction.getPlantedAtEpochSec() > 0) {
            return prediction.getPlantedAtEpochSec() >= tripStart;
        }
        // The finish estimate snaps to the crop's growth ticks, so the planting it implies
        // can read up to one stage earlier than the crop went in.
        long stage = prediction.getCrop().getTickRateMinutes() * 60L;
        long plantedAt = done - prediction.getCrop().totalGrowSeconds();
        return prediction.getObservedAtEpochSec() >= tripStart && plantedAt + stage >= tripStart;
    }

    private static String dueDetail(Tally tally) {
        List<String> parts = new ArrayList<>();
        // Counts without "patches": the row is one short line, and a longer one is cut off.
        addCount(parts, tally.ready, "ready");
        addCount(parts, tally.needsHelp, "diseased");
        // Its own clause: "diseased" over a dead crop reads as something a plant cure fixes.
        addCount(parts, tally.needsClearing, "dead");
        // A seedless patch is also an empty one. Counting it twice cuts off the line, so the
        // count names only the empty patches the player can fill.
        addCount(parts, tally.empty - tally.seedless - tally.picked - tally.checked, "empty");
        addCount(parts, tally.picked, "picked");
        addCount(parts, tally.checked, "checked");
        // Apart from "empty": the emptiness is assumed until the player passes the patch.
        addCount(parts, tally.unseen, "unseen");
        // Said last: it explains why the run is smaller than it looks, and is no reason to go.
        // "Plant", not "seed": seaweed grows from spores.
        if (tally.seedless > 0) {
            parts.add(NOTHING_TO_PLANT);
        }
        return String.join(", ", parts);
    }

    /** Adds "3 ready" for a positive count, and nothing for none. */
    private static void addCount(List<String> parts, int count, String label) {
        if (count > 0) {
            parts.add(count + " " + label);
        }
    }

    /** The earlier of two dates, where zero is no date. */
    private static long earlier(long first, long second) {
        if (first <= 0) {
            return second;
        }
        return second <= 0 ? first : Math.min(first, second);
    }

    private static final String NOTHING_TO_PLANT = "nothing to plant";

    /** A run with no route to any of its stops, for any reason but a missing fairy ring. */
    private static final String NO_ROUTE_DETAIL = "no route";

    /** Worded for one patch or many: Hespori is a single patch. */
    private static final String UNSEEN_DETAIL = "not checked yet";

    // Durations are rounded by FarmingDurations, shared with the stop rows so one screen
    // never rounds the same number two ways.

    /**
     * For runs that cannot be a trip in progress and name no time to count down to: the
     * contract, a locked run, and one with no route.
     */
    private static FarmingRunStatus build(FarmingRun run, RunStatus status, String detail) {
        return build(run, status, detail, 0L, false, false);
    }

    /**
     * @param aboutThePatch a contract verdict about the guild patch itself; see
     *                      {@link FarmingRunStatus#isAboutThePatch()}
     */
    private static FarmingRunStatus build(FarmingRun run, RunStatus status, String detail,
            long readyAt, boolean tripUnfinished, boolean aboutThePatch) {
        return new FarmingRunStatus(run.getId().name(), run.getId().getDisplayName(),
                status.name(), detail, readyAt, run.getId().getIconItemId(), tripUnfinished, aboutThePatch);
    }

    /** Due now, with the act at the contract's patch named in {@code detail}. */
    private static FarmingRunStatus dueAtThePatch(FarmingRun run, String detail) {
        return build(run, RunStatus.DUE, detail, 0L, false, true);
    }
}
