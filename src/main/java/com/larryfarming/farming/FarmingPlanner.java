package com.larryfarming.farming;

import com.larryfarming.engine.StateEngine;
import com.larryfarming.engine.EngineListener;
import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.detection.*;
import com.larryfarming.farming.engine.*;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.*;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.gameval.ItemID;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;
import java.util.stream.LongStream;
import java.util.stream.Stream;

/**
 * Plans the farm runs for the account the {@link StateEngine} holds, and publishes the advice
 * the side panel and the advisor infobox draw.
 *
 * <p>Owns everything the plan needs beyond the engine's player state and patch tracker: the
 * crop settings, the day's spent teleports, the contract crop, what the house was seen to
 * hold and the previewed spellbook.
 *
 * <p>Listens to the engine, so the plan is rebuilt whenever the account's state changes, on
 * the same thread. Its own inputs only mark it dirty, and {@link #flushIfDirty()} rebuilds
 * once per tick. A rebuild that comes out equal to the last advice publishes nothing, so a
 * quiet tick leaves the panel alone.
 *
 * <p>Client thread only, apart from {@link #getAdvice()}, which reads a volatile field.
 */
@Slf4j
@RequiredArgsConstructor(access = AccessLevel.PRIVATE)
public class FarmingPlanner implements EngineListener {

    /** Builds the advice from the player state and planner inputs. */
    @FunctionalInterface
    interface Advisor {
        FarmingAdvice advise(PlayerState state, FarmingInputs inputs, long nowEpochSec);
    }

    /**
     * A run this close is not worth a dedicated wake-up rebuild; the next event will
     * surface it anyway.
     */
    private static final long WAKE_FLOOR_SECONDS = 5L;

    /** Ticks an unmatched payment line waits for the planting it paid for to show. */
    private static final int PAYMENT_WAIT_TICKS = 3;

    private final StateEngine engine;
    private final FarmingPlannerPersistence persistence;
    private final Advisor advisor;

    /**
     * Which crops the player is willing to have suggested, as ticked in the panel's settings.
     *
     * <p>Starts at the defaults, so a planner built before the plugin reads its config plans
     * the default runs. The value is swapped whole.
     */
    private volatile FarmingPreferences preferences = FarmingPreferences.defaults();

    /**
     * How many of today's rationed teleports the player has spent (Explorer's ring cabbage
     * patch, Ardougne cloak farm patch), so a route used up today is not offered again. See
     * {@link DailyTeleportLedger} for the counting rules.
     */
    final DailyTeleportLedger dailyTeleportLedger = new DailyTeleportLedger();

    /** The teleport spent on the way to the next stop, which that stop then reads as paid. */
    private final TravelWatch travelWatch = new TravelWatch();

    /** A seed going into the ground before the patch shows it, which holds the plan. */
    private final PlantingWatch plantingWatch = new PlantingWatch();
    /** The patches a farmer was seen paid for this session, with the planting each covers. */
    private final Map<PatchRef, Long> paid = new HashMap<>();
    /**
     * A payment line no owed patch matched yet, with its epoch second. Paying straight after
     * planting, the game sends the line in the tick that shows the planting, before the patch
     * update, so the line waits a few ticks for it.
     */
    private String unmatchedPayment;
    private long unmatchedPaymentAt;
    private int paymentWaitTicks;

    /** A book the player asked to see the farm run planned for, or null for their own. */
    private Spellbook spellbookPreview;

    /** The panel's optional banks are switched off, so no withdrawal is listed at one. */
    private boolean offeredBanksHidden;

    /**
     * What Larry asked for that has been in this account's bag this trip, and the bag's low
     * marks: state no setting holds.
     */
    @Getter
    private DepositPlanner.TripRecord tripRecord = DepositPlanner.TripRecord.EMPTY;

    /** What the contract asks for, or null while the contract slot is empty. */
    @Getter
    private Crop contractCrop;

    /** What the player's own house was last seen to hold. Saved on every change. */
    HouseSight house = HouseSight.unseen();

    /** The best compost step the account has reached, or null before one is saved. Saved on every change. */
    private Crop compostStep;

    /** Whether compost upkeep was last on, or null before it is decided. Saved on every change. */
    private Boolean compostUpkeep;

