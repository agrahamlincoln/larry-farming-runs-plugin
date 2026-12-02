package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.detection.*;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.*;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Turns a planned run into the flat, already-decided shape the panel renders.
 *
 * <p>Holds the entry points and the orchestration: which runs make the trip, the one book
 * it is walked on, the arrivals in walking order, and everything the panel shows around the
* rows. The parts live beside it: {@link RunPlanning} plans each run, with
 * {@link StopSkipRules} and {@link CropAssigner} deciding stops and crops;
 * {@link StopRowWriter} writes each arrival's row; {@link BankStopSplicer} adds the bank
 * rows.
 */
public final class FarmingAdviceBuilder {

    private FarmingAdviceBuilder() {
    }

    /**
     * The farming this player should go and do, walked through in full, with every run's
     * standing alongside it.
     *
     * <p>The trip covering every family with work waiting, or otherwise a run to walk through
     * on a quiet day, usually the herb run, so a quiet day still shows what the feature does.
     */
    public static FarmingAdvice forPlayer(PlayerState state, FarmingInputs inputs, long nowEpochSec) {
        // Built on the client thread on every tick that brings a change, so the plan
        // remembers what it has counted rather than walking the bank for each question.
        return state.recalling(() -> plan(state, inputs, nowEpochSec));
    }

    private static FarmingAdvice plan(PlayerState state, FarmingInputs inputs, long nowEpochSec) {
        // The caller's clock overrides the inputs' clock, so one second is in play. Inputs
        // built without a clock would otherwise never say what any stop was for.
        FarmingInputs given = (inputs != null ? inputs : FarmingInputs.none()).withNowEpochSec(nowEpochSec).seeing(state);
        FarmingAdvice advice = advise(state, given, nowEpochSec);
        // The bins are first judged on all the ash, before the trip's Fertile Soil casts are
        // counted. When the two together want more than the player owns, the casts keep their
        // ash and the trip is planned again with the bins sharing the rest. Each build decides
        // this from scratch, so the plan never swings between the two answers.
        int fertileAsh = advice != null ? advice.getFertileAsh() : 0;
        if (CompostBins.outrunTheAsh(given, state, fertileAsh)) {
            return advise(state, given.withFertileAsh(fertileAsh).seeing(state), nowEpochSec);
        }
        return advice;
    }

    /** The advice for these inputs, already seen for this player. */
    private static FarmingAdvice advise(PlayerState state, FarmingInputs given, long nowEpochSec) {
        Spellbook openBook = openBookOf(state);
        Map<RunId, Set<String>> reached = new EnumMap<>(RunId.class);
        List<FarmingRunStatus> runs = RunScheduler.schedule(state, given, openBook, nowEpochSec, reached);
        // Both paths below read the contract's row from the runs list's verdict, so the trip
        // and the quiet-day run cannot disagree about the contract.
        // Seen again, so the copy judges its bins once rather than at every reader.
        given = given.withContractRun(statusOf(runs, RunId.CONTRACT)).seeing(state);

        FarmingAdvice trip = adviseOnTrip(runs, state, given);
        if (trip != null) {
            return withRuns(trip, runs, reached, state, given);
        }

        RunId walk = runForAquietDay(runs, RunScheduler.herbRunsWaitForTheLevel(given.getPreferences(), state));
        return walk == null ? null : withRuns(adviseOnAquietDay(walk, state, given), runs, reached, state, given);
    }

    /**
     * The quiet day's run, walked as a trip of one family so its stops come in the order
     * they will keep once the run falls due and joins a real trip.
     *
     * <p>Once a run falls due, the walkthrough becomes the trip. Walked as a trip here too,
     * the run keeps its order and its routes at that moment.
     *
     * <p>Planned on its own only when the trip draws no row at all.
     */
    private static FarmingAdvice adviseOnAquietDay(RunId id, PlayerState state, FarmingInputs given) {
        // One cache for the scoring and the walk, as on a trip: a resolver depends only on
        // the inputs and the book.
        Map<Spellbook, CapabilityResolver> resolvers = RunVariants.newResolverCache();
        RunVariants.Choice pick = variantFor(id, state, given, resolvers);
        if (pick == null) {
            return null;
        }
        FarmingAdvice trip = walkTrip(List.of(pick), id.getDisplayName(), state, given, resolvers);
        return trip != null ? trip : adviseOn(pick.getRun(), state, given, pick.getPlanFor());
    }

    /** {@link RunId#DISPLAY_ORDER} as the ids the snapshot carries. */
    private static final List<String> RUN_ORDER = namesOf(RunId.DISPLAY_ORDER);

