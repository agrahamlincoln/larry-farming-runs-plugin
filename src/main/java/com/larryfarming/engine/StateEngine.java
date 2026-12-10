package com.larryfarming.engine;

import com.larryfarming.engine.farming.*;
import com.larryfarming.model.*;
import com.larryfarming.persistence.StatePersistence;
import lombok.Getter;
import lombok.RequiredArgsConstructor;
import lombok.Setter;
import lombok.extern.slf4j.Slf4j;

import java.time.Instant;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Holds the logged-in account's state: the {@link PlayerState} read from game events, and
 * the {@link FarmingTracker} fed by patch scans.
 *
 * <p>Events change the state and mark it dirty. {@link #flushIfDirty()} runs once per game
 * tick and tells the {@link EngineListener} once, so a tick's events share one re-plan.
 *
 * <p>Client thread only.
 */
@Slf4j
@RequiredArgsConstructor
public class StateEngine {

    private final StatePersistence persistence;

    @Getter
    private final FarmingTracker farmingTracker = new FarmingTracker();

    /** The logged-in account's state, or null before the first login of the session. */
    @Getter
    private PlayerState playerState;

    /**
     * Hears account loads, varbit changes and flushes; null when nothing listens. The one
     * listener is set before the first load.
     */
    @Setter
    private EngineListener listener;

    /** An event changed the state since the last flush. */
    private boolean dirty;

    /**
     * Load the current RS profile's saved state, replacing whatever the engine held.
     *
     * <p>Runs at every login, not once per client run. The engine outlives a logout, so the
     * account logging in may not be the one that left.
     */
    public void loadPersistedState() {
        // Forget everything held for the account that played last. Kept: the listener, which
        // clears its own per-account state in accountLoading.
        playerState = null;
        dirty = false;
        farmingTracker.clear();
        // Straight after the clear, so a listener's own per-account state is swapped at the
        // same moment as the engine's and is loaded before the announcement at the end.
        if (listener != null) {
            listener.accountLoading();
        }

        playerState = persistence.loadPlayerState();

        int[] farmTickOffset = persistence.loadFarmingTickOffset();
        farmingTracker.loadPersisted(persistence.loadFarmingPatches(), farmTickOffset[0], farmTickOffset[1],
                farmTickOffset[2]);
        long[] trip = persistence.loadFarmingTrip();
        farmingTracker.loadTrip(trip[0], trip[1]);

        announce();
    }

    // ---------------------------------------------------------------
    // Events, from the plugin's subscribers
    // ---------------------------------------------------------------

    /**
     * The account as the client reports it at login: every skill, and what the player is
     * carrying and wearing. Creates the state on a first login. The plugin writes every
     * quest's state straight after. A skill this plugin does not know is skipped.
     */
    public void onLogin(Map<String, SkillState> skills, List<ItemStack> inventory, Map<EquipmentSlot, ItemStack> equipment) {
        if (playerState == null) {
            playerState = new PlayerState();
        }
        skills.forEach((name, skillState) -> {
            Skill skill = Skill.fromString(name);
            if (skill != null) {
                playerState.getSkills().put(skill, skillState);
            }
        });
        playerState.setInventory(inventory);
        EventApplier.applyEquipmentChanged(playerState, equipment);
        afterEvent();
    }

    /**
     * A skill gained experience. Only a new level is news to the plan: experience moves on
     * almost every tick in combat or while skilling, and each plan costs the client thread.
     * The experience is saved now, and a goal's figure for it catches up at the next plan.
     */
    public void onStatChanged(String skillName, long xp, int level) {
        Skill skill = Skill.fromString(skillName);
        if (playerState == null || skill == null) return;
        SkillState held = playerState.getSkills().put(skill, new SkillState(level, xp));
        persistence.markDirty();
        dirty |= held == null || held.getLevel() != level;
    }

    /** Applies a change to the player state, if an account is loaded. */
    private void change(Runnable apply) {
        if (playerState == null) return;
        apply.run();
        afterEvent();
    }

    public void onInventoryChanged(List<ItemStack> items) {
        change(() -> playerState.setInventory(items));
    }

    public void onBankChanged(List<ItemStack> items) {
        change(() -> {
            playerState.setBank(items);
            playerState.setBankLastSeen(Instant.now());
        });
    }

    /**
     * Replaces the tracked seed vault contents. Reported only when the player opens the
     * vault, so like the bank it is a snapshot of the last look, not a live figure.
     */
    public void onSeedVaultChanged(List<ItemStack> items) {
        change(() -> {
            playerState.setSeedVault(items);
            playerState.setSeedVaultLastSeen(Instant.now());
        });
    }

    public void onSeedBoxChanged(List<ItemStack> items) {
        change(() -> {
            // The tally before a listing replaces it shows what drifted, and so which
            // movement went unread.
            log.debug("Seed box listed {}; the tally said {}", tally(items), tally(playerState.getSeedBox()));
            EventApplier.applySeedBoxChanged(playerState, items);
        });
    }

    /** Records seeds the player has put in their seed box. */
    public void onSeedBoxStored(ItemStack stored) {
        change(() -> {
            EventApplier.applySeedBoxStored(playerState, stored);
            log.debug("Seed box stored {} x {}; tally now {}", stored.getQuantity(), stored.getName(), tally(playerState.getSeedBox()));
        });
    }

    /** "3 x Guam seed, 1 x Whiteberry seed", for the seed box debug lines. */
    private static String tally(List<ItemStack> box) {
        return box.isEmpty() ? "nothing"
                : box.stream().map(stack -> stack.getQuantity() + " x " + stack.getName()).collect(Collectors.joining(", "));
    }

    /**
     * Records seeds leaving the seed box, emptied into the bag or planted out of it.
     *
     * @param itemName as the game named it; a name the box is not holding is ignored
     * @param quantity how many left, as a positive number
     */
    public void onSeedBoxTaken(String itemName, int quantity) {
        change(() -> {
            EventApplier.applySeedBoxTaken(playerState, itemName, quantity);
            log.debug("Seed box gave up {} x {}; tally now {}", quantity, itemName, tally(playerState.getSeedBox()));
        });
    }

    /** The rune pouch contents (rune item ID → quantity), read from the pouch varbits. */
    public void onRunePouchChanged(Map<Integer, Integer> contents) {
        change(() -> playerState.setRunePouch(contents));
    }

    /** Called when items leave the inventory while a deposit box is open. */
    public void onDepositInferred(List<ItemStack> depositedItems) {
        change(() -> EventApplier.applyDepositInference(playerState, depositedItems));
    }

    public void onEquipmentChanged(Map<EquipmentSlot, ItemStack> equipment) {
        change(() -> EventApplier.applyEquipmentChanged(playerState, equipment));
    }

    /**
     * A quest started or finished, or a tracked quest's stage counter moved.
     *
     * @param status the quest's state now, or null when only the stage is reported
     * @param stage  the stage counter, or null for a quest whose stage is not read
     */
    public void onQuestProgress(String questName, QuestStatus status, Integer stage) {
        change(() -> EventApplier.applyQuestProgress(playerState, questName, status, stage));
    }

    public void onRegionChanged(int newRegionId) {
        change(() -> playerState.setRegionId(newRegionId));
    }

    /** A varbit took a new value. An unchanged value is a no-op. */
    public void onVarbitValueChanged(int varbitId, int value) {
        if (playerState == null) return;
        Integer prev = playerState.getVarbits().get(varbitId);
        if (prev != null && prev == value) return;
        playerState.getVarbits().put(varbitId, value);
        if (listener != null) {
            listener.varbitChanged(varbitId, value);
        }
        afterEvent();
    }

    /** A varp the planner reads whole, such as a teleport cooldown's last use. */
    public void onVarpValueChanged(int varpId, int value) {
        change(() -> playerState.getVarps().put(varpId, value));
    }

    /**
     * Fold live patch varbit values for one farming region into the tracker. Called per
     * game tick while the player stands in a tracked region, because the transmit varbits
     * are valid only near the patches. Persists immediately on change so offline growth
     * survives a crash.
     *
     * <p>Marks nothing dirty: the plan reads the tracker through at its next rebuild.
     */
    public void updateFarming(FarmingWorldMap.RegionDef region, Map<Integer, Integer> varbitValues,
                              boolean allowOffsetLearning, long nowEpochSec) {
        if (farmingTracker.observeRegion(region, varbitValues, allowOffsetLearning, nowEpochSec)) {
            persistence.saveFarmingPatches(farmingTracker.exportForPersist());
            persistence.saveFarmingTrip(farmingTracker.getTripStartEpochSec(), farmingTracker.getTripLastEpochSec());
        }
        if (farmingTracker.consumeOffsetDirty()) {
            persistence.saveFarmingTickOffset(farmingTracker.getTickOffsetSeconds(), farmingTracker.getTickOffsetPrecisionMins(),
                    farmingTracker.getTickOffsetResolutionSeconds());
        }
    }

    // ---------------------------------------------------------------
    // Flushing and saving
    // ---------------------------------------------------------------

    /**
     * Mark the state changed after a bulk write straight into the player state, such as the
     * login varbit scan.
     */
    public void triggerResolve() {
        afterEvent();
    }

    /**
     * Ask for a re-plan at the next flush without changing the state: a game var moved that
     * the plan does not read. The plan's "ready in" lines are worked out when it is built, so
     * re-planning as the game moves keeps them current.
     */
    public void markStale() {
        dirty = true;
    }

    /** Tell the listener once if any event changed the state since the last flush. */
    public void flushIfDirty() {
        if (dirty) {
            announce();
        }
    }

    /** Save the player state if it changed and the debounce allows. Call once per tick. */
    public void tickSave() {
        persistence.saveIfNeeded(playerState);
    }

    /** Save the player state now. Call at logout and shutdown. */
    public void forceSave() {
        persistence.forceSave(playerState);
        // A sighting of unchanged patches moves the trip on without a save, so a hop would
        // otherwise read back a trip up to five minutes stale.
        if (playerState != null) {
            persistence.saveFarmingTrip(farmingTracker.getTripStartEpochSec(), farmingTracker.getTripLastEpochSec());
        }
    }

    private void afterEvent() {
        persistence.markDirty();
        dirty = true;
    }

    private void announce() {
        dirty = false;
        if (listener != null) {
            listener.stateChanged();
        }
    }
}