    /** What the bottomless bucket was last read holding, or null when never read. Saved on every change. */
    private BottomlessBucket.Reading bucketReading;

    /** Whether a compost threshold moved since the thermostat last decided, so it decides even mid-trip. */
    private boolean thresholdMoved;

    /**
     * The next second at which a farming run comes ready, or zero when none is waiting.
     * Set from each rebuild and consumed by {@link #flushIfDirty()}.
     */
    private long wakeAtEpochSec;

    /** An input changed since the last rebuild. */
    private boolean dirty;

    /**
     * The farm run as last planned, or null when there is nothing to plan for. Volatile: the
     * infobox reads it while rendering, so it is safe from any thread.
     */
    @Getter
    private volatile FarmingAdvice advice;

    /** Moves forward by one each time {@link #advice} changes, and never goes back. */
    @Getter
    private long adviceVersion;

    /**
     * A planner listening to {@code engine} and hiding the patches its settings switch off.
     * Attach before the engine's first load, so that load's rebuild is planned.
     */
    public static FarmingPlanner attachTo(StateEngine engine, FarmingPlannerPersistence persistence) {
        return attachTo(engine, persistence, FarmingAdviceBuilder::forPlayer);
    }

    static FarmingPlanner attachTo(StateEngine engine, FarmingPlannerPersistence persistence, Advisor advisor) {
        FarmingPlanner planner = new FarmingPlanner(engine, persistence, advisor);
        engine.setListener(planner);
        return planner;
    }

    // ---------------------------------------------------------------
    // Engine events
    // ---------------------------------------------------------------

    /**
     * The account is changing: forget everything held for the one that played last, then read
     * the next one's saved planner state.
     *
     * <p>Kept across logins: the crop settings (client settings), the advice version (the
     * panel needs it to only move forward), and the wiring.
     */
    @Override
    public void accountLoading() {
        dailyTeleportLedger.clear();
        travelWatch.clear();
        plantingWatch.clear();
        paid.clear();
        unmatchedPayment = null;
        // The book this account is not on; another account may be on it.
        spellbookPreview = null;
        tripRecord = DepositPlanner.TripRecord.EMPTY;
        wakeAtEpochSec = 0L;
        dirty = false;
        publish(null);

        // The last contract seen, so the panel can name the crop before its varbit is readable.
        contractCrop = persistence.loadFarmingContract();
        house = persistence.loadHouse();
        compostStep = persistence.loadCompostStep();
        compostUpkeep = persistence.loadCompostUpkeep();
        bucketReading = persistence.loadBottomlessBucket();
        persistence.loadDailyTeleportLedger(dailyTeleportLedger);
    }

    /**
     * Feeds a live varbit change into {@link #dailyTeleportLedger} when the game uses that
     * varbit to count spent teleports. The game's count replaces the ledger's, because it
     * stays right across time the plugin was not watching.
     */
    @Override
    public void varbitChanged(int varbitId, int value) {
        Capability capability = CapabilitySources.USES_SPENT_BY_VARBIT.get(varbitId);
        if (capability == null) {
            return;
        }
        dailyTeleportLedger.observeUsesSpent(capability, value, now());
        saveDailyTeleportLedger();
    }

    @Override
    public void stateChanged() {
        // A seed on its way into the ground: the plan on screen still counts it, and one
        // built now would send the player back to the bank for another.
        if (plantingWatch.holding()) {
            dirty = true;
            return;
        }
        rebuild(now());
    }

    // ---------------------------------------------------------------
    // Inputs
    // ---------------------------------------------------------------

    /**
     * Take the player's crop settings and plan against them.
     *
     * <p>A no-op when nothing changed, so unrelated settings in the config group do not cost
     * a re-plan. A new compost threshold keeps the thermostat's last decision while the
     * stock is inside the new pair, and decides at once, even mid-trip, outside it.
     */
    public void setPreferences(FarmingPreferences preferences) {
        FarmingPreferences wanted = preferences != null ? preferences : FarmingPreferences.defaults();
        if (wanted.equals(this.preferences)) {
            return;
        }
        thresholdMoved |= wanted.makeCompostBelow() != this.preferences.makeCompostBelow()
                || wanted.stopCompostAt() != this.preferences.stopCompostAt();
        this.preferences = wanted;
        dirty = true;
    }