    /**
     * The walkthrough with every run's standing and the panel's settings added.
     *
     * @param reached the labels of the patches each run's plan visits, from the schedule
     */
    private static FarmingAdvice withRuns(FarmingAdvice advice, List<FarmingRunStatus> runs, Map<RunId, Set<String>> reached,
            PlayerState state, FarmingInputs inputs) {
        if (advice == null) {
            return null;
        }
        FarmingPreferences prefs = inputs.getPreferences();
        FarmingHouse house = RunSettings.house(prefs, state, inputs.getHouse());
        return advice.toBuilder().upgrades(GoalPlanner.after(advice.getUpgrades(), state, inputs, runs, reached))
                .lookOnce(LookOnce.sentence(state, house)).runs(runs).runOrder(RUN_ORDER)
                .switchedOff(RunSettings.switchedOff(prefs)).runSettings(RunSettings.forRuns(prefs, state, inputs::patchAt, inputs.getCompost(),
                        inputs.quietPicks(state)))
                .runFirst(RunSettings.runFirst(prefs)).waitForEveryPatch(RunSettings.waitForEveryPatch(prefs))
                .travelGroups(RunSettings.travelGroups(prefs, state, inputs.getHouse())).longestRuns(RunSettings.longestRuns(prefs)).house(house)
                .fairyRingBlocked(fairyRingBlocked(advice, state, inputs)).build();
    }

    /**
     * Whether nothing the player uses reaches a fairy ring, while the network itself is
     * open to them. Asked on the book the run is planned for, since spells are approaches
     * too: Varrock on the standard book, Salve graveyard and the library on Arceuus.
     */
    private static boolean fairyRingBlocked(FarmingAdvice advice, PlayerState state, FarmingInputs inputs) {
        Spellbook book = advice.getCarryFor() != null ? Spellbook.valueOf(advice.getCarryFor()) : Spellbook.STANDARD;
        CapabilityResolver asked = inputs.resolverOn(book);
        return asked.evaluate(FarmingCatalogue.toAfairyRing(), state, Map.of()) == CapabilityState.LACK
                && asked.resolve(Capability.FAIRY_RINGS, state).getState()
                        != CapabilityState.LACK;
    }

    /**
     * What to show when there is nothing to walk: the herb run, or else the first round of
     * patches offered, such as the fruit trees, ahead of the errands.
     *
     * <p>Herb, not whatever sorts first, because with nothing due the ranking means little.
     * Herb is the run a player most likely already does, unless
     * the herb run waits for the player's Farming level. A held herb run is still shown when
     * nothing else is offered, rather than nothing.
     *
     * @param herbsWait whether the herb run waits for the level, which passes it over
     */
    private static RunId runForAquietDay(List<FarmingRunStatus> runs, boolean herbsWait) {
        RunId herb = statusOf(runs, RunId.HERB) != null ? RunId.HERB : null;
        if (herb != null && !herbsWait) {
            return herb;
        }
        // A round of patches first: the contract and Hespori are single errands and make
        // a poor quiet-day walkthrough.
        RunId fallback = null;
        for (FarmingRunStatus run : runs) {
            RunId id = RunId.valueOf(run.getRunId());
            if (id == RunId.HERB) {
                continue;
            }
            if (!ERRANDS.contains(id)) {
                return id;
            }
            if (fallback == null) {
                fallback = id;
            }
        }
        return fallback != null ? fallback : herb;
    }

    /** The runs that are not a round of patches, which a quiet day walks only for want of one. */
    private static final Set<RunId> ERRANDS = EnumSet.of(RunId.CONTRACT, RunId.HESPORI, RunId.ANIMA);

    /**
     * The runs list's verdict on one family, or null when the player has switched that
     * family's crops off.
     */
    private static FarmingRunStatus statusOf(List<FarmingRunStatus> runs, RunId wanted) {
        return runs.stream().filter(run -> wanted.name().equals(run.getRunId())).findFirst().orElse(null);
    }

    /**
     * @param book the spellbook to plan the routes on, or null to follow the preview book
     *             and then the open one. Callers that already chose a variant pass the
     *             book it was chosen on, so the walkthrough and the runs list plan the
     *             same run on the same book even before the player swaps.
     */
    public static FarmingAdvice adviseOn(FarmingRun run, PlayerState state, FarmingInputs given, Spellbook book) {
        FarmingInputs inputs = given.seeing(state);
        Spellbook openBook = openBookOf(state);
        Spellbook planFor = book != null ? book : inputs.getPreviewBook() != null ? inputs.getPreviewBook() : openBook;
        // Without the ledger every route resolves as though the day's limited teleports
        // were unspent.
        CapabilityResolver resolver = inputs.resolverOn(planFor);
        // Planned in the catalogue's order, not as part of the merged circuit.
        SeedSelector.Stock rotationStock = SeedSelector.rotationStock(inputs.getPreferences(), state);
        RunPlanning.RunPlan planned = RunPlanning.planRun(run, state, inputs, resolver, rotationStock, null, false);
        RunPlanner planner = new RunPlanner(resolver);
        // Routed again against the best-homes-first order, as the circuit is. planRun
        // settled its routes in the catalogue's order, so a rung leaning on another stop or
        // on where the player stands was decided for a position the stop no longer holds.
        Itinerary.Trip trip = RunPlanning.replanAcrossTheCircuit(Itinerary.alone(planned.forTrip(), state), planner, state);
        return drawTrip(trip, false, run.getId().getDisplayName(), run, planned.plantedIn,
                state, planner, inputs, planFor);
    }

    // --- Planning a trip -----------------------------------------------------

