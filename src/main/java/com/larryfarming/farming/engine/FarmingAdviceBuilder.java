package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.detection.*;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.*;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.Stream;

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
        return state.recalling(() -> {
            // The caller's clock overrides the inputs' clock, so one second is in play. Inputs
            // built without a clock would otherwise never say what any stop was for.
            FarmingInputs given = (inputs != null ? inputs : FarmingInputs.none()).withNowEpochSec(nowEpochSec).seeing(state);
            FarmingAdvice advice = advise(state, given);
            // The bins are first judged on all the ash, before the trip's Fertile Soil casts are
            // counted. When the two together want more than the player owns, the casts keep their
            // ash and the trip is planned again with the bins sharing the rest. Each build decides
            // this from scratch, so the plan never swings between the two answers.
            int fertileAsh = advice != null ? advice.getFertileAsh() : 0;
            if (CompostBins.outrunTheAsh(given, state, fertileAsh)) {
                return advise(state, given.withFertileAsh(fertileAsh).seeing(state));
            }
            return advice;
        });
    }

    /** The advice for these inputs, already seen for this player. */
    private static FarmingAdvice advise(PlayerState state, FarmingInputs given) {
        Spellbook openBook = openBookOf(state);
        Map<RunId, Set<String>> reached = new EnumMap<>(RunId.class);
        List<FarmingRunStatus> runs = RunScheduler.schedule(state, given, openBook, reached);
        // Both paths below read the contract's row from the runs list's verdict, so the trip
        // and the quiet-day run cannot disagree about the contract.
        // Seen again, so the copy judges its bins once rather than at every reader.
        given = given.withContractRun(statusOf(runs, RunId.CONTRACT)).seeing(state);

        FarmingPreferences prefs = given.getPreferences();
        FarmingAdvice advice = adviseOnTrip(runs, state, given);
        if (advice == null) {
            RunId walk = runForAquietDay(runs, prefs, state);
            advice = walk == null ? null : adviseOnAquietDay(walk, state, given);
        }
        if (advice == null) {
            return null;
        }
        // The walkthrough with every run's standing and the panel's settings added.
        FarmingHouse house = RunSettings.house(prefs, state, given.getHouse());
        // Asked on the book the run is planned for, since spells are approaches to a fairy ring
        // too: Varrock on the standard book, Salve graveyard and the library on Arceuus.
        CapabilityResolver asked = given.resolverOn(Spellbook.valueOf(advice.getCarryFor()));
        // reached holds the labels of the patches each run's plan visits, from the schedule.
        return advice.toBuilder().upgrades(GoalPlanner.after(advice.getUpgrades(), state, given, runs, reached))
                .lookOnce(LookOnce.sentence(state, house)).runs(runs).runOrder(RUN_ORDER)
                .switchedOff(RunSettings.switchedOff(prefs)).runSettings(RunSettings.forRuns(prefs, state, given::patchAt, given.getCompost(),
                        given.quietPicks(state)))
                .runFirst(RunSettings.runFirst(prefs)).waitForEveryPatch(RunSettings.waitForEveryPatch(prefs))
                .travelGroups(RunSettings.travelGroups(prefs, state, given.getHouse())).travelSliders(RunSettings.travelSliders(prefs)).house(house)
                // Nothing the player uses reaches a ring, while the network itself is open to them.
                .fairyRingBlocked(asked.evaluate(FarmingCatalogue.toAfairyRing(), state, Map.of()) == CapabilityState.LACK
                        && asked.resolve(Capability.FAIRY_RINGS, state).getState() != CapabilityState.LACK).build();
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
        FarmingAdvice trip = walkTrip(List.of(pick), id.getDisplayName(), state, given, resolvers);
        return trip != null ? trip : adviseOn(pick.getRun(), state, given, pick.getPlanFor());
    }

    /** {@link RunId#DISPLAY_ORDER} as the ids the snapshot carries. */
    private static final List<String> RUN_ORDER = namesOf(RunId.DISPLAY_ORDER);

    /**
     * What to show when there is nothing to walk: the herb run, or else the first round of
     * patches offered, such as the fruit trees, ahead of the errands.
     *
     * <p>Herb, not whatever sorts first, because with nothing due the ranking means little.
     * Herb is the run a player most likely already does, unless the herb run waits for the
     * player's Farming level. A held herb run is still shown when nothing else is offered,
     * rather than nothing. Any other run held for the level is passed over.
     */
    private static RunId runForAquietDay(List<FarmingRunStatus> runs, FarmingPreferences prefs, PlayerState state) {
        RunId herb = statusOf(runs, RunId.HERB) != null ? RunId.HERB : null;
        if (herb != null && !RunScheduler.waitsForTheLevel(herb, prefs, state)) {
            return herb;
        }
        // A round of patches first: the contract and Hespori are single errands and make
        // a poor quiet-day walkthrough.
        List<RunId> others = runs.stream().map(run -> RunId.valueOf(run.getRunId()))
                .filter(id -> id != RunId.HERB && !RunScheduler.waitsForTheLevel(id, prefs, state)).collect(Collectors.toList());
        return others.stream().filter(id -> !ERRANDS.contains(id)).findFirst().orElse(others.isEmpty() ? herb : others.get(0));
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
     * @param planFor the spellbook to plan the routes on: the one the variant was chosen on,
     *                so the walkthrough and the runs list plan the same run on the same book
     *                even before the player swaps.
     */
    public static FarmingAdvice adviseOn(FarmingRun run, PlayerState state, FarmingInputs given, Spellbook planFor) {
        FarmingInputs inputs = given.seeing(state);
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
        // An unfinished trip counts as due. Planting the last herb takes the herb run
        // out of DUE, and a trip built on DUE alone would drop its woven-in stops
        // (Ortus Farm, the Monastery bushes) before the player reached them.
        List<RunVariants.Choice> due = runs.stream().filter(status -> RunStatus.DUE.name().equals(status.getStatus()) || status.isTripUnfinished())
                .map(status -> variantFor(RunId.valueOf(status.getRunId()), state, inputs, resolvers))
                .collect(Collectors.toList());
        return due.isEmpty() ? null : walkTrip(due, "Farm run", state, inputs, resolvers);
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
        // The contract's named seed, or the guild patch's pre-plant, leaves the stock before
        // anything draws, so no herb patch is offered it. Then the families that draw only
        // filler (the contract's reserved guild patch) draw last: filler takes carried seeds
        // first, and must not take the good seeds the player withdrew for the herb run.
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
        // The farmers' fees, claimed by the visited rows in the order they are written: the
        // order of the walk the packing list and the bag claim them in (Protection.over).
        Protection.Stock fees = new Protection.Stock(inputs, state);
        for (List<Integer> visit : trip.getVisits()) {
            RunPlanning.routeAroundClaims(visit, tripPlans, cropFor, claimed, claiming, state, reached, start);
            // When the player stands in the first arrival made (in the map region of a patch it
            // visits), its visits need no route to read and no teleport to pack, so the row
            // leads with its work.
            boolean here = mayStandHere && RunPlanning.standsIn(visit, tripPlans, state);
            if (here) {
                RunPlanning.standAt(visit, tripPlans);
            }
            StopPlan route = merged && !here ? StopRowWriter.routeForVisit(visit, tripPlans,
                    StopRowWriter.leadOf(visit, tripPlans), claiming, state, reached, mayStandHere, start) : null;
            FarmingStopAdvice row = new StopRowWriter(visit, tripPlans, cropFor, plantedIn, inputs, state, fees).advise(route);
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
                // The journey the row prints is the one the bag packs for. Each stop ranked its
                // own way here, so without this the packing list would count whichever stop
                // comes first, which may be a free route the row never shows. Each keeps its
                // own route as the one walked, for the bank that route passes.
                if (route != null) {
                    StopPlan lead = StopRowWriter.leadOf(visit, tripPlans);
                    tripPlans.set(tripPlans.indexOf(lead), route.withWalked(lead.getRoute()));
                    RunPlanning.standAt(visit.stream().filter(index -> tripPlans.get(index).getStop() != lead.getStop()).collect(Collectors.toList()),
                            tripPlans);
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
        //
        // The plans with every visit off the arrivals made turned into a skip. A visit under a
        // skipped lead, such as an allotment beside a herb patch with no seed, sends nobody to
        // its farm (StopRowWriter.isJourney), so the bag packs no teleport, seed or compost
        // for it.
        List<Integer> walk = made.stream().flatMap(List::stream).collect(Collectors.toList());
        List<StopPlan> plans = new ArrayList<>(tripPlans.size());
        for (int index = 0; index < tripPlans.size(); index++) {
            StopPlan plan = tripPlans.get(index);
            plans.add(plan.isVisit() && !walk.contains(index) ? StopPlan.skip(plan.getStop(), "",
                    FarmingSkipReason.NOT_WORTH_TRIP, plan.getReadyAtEpochSec()) : plan);
        }
        // One answer for the loadout and the bag simulation. The packing list names the
        // basket either way.
        CarryPlanner.BasketPlace basket = CarryPlanner.basketPlace(plans, cropFor, state, inputs);
        // The packing list first, in the order the stops are walked: the purse picks the trip's
        // runes as it pays, and the bank rows name the same ones.
        RunePurse purse = new RunePurse(state, resolver.runesToFetch());
        List<StopPlan> walked = StopPlan.pick(plans, walk);
        List<List<Crop>> walkedCrops = StopPlan.pick(cropFor, walk);
        List<Protection.AtStop> payments = Protection.over(walked, walkedCrops, inputs, state);
        List<FarmingCarryItem> carry = CarryPlanner.plan(walked, walkedCrops, state, resolver, inputs, purse);
        List<InventorySim.Demand> demands = InventoryDemands.forTrip(made, plans, cropFor, payments, inputs, state, resolver, purse);
        Set<InventorySim.Fixture> along = InventoryDemands.fixturesFor(state, resolver, walked, payments, inputs,
                basket == CarryPlanner.BasketPlace.BAG);
        InventorySim.Plan bag = InventorySim.plan(demands, along, 0);
        WithdrawalPlanner.Trip toPack = new WithdrawalPlanner.Trip(made, plans, cropFor, state, resolver, inputs, purse);
        // Whether a visited stop teleports by the Explorer's ring. The planner offers such a rung
        // only while the ring has a teleport left today, so this also says one is left.
        boolean byExplorersRing = plans.stream().filter(StopPlan::isVisit).flatMap(plan -> plan.getNeeds().stream())
                .anyMatch(need -> need.getTierFamily() == Capability.TierFamily.EXPLORERS_RING);
        List<SlotAdvice> loadout = LoadoutPlanner.plan(state, CarryPlanner.staffWielded(plans, state, resolver),
                byExplorersRing, basket == CarryPlanner.BasketPlace.BACK);
        // Partway round, the bank the starting row sends the player to. The one on the way in
        // to the next stop comes first, and a player who has landed there keeps it, from the
        // route they walked. Failing that, the bank whose booths share the player's map region.
        // Either is a bank ahead for the withdrawals too. Failing both the row is named, with
        // tiles, but is no bank ahead: for the bank the next stop's route was walked to, at
        // whatever distance, else the stop's own, else the own bank of the farm the player
        // stands at.
        //
        // With no bank ahead, the bag is the one the player left with and no bank is on
        // hand, so what it lacks for a later stop waits for the last bank before that stop,
        // and the trip is cut there.
        int fetchBy = 0;
        Bank near = bag.getFirstBank();
        Integer region = state.getRegionId();
        // The bank the player stands at, unless the bank on the way in is here too.
        // A farm that shares its region with a bank is not that bank: the Stronghold's fruit
        // tree is a long walk from the bank south of it.
        Bank atHand = made.isEmpty() || FarmingCatalogue.regionsAt(demands.get(0).getAt()).contains(region) ? null
                : Arrays.stream(Bank.values()).filter(bank -> bank.isIn(region)).findFirst().orElse(null);
        if (underway && !made.isEmpty() && (near == null || atHand != null && !near.isIn(region))) {
            near = atHand;
            if (near == null) {
                fetchBy = toPack.fetchBy();
                bag = InventorySim.plan(demands, along, fetchBy);
            } else {
                bag = new InventorySim.Plan(bag.getLegs(), near);
            }
            near = Stream.concat(Stream.of(near, demands.get(0).getBankPlace(), demands.get(0).getAt().getBankPlace()),
                            Arrays.stream(Arrival.values()).filter(at -> region != null && FarmingCatalogue.regionsAt(at).contains(region))
                                    .map(Arrival::getBankPlace))
                    .filter(Objects::nonNull).findFirst().orElse(null);
        }
        WithdrawalPlanner.Withdrawals withdrawals = WithdrawalPlanner.forBankStops(bag, toPack, underway, fetchBy);
        int fertileAsh = FertileSoil.inUse(inputs.getPreferences(), state, resolver.getBook())
                ? FertileSoil.castsFor(walked, walkedCrops, payments) * FertileSoil.ASH_PER_CAST : 0;
        // The rows get their card notes: the tools to leave with the leprechaun at the last
        // stop that uses each, and what the next stop needs that the bag lacks and the packing
        // list does not fetch.
        for (Map.Entry<Integer, List<FarmingCarryItem>> leave : LeprechaunPlanner.leaveAt(made,
                plans, cropFor, carry, underway, state).entrySet()) {
            int row = rowOf.get(leave.getKey());
            stops.set(row, stops.get(row).toBuilder().leprechaun(LeprechaunPlanner.sentence(leave.getValue())).build());
        }
        if (!made.isEmpty()) {
            List<StopPlan> here = StopPlan.pick(plans, made.get(0));
            String missing = MissingItems.at(here, StopPlan.pick(cropFor, made.get(0)), LeprechaunPlanner.hasLeprechaun(made.get(0), plans),
                    underway, near, state, resolver, inputs);
            if (!missing.isEmpty()) {
                int row = rowOf.get(0);
                stops.set(row, stops.get(row).toBuilder().warning(missing).build());
            }
        }
        return FarmingAdvice.builder().runName(runName).tripRuns(tripRuns).fertileAsh(fertileAsh)
                // A leg's ends index {@code made}, whose entries index {@code plans}.
                .stops(BankStopSplicer.withBankStops(stops, bag, rowOf, withdrawals, underway, near))
                .carryNow(underway ? List.of() : nowHalf(withdrawals.getFirstStretch(), carry)).underway(underway)
                .upgrades(LoadoutPlanner.upgrades(loadout)).carry(carry).herbNote(untickedHerbNote(state, inputs, plans))
                .respawnAction(respawnAction(respawnFor, state, resolver)).carryFor(planFor.name())
                .spellbookOpen(openBookOf(state).name()).build();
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
     * <p>An errand's own patch planted within one trip's span counts too (the contract's is
     * the guild herb patch), while any family still has an arrival to make. Only a planting
     * seen going in does, not a sighting: an anima plant passed at the guild bank is growing
     * whenever the player packs there. A guild herb patch planted alone just before another
     * run starts reads the same, which no clock can tell apart.
     *
     * <p>A Hespori seed going in does not count. The fight takes food and no farming kit, and
     * the player banks straight after it, so the trip is still to pack for.
     *
     * @param arrivals the arrivals that drew a row, as indices into {@code plans}
     * @param runFor the family each plan belongs to, index for index with {@code plans}
     */
    static boolean underway(List<List<Integer>> arrivals, List<StopPlan> plans, List<RunId> runFor, FarmingInputs inputs) {
        // Without a clock every sighting would read as moments ago.
        if (inputs.getNowEpochSec() <= 0) {
            return false;
        }
        Set<RunId> stillVisiting = arrivals.stream().flatMap(List::stream).filter(index -> plans.get(index).isVisit())
                .map(runFor::get).collect(Collectors.toSet());
        // An errand is one stop, so its family leaves the trip the moment it is worked and
        // takes its row along.
        return arrivals.stream().flatMap(List::stream)
                .anyMatch(index -> stillVisiting.contains(runFor.get(index)) && grewThisTrip(plans.get(index), inputs))
                || (!stillVisiting.isEmpty() && ERRANDS.stream().filter(id -> id != RunId.HESPORI).flatMap(id -> FarmingCatalogue.runsById().get(id).stream())
                        .flatMap(run -> run.getStops().stream()).flatMap(stop -> stop.getPatches().stream()).map(inputs::patchAt)
                        .anyMatch(seen -> seen != null && RunScheduler.seenThisTrip(seen.getPlantedAtEpochSec(), inputs.getNowEpochSec())));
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
                && strands(choice, RunVariants.best(List.of(choice.getRun()), state, openBook, swapTo, inputs, resolvers)))) {
            return due;
        }
        List<RunVariants.Choice> unswapped = new ArrayList<>(due.size());
        for (RunVariants.Choice choice : due) {
            RunVariants.Choice again = choice.getPlanFor() == openBook ? choice : RunVariants.best(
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
     * <p>Empty when no visit plants a herb patch the rotation fills: with no herb planting on
     * screen the seeds are not being passed over.
     */
    private static String untickedHerbNote(PlayerState state, FarmingInputs inputs, List<StopPlan> plans) {
        if (plans.stream().noneMatch(plan -> plan.isVisit() && plan.getStop().isPlanting() && !plan.getStop().isFixedCrop()
                && plan.getStop().patchType() == PatchType.HERB)) {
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
        List<FarmingRun> variants = FarmingCatalogue.runsById().get(id);
        Spellbook preview = inputs.getPreviewBook();
        if (preview != null) {
            for (FarmingRun run : variants) {
                if (run.getSpellbook() == preview) {
                    return new RunVariants.Choice(run, preview, 0, 0, List.of());
                }
            }
            // A book this run has no version of (Standard, for the herb run). The best
            // variant is still planned on the named book.
            return RunVariants.best(variants, state, preview, null, inputs, resolvers).withPlanFor(preview);
        }
        return RunVariants.best(variants, state, openBookOf(state), null, inputs, resolvers);
    }

    /** The book the player has open, as the vocabulary the teleport model speaks. */
    static Spellbook openBookOf(PlayerState state) {
        Integer book = state == null ? null : state.getVarbits().get(CapabilitySources.SPELLBOOK_VARBIT);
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
     * The respawn point worth setting before this run, or empty when there is nothing
     * useful to say.
     *
     * <p>Silent when the run has no respawn town, when the player already respawns there,
     * when they cannot select the town (its unlock is not definitely held), when they
     * cannot cast Respawn Teleport, or while the setting is unread.
     */
    private static String respawnAction(FarmingRun run, PlayerState state, CapabilityResolver resolver) {
        String wanted = run.getRespawnTown();
        String selected = CapabilitySources.selectedRespawnTown(state);
        // Respawn Teleport (Arceuus, 34 Magic) is the only thing a respawn point helps. A town
        // is suggested only on a definite yes; UNKNOWN (including a town with no unlock rule)
        // stays silent.
        if (wanted == null || selected == null || selected.equals(wanted)
                || resolver.resolve(Capability.RESPAWN_TELEPORT, state).getState() == CapabilityState.LACK
                || CapabilitySources.canSelectRespawn(wanted, state) != CapabilityState.HAVE) {
            return "";
        }
        return "Set your respawn point to " + wanted + " to shorten this run. It is " + selected + " now.";
    }
}