    /**
     * The player has compost enough for now. The thermostat switches off and saves at once,
     * even mid-trip, and switches back on once the stock falls below "Restock below".
     */
    public void stopCompost() {
        if (!Boolean.FALSE.equals(compostUpkeep)) {
            compostUpkeep = false;
            persistence.saveCompostUpkeep(false);
            dirty = true;
        }
    }

    /**
     * Plan the farm run's teleports for a book the player is not on, because they asked
     * to see it. Null goes back to following the open book.
     *
     * <p>Not persisted, and cleared when the player swaps books.
     */
    public void setSpellbookPreview(Spellbook spellbook) {
        if (spellbookPreview == spellbook) {
            return;
        }
        spellbookPreview = spellbook;
        dirty = true;
    }

    /**
     * Whether the panel draws the banks the route only passes. A bank the player never sees
     * cannot hold a withdrawal, so the switch changes the plan, not just the drawing.
     */
    public void setOfferedBanksShown(boolean shown) {
        if (offeredBanksHidden == !shown) {
            return;
        }
        offeredBanksHidden = !shown;
        dirty = true;
    }

    /**
     * The crop the current farming contract asks for, decoded by the plugin from varbit 7963.
     * Saved on change, so a logout doesn't lose the name.
     *
     * <p>The scheduler needs it to know which guild patch holds the contract. Without it,
     * the guild reports ready whenever anything in it is.
     */
    public void setContractCrop(Crop crop) {
        if (contractCrop == crop) {
            return;
        }
        contractCrop = crop;
        persistence.saveFarmingContract(crop);
        dirty = true;
    }

    /**
     * One complete scan of the player's own house: everything a house feature was found
     * for while it loaded. Replaces the last scan, so furniture taken down reads absent.
     */
    public void houseScanned(Set<HouseFeature> found, long nowEpochSec) {
        observeHouse(house.scanned(found, nowEpochSec));
    }

    /**
     * The Portal Nexus read in full on its teleport menu or configure screen, in the player's
     * own house.
     * Replaces the attunement, so a destination since removed reads absent.
     */
    public void nexusRead(Set<Integer> destinations, long nowEpochSec) {
        observeHouse(house.nexusRead(destinations, nowEpochSec));
    }

    /**
     * Nexus destinations proven attuned by a slot read anywhere else. Only adds, since a
     * slot reading zero there may not have been sent yet.
     */
    public void nexusAttuned(Collection<Integer> destinations) {
        HouseSight next = house.attuning(destinations);
        if (next != house) {
            observeHouse(next);
        }
    }

    /** The bottomless bucket said what it holds, on a check or a fill. Replaces the last reading. */
    public void bottomlessBucketRead(BottomlessBucket.Reading reading) {
        dirty |= takeBucket(reading);
    }

    /**
     * Takes and saves a new bucket reading. Marks nothing dirty: the stock count calls it
     * from inside a rebuild.
     *
     * @return whether it differs from the last reading
     */
    private boolean takeBucket(BottomlessBucket.Reading reading) {
        if (reading.equals(bucketReading)) {
            return false;
        }
        bucketReading = reading;
        persistence.saveBottomlessBucket(reading);
        return true;
    }

    /**
     * Counts the compost stock and moves what it decides into the saved state.
     *
     * <p>A bucket stored at the leprechaun gives its reading exactly, so it replaces the last
     * one. While the trip is underway the thermostat keeps its saved state, so a stock that
     * crosses a threshold mid-trip does not add or drop bins, unless the player moved one.
     */
    private CompostStock compostStock(PlayerState state) {
        BottomlessBucket.Reading stored = BottomlessBucket.stored(state);
        if (stored != null) {
            takeBucket(stored);
        }
        CompostStock stock = CompostStock.of(state, compostStep, compostUpkeep, bucketReading, preferences);
        if (stock.getStep() != compostStep) {
            compostStep = stock.getStep();
            persistence.saveCompostStep(compostStep);
        }
        if (compostUpkeep != null && advice != null && advice.isUnderway() && !thresholdMoved) {
            return stock.withOn(compostUpkeep);
        }
        thresholdMoved = false;
        if (stock.isDecided() && !Boolean.valueOf(stock.isOn()).equals(compostUpkeep)) {
            log.debug("Compost upkeep {} at {} uses", stock.isOn() ? "on" : "off", stock.getUses());
            compostUpkeep = stock.isOn();
            persistence.saveCompostUpkeep(compostUpkeep);
        }
        return stock;
    }