    /**
     * Every family with work waiting, walked as one circuit.
     *
     * <p>Plans every due family and hands the stops to {@link Itinerary}, which puts them
     * in circuit order so a place is visited once.
     *
     * <p><b>One spellbook for the whole trip</b>, chosen by {@link #bookForTrip}. Planning
     * each family on its own best book would produce a circuit no single player could walk.
     *
     * @return null when nothing is due
     */
    private static FarmingAdvice adviseOnTrip(List<FarmingRunStatus> runs, PlayerState state, FarmingInputs inputs) {
        // Shared across families: building a resolver is the expensive half of scoring a
        // variant, and this scores every due family on every snapshot.
        Map<Spellbook, CapabilityResolver> resolvers = RunVariants.newResolverCache();
        List<RunVariants.Choice> due = new ArrayList<>();
        for (FarmingRunStatus status : runs) {
            // An unfinished trip counts as due. Planting the last herb takes the herb run
            // out of DUE, and a trip built on DUE alone would drop its woven-in stops
            // (Ortus Farm, the Monastery bushes) before the player reached them.
            if (!RunStatus.DUE.name().equals(status.getStatus()) && !status.isTripUnfinished()) {
                continue;
            }
            RunVariants.Choice choice = variantFor(RunId.valueOf(status.getRunId()), state, inputs, resolvers);
            if (choice != null) {
                due.add(choice);
            }
        }
        if (due.isEmpty()) {
            return null;
        }
        return walkTrip(due, "Farm run", state, inputs, resolvers);
    }

    /**
     * The trip over these families, or null when it draws no row.
     *
     * @param due the families on the trip, in the scheduler's ranking, which picks the
     *     respawn suggestion. The stops are merged in priority order instead, so a family
     *     coming due or going quiet never re-decides which family's stop leads an arrival
     *     or wins a patch two families name.
     * @param runName the walkthrough's title
     * @param resolvers one resolver per book, shared with the scoring that chose {@code due}
     */
    private static FarmingAdvice walkTrip(List<RunVariants.Choice> due, String runName, PlayerState state, FarmingInputs inputs,
            Map<Spellbook, CapabilityResolver> resolvers) {
        List<RunVariants.Choice> sorted = new ArrayList<>(due);
        // The preset's order, even for a player who runs herbs first.
        sorted.sort(Comparator.comparingInt(choice -> choice.getRun().getId().getPriority()));
        List<RunVariants.Choice> merged = bookForTrip(sorted, state, inputs, resolvers);

        Spellbook planFor = bookAskedFor(merged, openBookOf(state));
        CapabilityResolver resolver = resolvers.computeIfAbsent(planFor, inputs::resolverOn);

        List<Itinerary.Planned> planned = new ArrayList<>(merged.size());
        // One map for the whole trip. Patches are globally unique, and the rows are drawn
        // off the merged circuit, where a family is no longer indexable.
        Map<PatchRef, Crop> plantedIn = new HashMap<>();
        // Counted once and drawn down as the families take from it, so two families
        // drawing the rotation cannot each claim the same stack in full.
        SeedSelector.Stock rotationStock = SeedSelector.rotationStock(inputs.getPreferences(), state);
        // The contract's named seed leaves the stock before anything draws, so no herb patch
        // is offered it. Then the families that draw only filler (the contract's reserved
        // guild patch) draw last: filler takes carried seeds first, and must not take the
        // good seeds the player withdrew for the herb run.
        boolean[] contractSeedTaken = new boolean[merged.size()];
        List<Integer> drawOrder = new ArrayList<>(merged.size());
        for (int i = 0; i < merged.size(); i++) {
            contractSeedTaken[i] = RunPlanning.takeTheContractsSeedFirst(merged.get(i).getRun(), state, inputs, resolver, rotationStock);
            drawOrder.add(i);
        }
        drawOrder.sort(Comparator.comparing((Integer i) -> RunPlanning.drawsOnlyFiller(merged.get(i).getRun())));
        RunPlanning.RunPlan[] runs = new RunPlanning.RunPlan[merged.size()];
        for (int i : drawOrder) {
            runs[i] = RunPlanning.planRun(merged.get(i).getRun(), state, inputs, resolver, rotationStock, planFor, contractSeedTaken[i]);
        }
        for (RunPlanning.RunPlan run : runs) {
            planned.add(run.forTrip());
            plantedIn.putAll(run.plantedIn);
        }

        RunPlanner planner = new RunPlanner(resolver);
        // Merged, then routed again against the merged order. Each run chose its routes
        // knowing only its own stops in its own order; the circuit interleaves families
        // and lifts best homes forward, so a rung leaning on a patch can now come before it.
        // The Monastery bushes move first, so the leg they start is routed from them. Once a
        // trip is underway, the stops on screen keep their order, from the first still
        // to visit.
        Itinerary.Trip trip = RunPlanning.replanAcrossTheCircuit(headingFirst(
                CloakToTheRings.bushesBeforeTheFirstRing(Itinerary.merge(planned, state), resolver, state), inputs), planner, state);
        // The respawn suggestion follows the family the ranking puts first, as the trip walks it.
        FarmingRun respawnFor = merged.get(sorted.indexOf(due.get(0))).getRun();
        return drawTrip(trip, true, runName, respawnFor, plantedIn, state, planner, inputs, planFor);
    }

    /**
     * The walkthrough of a planned trip: a row per arrival, then the bag and everything
     * around the rows.
     *
     * @param merged true for a merged trip, which plans a combined route for an arrival
     *     working two patches; false for a single run, which keeps each lead's own route
     * @param respawnFor the run whose respawn point the suggestion follows
     * @return the walkthrough, or null when a merged trip draws no row; a single run is the
     *     trip even with no row
     */
    private static FarmingAdvice drawTrip(Itinerary.Trip planned, boolean merged,
            String runName, FarmingRun respawnFor, Map<PatchRef, Crop> plantedIn,
            PlayerState state, RunPlanner planner, FarmingInputs inputs, Spellbook planFor) {
        Itinerary.Trip trip = StopSkipRules.pickFruitOnlyInPassing(planned, inputs, planner, state);
        CapabilityResolver resolver = planner.resolver();
        // claimed holds the cooldown teleports the rows so far send the player by, and
        // claiming plans without them. A cooldown outlasts the trip, so each is cast once.
        Set<Capability> claimed = EnumSet.noneOf(Capability.class);
        RunPlanner claiming = planner;
        List<List<Crop>> cropFor = new ArrayList<>(trip.getCropFor());
        List<FarmingStopAdvice> stops = new ArrayList<>(trip.getVisits().size());
        // Grown as the circuit is walked, for visits that earn an arrival's combined route
        // (planned here, not in replanAcrossTheCircuit). Filled for any combined chain with a
        // rung that leans on a patch.
        Map<PatchRef, CapabilityState> reached = new LinkedHashMap<>();
        // The families the player will see rows for, in circuit order.
        Set<RunId> covered = new LinkedHashSet<>();
        // The visits the player is making, and where each one's row sits in {@code stops}.
        // The bag is simulated over the shorter list, and its leg indices must map back to
        // a row.
        List<List<Integer>> made = new ArrayList<>();
        List<Integer> rowOf = new ArrayList<>();
        // Only the first arrival made may be routed from where the player stands. Cleared on
        // the first VISIT row, the same journey replanLeaningRungs spends it on
        // (StopRowWriter.isJourney).
        boolean mayStandHere = true;
        // What the last journey leaves the next, as replanLeaningRungs tracks it.
        RunPlanner.Start start = null;
        // The trip's plans, less the way to the first arrival when the player already stands there.
        List<StopPlan> tripPlans = new ArrayList<>(trip.getPlans());
        for (List<Integer> visit : trip.getVisits()) {
            RunPlanning.routeAroundClaims(visit, tripPlans, cropFor, claimed, claiming, state, reached, start);
            // Standing in the first arrival made, its visits need no route to read and no
            // teleport to pack, so the row leads with its work.
            boolean here = mayStandHere && StopRowWriter.isJourney(visit, tripPlans) && standsIn(visit, tripPlans, state);
            if (here) {
                visit.forEach(index -> tripPlans.set(index, standingAt(tripPlans.get(index))));
            }
            StopPlan route = merged && !here ? StopRowWriter.routeForVisit(visit, tripPlans,
                    StopRowWriter.leadOf(visit, tripPlans), claiming, state, reached, mayStandHere, start) : null;
            FarmingStopAdvice row = StopRowWriter.adviseOnGroup(visit, tripPlans, cropFor, plantedIn, inputs, route, state);
            start = CloakToTheRings.after(start, visit, tripPlans, resolver, state);
            stops.add(row);
            // Only VISIT rows feed the bag and the reached patches. The sim banks at any
            // arrival on a leg that has a bank, so a skipped visit would let it break the
            // trip somewhere the walkthrough is not sending the player. A rung leaning on a
            // patch is free only once the player has stood there.
            if (row.getOutcome() == FarmingStopAdvice.Outcome.VISIT) {
                made.add(visit);
                rowOf.add(stops.size() - 1);
                // The patches the visit works, each as sure as its own stop's plan (not the
                // arrival plan routeForVisit may have found).
                for (int index : visit) {
                    RunPlanner.stood(reached, tripPlans.get(index));
                }
                mayStandHere = false;
                // Claimed from the route the row prints, which is the cast the player makes. A
                // sibling's own route is not taken: it comes along on the lead's journey.
                claimed.addAll(RunPlanning.cooldownsOf(route != null ? route : StopRowWriter.leadOf(visit, tripPlans)));
                claiming = new RunPlanner(resolver.claiming(claimed));
            }
            for (int index : visit) {
                covered.add(trip.getRunFor().get(index));
            }
        }

        // No arrival drew a row, so there is no trip and the caller falls back to its
        // quiet-day run.
        if (stops.isEmpty() && merged) {
            return null;
        }
        boolean underway = underway(trip.getVisits(), tripPlans, trip.getRunFor(), inputs);
        // A single run is itself the trip, so the panel has one rule for "which families am
        // I looking at?".
        List<String> tripRuns = merged ? namesOf(covered) : List.of(respawnFor.getId().name());

        // The bag is simulated over the arrivals made, the bank stops spliced in, and
        // everything the panel shows around the rows added.
        List<StopPlan> plans = onTheJourneys(tripPlans, made);
        // One answer for the loadout and the bag simulation. The packing list names the
        // basket either way.
        CarryPlanner.BasketPlace basket = CarryPlanner.basketPlace(plans, cropFor, state, inputs);
        InventorySim.Plan bag = InventorySim.plan(InventoryDemands.forTrip(made, plans, cropFor, inputs, state, resolver),
                InventoryDemands.fixturesFor(state, resolver, plans, inputs, basket == CarryPlanner.BasketPlace.BAG));
        List<SlotAdvice> loadout = LoadoutPlanner.plan(state, CarryPlanner.staffWielded(plans, state, resolver),
                teleportsByExplorersRing(plans), basket == CarryPlanner.BasketPlace.BACK);
        WithdrawalPlanner.Withdrawals withdrawals = WithdrawalPlanner.forBankStops(bag, made,
                plans, cropFor, state, resolver, inputs, underway);
        List<FarmingCarryItem> carry = CarryPlanner.plan(plans, cropFor, state, resolver, inputs);
        int fertileAsh = FertileSoil.inUse(inputs.getPreferences(), state, resolver.getBook())
                ? FertileSoil.castsFor(plans, cropFor) * FertileSoil.ASH_PER_CAST : 0;
        return FarmingAdvice.builder().runName(runName).tripRuns(tripRuns).fertileAsh(fertileAsh)
                // A leg's ends index {@code made}, whose entries index {@code plans}.
                .stops(BankStopSplicer.withBankStops(withCardNotes(stops, bag, made, rowOf,
                        plans, cropFor, carry, underway, state, resolver, inputs), bag, rowOf, withdrawals, underway))
                .carryNow(underway ? List.of() : nowHalf(withdrawals.getFirstStretch(), carry)).underway(underway)
                .upgrades(LoadoutPlanner.upgrades(loadout)).carry(carry).herbNote(untickedHerbNote(state, inputs, plans))
                .respawnAction(respawnAction(respawnFor, state, resolver)).carryFor(planFor.name())
                .spellbookOpen(openBookOf(state).name()).build();
    }