    /** Takes and saves a new sight of the house, and re-plans against it. */
    private void observeHouse(HouseSight next) {
        house = next;
        persistence.saveHouse(next);
        dirty = true;
    }

    /**
     * Primes {@link #dailyTeleportLedger} from whatever the login scan already found in the
     * player state's varbits. The scan writes straight into the state, bypassing the engine's
     * varbit events, so this stands in for them. Safe to call every login:
     * {@link DailyTeleportLedger#observeUsesSpent} treats an unchanged value as a no-op.
     */
    public void primeDailyTeleportLedgerFromLogin() {
        PlayerState state = engine.getPlayerState();
        if (state == null) {
            return;
        }
        long nowSec = now();
        for (Map.Entry<Integer, Capability> entry : CapabilitySources.USES_SPENT_BY_VARBIT.entrySet()) {
            Integer value = state.getVarbits().get(entry.getKey());
            if (value != null) {
                dailyTeleportLedger.observeUsesSpent(entry.getValue(), value, nowSec);
            }
        }
        saveDailyTeleportLedger();
    }

    /**
     * Charges one Ardougne farm teleport against the cloak the player actually holds.
     *
     * <p>The counterpart to {@link #varbitChanged} for the rationed route with no
     * readable game counter. Called when {@link ArdougneFarmTeleportWatch} has seen a click
     * land, not when it was made.
     *
     * <p>The tier comes from the diary, because the allowance belongs to the cloak the player
     * owns. A cloak 4 has no daily limit; {@link DailyTeleportLedger#recordUse} treats it as
     * a no-op.
     */
    public void recordArdougneFarmTeleport() {
        PlayerState state = engine.getPlayerState();
        Capability held = state == null ? null
                : DiaryRewards.bestEarnedTier(Capability.TierFamily.ARDOUGNE_CLOAK, state.getVarbits());
        if (held == null) {
            return;
        }
        dailyTeleportLedger.recordUse(held, now());
        log.debug("Ardougne cloak farm teleport charged against {}", held);
        saveDailyTeleportLedger();
    }

    /** Saves the ledger after a change, and re-plans against it. */
    private void saveDailyTeleportLedger() {
        persistence.saveDailyTeleportLedger(dailyTeleportLedger.exportDay(), dailyTeleportLedger.exportForPersist());
        dirty = true;
    }

    // ---------------------------------------------------------------
    // Planning
    // ---------------------------------------------------------------

    /**
     * Re-plan if an input changed since the last rebuild, or a run came due. Call once per
     * game tick, after the engine's own flush.
     */
    public void flushIfDirty() {
        flushIfDirty(now());
    }

    /** The epoch second now, from the wall clock. */
    private static long now() {
        return Instant.now().getEpochSecond();
    }

    /**
     * A game chat line, which may say a farmer was paid. The line names the fee, not the
     * patch, so the patch is the one owed here whose fee it matches. A payment line that
     * matches nothing yet waits a few ticks for its planting to show; a second such line in
     * that wait replaces the first, as two payments are dialogues several ticks apart.
     */
    public void chatSeen(String message, long nowEpochSec) {
        if (Protection.isPayment(message) && !paymentMatched(message, nowEpochSec)) {
            unmatchedPayment = message;
            unmatchedPaymentAt = nowEpochSec;
            paymentWaitTicks = PAYMENT_WAIT_TICKS;
        }
    }

    /** Marks the patch a payment line paid for, and says whether there was one. */
    private boolean paymentMatched(String message, long nowEpochSec) {
        PlayerState state = engine.getPlayerState();
        PatchRef patch = state == null ? null : Protection.paidFor(message, () -> inputs(nowEpochSec), state);
        if (patch == null) {
            return false;
        }
        FarmingWorldMap.PatchDef def = patch.resolve();
        paid.put(patch, engine.getFarmingTracker().predict(def, nowEpochSec).getPlantedAtEpochSec());
        dirty = true;
        log.debug("Farmer paid to protect {}", def.displayName());
        return true;
    }