    /**
     * The plans with every visit off the arrivals made turned into a skip. A visit under a
     * skipped lead, such as an allotment beside a herb patch with no seed, sends nobody to
     * its farm ({@link StopRowWriter#isJourney}), so the bag packs no teleport, seed or
     * compost for it.
     */
    private static List<StopPlan> onTheJourneys(List<StopPlan> plans, List<List<Integer>> made) {
        List<StopPlan> going = new ArrayList<>(plans.size());
        for (StopPlan plan : plans) {
            going.add(plan.isVisit() ? StopPlan.skip(plan.getStop(), "", FarmingSkipReason.NOT_WORTH_TRIP, plan.getReadyAtEpochSec()) : plan);
        }
        for (List<Integer> visit : made) {
            for (int index : visit) {
                going.set(index, plans.get(index));
            }
        }
        return going;
    }

    /**
     * The trip walked on in the order the plan on screen gave, from the first stop on it
     * still to visit. Before the trip is underway the circuit's order stands.
     *
     * <p>The stop on screen first can be one just worked, and a worked stop can move its
     * neighbours on the trip: Kastori follows Ortus Farm while its cheapest route starts from
     * that patch, and once the patch is done that route is gone and Kastori's place on the
     * trip can change. So the trip starts at the first stop on screen still to visit, never
     * at a worked one. The stops on screen also keep their order, so a stop whose circuit
     * seat lies earlier, such as a run that comes due partway round, never jumps ahead of the
     * player's plan and what they packed for it. A seat behind the player goes to the end
     * rather than turning them round. Stops match by arrival, since two rows can share a
     * name.
     */
    private static Itinerary.Trip headingFirst(Itinerary.Trip trip, FarmingInputs inputs) {
        List<String> ahead = inputs.getAhead();
        List<List<Integer>> visits = new ArrayList<>(trip.getVisits());
        if (ahead.isEmpty() || !underway(visits, trip.getPlans(), trip.getRunFor(), inputs)) {
            return trip;
        }
        // The seats the stops on screen hold now, refilled with those stops in screen order.
        // A plan has one row per arrival, so no two stops share a place on screen.
        List<Integer> seats = new ArrayList<>();
        TreeMap<Integer, List<Integer>> byPlaceOnScreen = new TreeMap<>();
        for (int i = 0; i < visits.size(); i++) {
            List<Integer> group = visits.get(i);
            int placeOnScreen = ahead.indexOf(trip.getPlans().get(group.get(0)).getStop().getArrival().name());
            if (placeOnScreen >= 0 && !StopRowWriter.visitsIn(group, trip.getPlans()).isEmpty()) {
                seats.add(i);
                byPlaceOnScreen.put(placeOnScreen, group);
            }
        }
        if (seats.isEmpty()) {
            return trip;
        }
        Iterator<List<Integer>> inScreenOrder = byPlaceOnScreen.values().iterator();
        for (int seat : seats) {
            visits.set(seat, inScreenOrder.next());
        }
        Collections.rotate(visits, -seats.get(0));
        return trip.revisited(visits);
    }

    /** Run ids as the snapshot speaks them, immutable, in the given (circuit) order. */
    private static List<String> namesOf(Collection<RunId> runs) {
        return runs.stream().map(RunId::name).collect(Collectors.toUnmodifiableList());
    }

    /** Whether the player stands in the map region of a patch this arrival visits. */
    private static boolean standsIn(List<Integer> visit, List<StopPlan> plans, PlayerState state) {
        return state != null && StopRowWriter.visitsIn(visit, plans).stream().anyMatch(plan -> plan.getStop().isIn(state.getRegionId()));
    }

    /** A visit made from where the player stands: no route, no teleport, nothing it leans on. */
    private static StopPlan standingAt(StopPlan plan) {
        return plan.isVisit() ? new StopPlan(plan.getStop(), StopPlan.Outcome.VISIT, null, CapabilityState.HAVE, "", null,
                plan.getReadyAtEpochSec(), Set.of(), null) : plan;
    }

    /**
     * Whether the player is partway round the walkthrough on screen: some stop on it is off
     * the walkthrough with a crop growing that was seen within one trip's span, and the
     * family that stop belongs to still has an arrival to make.
     *
     * <p>The family check keeps a finished run from leaking into the next one. Straight
     * after a herb run every herb patch is freshly growing, and a later trip or the
     * quiet-day herb walkthrough still lists them as skipped. Those sightings belong to a
     * trip that is over unless the herb family has somewhere left to go.
     *
     * @param arrivals the arrivals that drew a row, as indices into {@code plans}
     * @param runFor the family each plan belongs to, index for index with {@code plans}
     */
    static boolean underway(List<List<Integer>> arrivals, List<StopPlan> plans, List<RunId> runFor, FarmingInputs inputs) {
        // Without a clock every sighting would read as moments ago.
        if (inputs.getNowEpochSec() <= 0) {
            return false;
        }
        Set<RunId> stillVisiting = EnumSet.noneOf(RunId.class);
        for (List<Integer> group : arrivals) {
            for (int index : group) {
                if (plans.get(index).isVisit()) {
                    stillVisiting.add(runFor.get(index));
                }
            }
        }
        for (List<Integer> group : arrivals) {
            for (int index : group) {
                if (stillVisiting.contains(runFor.get(index)) && grewThisTrip(plans.get(index), inputs)) {
                    return true;
                }
            }
        }
        return false;
    }

    /**
     * Whether this stop is off the walkthrough with a crop still growing in its patch that
     * was seen within one trip's span.
     *
     * <p>Patches report only while the player stands near them, so a fresh sighting of a
     * growing crop means they planted it or walked past it on this trip. The window is the
     * runs list's ({@link RunScheduler#seenThisTrip}), so the two agree on when a trip ends:
     * one sighting within it is enough, as the latest patch of a running trip always is.
     *
     * <p>Read off the patch, not off the skip reason. Route skips are settled before growth
     * is checked, so a patch the player has just planted can still be skipped as not worth
     * the trip when the planner does not know the way the player came.
     *
     * <p>Standing crops do not count: a bush left standing is passed on every run and says
     * nothing about this one.
     */
    private static boolean grewThisTrip(StopPlan plan, FarmingInputs inputs) {
        return !plan.isVisit() && plan.getSkipReason() != FarmingSkipReason.STANDING_CROP
                && plan.getStop().getPatches().stream().map(inputs::patchAt).anyMatch(seen ->
                        StopSkipRules.isStillGrowing(seen) && RunScheduler.seenThisTrip(seen.getObservedAtEpochSec(), inputs.getNowEpochSec()));
    }

    /**
     * Chooses the one book the whole trip is walked on, which {@link #bookAskedFor} reads off
     * the families this returns. Its rungs route every stop, and its seats order every
     * family's stops on the circuit.
     *
     * <p>The first book any family <em>asked</em> for, otherwise the open one. Only the herb
     * run comes in per-book variants; every other {@link RunVariants.Choice} names the open
     * book. Taking the top-ranked family's book instead would plan a trailing herb run's
     * Arceuus route on Standard and silently drop patches.
     *
     * <p>A swap may turn another family's spell into a tablet, and the player is told to
     * swap. But a swap earns its keep in one family's patches and costs every other family
     * its spells: without tablets, a tree run of Standard teleports reaches none of its
     * patches on Lunar, though the runs list counts it due on the book the player has open.
     * So a swap that strands a family is undone: every family off the open book is chosen
     * again on it, unless that would strand one of them instead. Reachable patches are
     * counted as {@link RunVariants.Choice} counts them. Only stranding is measured: a swap
     * that cuts another family to fewer patches, but not zero, stands.
     *
     * @return the families as the trip walks them: {@code due} itself, or a copy with the
     *     swapping families chosen again on the open book
     */
    static List<RunVariants.Choice> bookForTrip(List<RunVariants.Choice> due, PlayerState state, FarmingInputs inputs,
            Map<Spellbook, CapabilityResolver> resolvers) {
        Spellbook openBook = openBookOf(state);
        Spellbook swapTo = bookAskedFor(due, openBook);
        if (swapTo == openBook || due.stream().noneMatch(choice -> choice.getPlanFor() != swapTo
                && strands(choice, RunVariants.bestOn(List.of(choice.getRun()), state, openBook, swapTo, inputs, resolvers)))) {
            return due;
        }
        List<RunVariants.Choice> unswapped = new ArrayList<>(due.size());
        for (RunVariants.Choice choice : due) {
            RunVariants.Choice again = choice.getPlanFor() == openBook ? choice : RunVariants.bestOn(
                    FarmingCatalogue.runsById().get(choice.getRun().getId()), state, openBook, openBook, inputs, resolvers);
            if (strands(choice, again)) {
                return due;
            }
            unswapped.add(again);
        }
        return unswapped;
    }