    /**
     * One tick of the teleport watch. Call once per game tick, before the engine's flush, so
     * a plan built this tick already knows the teleport is paid.
     */
    public void watchTravel() {
        PlayerState state = engine.getPlayerState();
        FarmingStopAdvice heading = visits(advice).findFirst().orElse(null);
        Set<Integer> patchRegions = heading == null ? Set.of() : FarmingCatalogue.regionsAt(Arrival.valueOf(heading.getArrival()));
        int coinsAsked = advice == null || advice.getCarry() == null ? 0 : advice.getCarry().stream()
                .filter(line -> line.getItemId() == ItemID.COINS).mapToInt(FarmingCarryItem::getQuantity).sum();
        if (state == null || !travelWatch.tick(state, nameOf(heading), landingOf(heading), patchRegions, coinsAsked)) {
            return;
        }
        dirty = true;
        TravelTaken taken = travelWatch.taken();
        if (taken.isNone()) {
            log.debug("Travel no longer paid for: the stop it was spent for is done");
        } else {
            log.debug("Travel paid on the way: {} (teleport for {})", taken, travelWatch.takenFor());
        }
    }

    /**
     * One tick of the planting watch. Call once per game tick, before the engine's flush, so
     * the rebuild that flush asks for waits while a seed is going in, and a payment line
     * that came before its planting showed is matched once it has.
     */
    public void watchPlanting() {
        PlayerState state = engine.getPlayerState();
        if (state == null) {
            return;
        }
        if (unmatchedPayment != null) {
            boolean matched = paymentMatched(unmatchedPayment, unmatchedPaymentAt);
            if (matched || --paymentWaitTicks == 0) {
                unmatchedPayment = null;
            }
        }
        boolean was = plantingWatch.holding();
        if (plantingWatch.tick(state, engine.getFarmingTracker().getChanges())) {
            // The flush after this rebuilds; dirty already says so.
            log.debug("A planting showed or its hold ran out; planning again");
        } else if (!was && plantingWatch.holding()) {
            log.debug("A seed left the bag; holding the plan until the patch shows it");
        }
    }

    /** What the travel watch knows a stop by: its arrival, since Falador's farm and park patches share a name. */
    private static String nameOf(FarmingStopAdvice stop) {
        return stop == null ? null : stop.getArrival();
    }

    private static Destination landingOf(FarmingStopAdvice stop) {
        return stop == null || stop.getLanding() == null ? null : Destination.valueOf(stop.getLanding());
    }

    /** The patch stops this advice sends the player to, in its order. The first is the stop they head for next. */
    private static Stream<FarmingStopAdvice> visits(FarmingAdvice advice) {
        return advice == null || advice.getStops() == null ? Stream.empty() : advice.getStops().stream()
                .filter(stop -> stop.getKind() == FarmingStopAdvice.Kind.PATCH && stop.getOutcome() == FarmingStopAdvice.Outcome.VISIT);
    }

    /** {@link #flushIfDirty()} against a stated second rather than the clock. */
    void flushIfDirty(long nowEpochSec) {
        dirty |= dueForWake(nowEpochSec);
        if (dirty && !plantingWatch.holding()) {
            rebuild(nowEpochSec);
        }
    }

    /**
     * Whether a farming run has come due purely with the passage of time.
     *
     * <p>Nothing in the game announces a crop finishing, so without this the advisor would
     * learn a run is ready only when some unrelated event next fires.
     *
     * <p>Looks ahead rather than polling: the soonest ready time the scheduler computed is
     * the only future second at which the answer can change. This costs one comparison per
     * tick.
     */
    boolean dueForWake(long nowEpochSec) {
        if (wakeAtEpochSec <= 0 || nowEpochSec < wakeAtEpochSec) {
            return false;
        }
        // Cleared as it fires; the rebuild it triggers arms the next one.
        wakeAtEpochSec = 0L;
        return true;
    }

    /**
     * Plan against the engine's player state as it stands, and publish the result if it
     * differs from the last. With no player state there is nothing to plan, and the last
     * advice stands, as the engine keeps its last snapshot.
     */
    private void rebuild(long nowEpochSec) {
        dirty = false;
        PlayerState state = engine.getPlayerState();
        if (state == null) {
            return;
        }
        // Up to three plans below read the same state, so they share what they count.
        FarmingAdvice next = state.recalling(() -> plan(state, nowEpochSec));
        armWake(next, nowEpochSec);
        publish(next);
    }