    /** The first book any family asks for other than the open one, else the open one. */
    private static Spellbook bookAskedFor(List<RunVariants.Choice> due, Spellbook openBook) {
        return due.stream().map(RunVariants.Choice::getPlanFor).filter(book -> book != openBook && book != Spellbook.ANY)
                .findFirst().orElse(openBook);
    }

    /** Whether a family that reached a patch as it was chosen reaches none chosen this other way. */
    private static boolean strands(RunVariants.Choice before, RunVariants.Choice after) {
        return before.getReachablePatches() > 0 && after.getReachablePatches() == 0;
    }

    // --- Seeds ---------------------------------------------------------------

    /**
     * A note for the player carrying herb seeds the rotation will not plant because they
     * are switched off in the herb run's grid, or empty. The grid stays the rule, so the run
     * says why the seeds in the inventory are passed over instead of quietly planting them.
     *
     * <p>Empty when no visit plants a herb patch: with no herb planting on screen the seeds
     * are not being passed over.
     */
    private static String untickedHerbNote(PlayerState state, FarmingInputs inputs, List<StopPlan> plans) {
        if (!plantsTheHerbRotation(plans)) {
            return "";
        }
        List<Crop> unticked = SeedSelector.carriedButUnticked(inputs.getPreferences(), state);
        if (unticked.isEmpty()) {
            return "";
        }
        List<String> names = unticked.stream().map(CropNames::inSentence).collect(Collectors.toList());
        return "You carry " + LookOnce.joined(names, "and") + " seeds. Turn them on under "
                + RunId.HERB.getDisplayName() + " to plant them.";
    }

    /** Whether any visit plants a herb patch the rotation fills. */
    private static boolean plantsTheHerbRotation(List<StopPlan> plans) {
        return plans.stream().anyMatch(plan -> plan.isVisit() && plan.getStop().isPlanting() && !plan.getStop().isFixedCrop()
                && plan.getStop().patchType() == PatchType.HERB);
    }

    // --- Spellbook -----------------------------------------------------------

    /**
     * Which version of a run to show, decided as the runs list decides it: by which reaches
     * the most patches for this player, not by the book the default route prefers.
     *
     * <p>A preview book picks the variant written for it outright.
     *
     * @param resolvers one resolver per book, shared across calls because building them is
     *                  the expensive half of the answer
     */
    static RunVariants.Choice variantFor(RunId id, PlayerState state,
            FarmingInputs inputs, Map<Spellbook, CapabilityResolver> resolvers) {
        List<FarmingRun> variants = FarmingCatalogue.runsById().getOrDefault(id, List.of());
        if (variants.isEmpty()) {
            return null;
        }
        Spellbook preview = inputs.getPreviewBook();
        if (preview != null) {
            for (FarmingRun run : variants) {
                if (run.getSpellbook() == preview) {
                    return new RunVariants.Choice(run, preview, 0, 0, List.of());
                }
            }
            // A book this run has no version of (Standard, for the herb run). The best
            // variant is still planned on the named book.
            return RunVariants.best(variants, state, preview, inputs, resolvers).withPlanFor(preview);
        }
        return RunVariants.best(variants, state, openBookOf(state), inputs, resolvers);
    }

    /** The book the player has open, as the vocabulary the teleport model speaks. */
    static Spellbook openBookOf(PlayerState state) {
        Map<Integer, Integer> varbits = state == null ? null : state.getVarbits();
        Integer book = varbits == null ? null : varbits.get(CapabilitySources.SPELLBOOK_VARBIT);
        switch (book == null ? CapabilitySources.STANDARD_SPELLBOOK : book) {
            case CapabilitySources.LUNAR_SPELLBOOK:
                return Spellbook.LUNAR;
            case CapabilitySources.ARCEUUS_SPELLBOOK:
                return Spellbook.ARCEUUS;
            default:
                // Ancients included: the runs use none of its spells.
                return Spellbook.STANDARD;
        }
    }