    /** The advice to publish, planned again when the heading stop or the packed set moves. */
    private FarmingAdvice plan(PlayerState state, long nowEpochSec) {
        // The clock enters the farming layer here and nowhere below it. Everything under
        // the scheduler takes the epoch second as an argument.
        CompostStock compost = compostStock(state);
        FarmingInputs inputs = inputs(nowEpochSec).withCompost(compost);
        FarmingAdvice next = advisor.advise(state, inputs, nowEpochSec);
        // The watch judged its teleport against the stop on screen. A plan that moves on to
        // another stop is judged again now, so the new stop never shows the old one's
        // teleport as paid. This runs before the trip record, which reads the final plan.
        FarmingStopAdvice heading = visits(next).findFirst().orElse(null);
        if (travelWatch.retarget(state, nameOf(heading), landingOf(heading))) {
            log.debug("Teleport no longer paid for: the next stop is {}", nameOf(heading));
            inputs = inputs(nowEpochSec).withCompost(compost);
            next = advisor.advise(state, inputs, nowEpochSec);
        }
        // The trip record reads the advice it feeds. A changed packed set plans once more
        // before publishing, so the next bank's deposits see it at once. One more is enough:
        // the deposits feed no list the record reads.
        DepositPlanner.TripRecord record = DepositPlanner.record(state, next, tripRecord);
        boolean replan = !record.getPacked().equals(tripRecord.getPacked());
        tripRecord = record;
        return replan ? advisor.advise(state, inputs.withPackedThisTrip(record.getPacked()), nowEpochSec) : next;
    }

    /** Every field of the advice is drawn, so it compares whole. */
    private void publish(FarmingAdvice next) {
        if (Objects.equals(advice, next)) {
            return;
        }
        advice = next;
        adviceVersion++;
    }

    /**
     * What the farm run is planned against beyond the player state: the previewed book, the
     * contract, preferences, the patches' and the house's last-seen contents, what this trip
     * has packed and spent, and the stop the plan on screen heads for.
     *
     * <p>The patch lookup reads through to the tracker, so a run planned mid-tick sees the
     * same patches the timers do.
     */
    private FarmingInputs inputs(long nowSec) {
        FarmingTracker tracker = engine.getFarmingTracker();
        return FarmingInputs.of(spellbookPreview, patch -> {
                    FarmingWorldMap.PatchDef def = patch.resolve();
                    return def != null ? tracker.predict(def, nowSec) : null;
                },
                dailyTeleportLedger,
                nowSec)
                .withContractCrop(contractCrop)
                .withPreferences(preferences)
                .withHouse(house)
                .withOfferedBanksHidden(offeredBanksHidden)
                .withPackedThisTrip(tripRecord.getPacked())
                .withTravelTaken(travelWatch.taken())
                .withTripStartedAt(tracker.tripStartedAt(nowSec))
                .withPaid(paid)
                .withAhead(visits(advice).map(FarmingStopAdvice::getArrival).collect(Collectors.toList()));
    }

    /**
     * When to look at the farming runs again, from the advice just built: the soonest
     * moment any waiting run comes ready or a teleport comes off its cooldown, which may
     * open a shorter route, or zero when nothing is waiting on a clock.
     */
    void armWake(FarmingAdvice built, long nowEpochSec) {
        PlayerState state = engine.getPlayerState();
        LongStream cooldowns = state == null ? LongStream.empty()
                : Arrays.stream(Capability.values()).mapToLong(capability -> CapabilitySources.cooldownEndsAt(capability, state));
        LongStream runs = built == null || built.getRuns() == null ? LongStream.empty()
                : built.getRuns().stream().mapToLong(FarmingRunStatus::getReadyAtEpochSec);
        // Skip anything all but arrived. A patch whose estimate has been overtaken keeps
        // reporting itself due imminently, and waking on it would rebuild every second.
        wakeAtEpochSec = LongStream.concat(cooldowns, runs).filter(at -> at > nowEpochSec + WAKE_FLOOR_SECONDS).min().orElse(0L);
    }
}