    /**
     * The rows with their card notes: the tools to leave with the leprechaun at the last
     * stop that uses each, and, partway round, what the next stop needs that the bag lacks.
     *
     * @param rowOf where each arrival in {@code made} sits in {@code stops}
     */
    private static List<FarmingStopAdvice> withCardNotes(List<FarmingStopAdvice> stops,
            InventorySim.Plan bag, List<List<Integer>> made, List<Integer> rowOf,
            List<StopPlan> plans, List<List<Crop>> cropFor, List<FarmingCarryItem> carry,
            boolean underway, PlayerState state, CapabilityResolver resolver, FarmingInputs inputs) {
        List<FarmingStopAdvice> rows = new ArrayList<>(stops);
        for (Map.Entry<Integer, List<FarmingCarryItem>> leave : LeprechaunPlanner.leaveAt(made,
                plans, cropFor, carry, underway, state).entrySet()) {
            int row = rowOf.get(leave.getKey());
            rows.set(row, rows.get(row).toBuilder().leprechaun(LeprechaunPlanner.sentence(leave.getValue())).build());
        }
        if (underway && !made.isEmpty()) {
            List<StopPlan> here = StopPlan.pick(plans, made.get(0));
            String missing = MissingItems.at(here, StopPlan.pick(cropFor, made.get(0)), LeprechaunPlanner.hasLeprechaun(made.get(0), plans),
                    bankBefore(bag, here), state, resolver, inputs);
            if (!missing.isEmpty()) {
                int row = rowOf.get(0);
                rows.set(row, rows.get(row).toBuilder().warning(missing).build());
            }
        }
        return rows;
    }

    /**
     * The bank the warning on the next stop names: the bank row drawn before it, when the
     * bag simulation banks there, else the bank on the stop's own route, else none.
     */
    private static Bank bankBefore(InventorySim.Plan bag, List<StopPlan> here) {
        for (InventorySim.Leg leg : bag.getLegs()) {
            if (leg.getFrom() == 0 && leg.getBankAt() != null && leg.getBankPlace() != null) {
                return leg.getBankPlace();
            }
        }
        for (StopPlan plan : here) {
            if (plan.isVisit() && plan.getRoute() != null && plan.getRoute().getBank() != null) {
                return plan.getRoute().getBank();
            }
        }
        return null;
    }

    /**
     * The packing list's "now" half: the first stretch's lines, in the whole list's order so
     * the grid does not reorder when the split comes and goes.
     *
     * <p>A line the player owns nowhere stays in, whichever stretch needs it: no bank hands
     * it over, so no Later band would name it, and the grid is the only place it shows.
     *
     * @return empty when no later bank splits the trip
     */
    static List<FarmingCarryItem> nowHalf(List<FarmingCarryItem> firstStretch, List<FarmingCarryItem> carry) {
        if (firstStretch.isEmpty()) {
            return List.of();
        }
        Map<Integer, FarmingCarryItem> stretch = new LinkedHashMap<>();
        for (FarmingCarryItem line : firstStretch) {
            stretch.put(line.getItemId(), line);
        }
        List<FarmingCarryItem> now = new ArrayList<>(firstStretch.size());
        for (FarmingCarryItem line : carry) {
            FarmingCarryItem mine = stretch.remove(line.getItemId());
            if (mine != null) {
                now.add(mine);
            } else if (line.getAvailability() == FarmingCarryItem.Availability.MISSING) {
                now.add(line);
            }
        }
        // Anything the whole list does not name keeps its own order at the end.
        now.addAll(stretch.values());
        return now;
    }

    /**
     * Whether a visited stop teleports by the Explorer's ring. The planner offers such a rung
     * only while the ring has a teleport left today, so this also says one is left.
     */
    private static boolean teleportsByExplorersRing(List<StopPlan> plans) {
        return plans.stream().filter(plan -> plan.isVisit() && plan.getNeeds() != null).flatMap(plan -> plan.getNeeds().stream())
                .anyMatch(need -> need.getTierFamily() == Capability.TierFamily.EXPLORERS_RING);
    }

    /**
     * The respawn point worth setting before this run, or empty when there is nothing
     * useful to say.
     *
     * <p>Silent when the run has no respawn town, when the player already respawns there,
     * when they cannot select the town (its unlock is not definitely held), when they
     * cannot cast Respawn Teleport, or while the setting is unread.
     */
    private static String respawnAction(FarmingRun run, PlayerState state, CapabilityResolver resolver) {
        String wanted = run.getRespawnTown();
        if (wanted == null || wanted.isEmpty()) {
            return "";
        }
        // Respawn Teleport (Arceuus, 34 Magic) is the only thing a respawn point helps.
        if (resolver.resolve(Capability.RESPAWN_TELEPORT, state).getState() == CapabilityState.LACK) {
            return "";
        }
        String selected = CapabilitySources.selectedRespawnTown(state);
        if (selected == null || selected.equals(wanted)) {
            return "";
        }
        // Suggest only on a definite yes; UNKNOWN (including a town with no unlock rule)
        // stays silent.
        if (CapabilitySources.canSelectRespawn(wanted, state) != CapabilityState.HAVE) {
            return "";
        }
        return "Set your respawn point to " + wanted + " to shorten this run. It is " + selected + " now.";
    }
}
