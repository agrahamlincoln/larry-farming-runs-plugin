package com.larryfarming;

import com.google.gson.Gson;
import com.google.inject.Provides;
import com.larryfarming.engine.*;
import com.larryfarming.engine.farming.*;
import com.larryfarming.farming.FarmingPlanner;
import com.larryfarming.farming.FarmingPlannerPersistence;
import com.larryfarming.farming.catalogue.CropData;
import com.larryfarming.farming.detection.*;
import com.larryfarming.farming.model.FarmingPreferences;
import com.larryfarming.farming.model.Spellbook;
import com.larryfarming.model.*;
import com.larryfarming.overlay.BankView;
import com.larryfarming.overlay.FarmingAdvisorInfoBox;
import com.larryfarming.overlay.ShortestPathHandoff;
import com.larryfarming.panel.*;
import com.larryfarming.persistence.ConfigStore;
import com.larryfarming.persistence.StatePersistence;
import com.larryfarming.snapshot.FarmingAdvice;
import com.larryfarming.snapshot.FarmingRunStatus;
import java.time.*;
import java.util.*;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.IntConsumer;
import java.util.function.IntUnaryOperator;
import java.util.regex.Pattern;
import java.util.stream.Collectors;
import java.util.stream.Stream;
import javax.inject.Inject;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.*;
import net.runelite.api.Skill;
import net.runelite.api.coords.WorldPoint;
import net.runelite.api.events.*;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.InventoryID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.*;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.eventbus.Subscribe;
import net.runelite.client.events.*;
import net.runelite.client.game.ItemManager;
import net.runelite.client.game.SpriteManager;
import net.runelite.client.plugins.Plugin;
import net.runelite.client.plugins.PluginDependency;
import net.runelite.client.plugins.PluginDescriptor;
import net.runelite.client.plugins.banktags.BankTagsPlugin;
import net.runelite.client.ui.ClientToolbar;
import net.runelite.client.ui.NavigationButton;
import net.runelite.client.ui.overlay.OverlayMenuEntry;
import net.runelite.client.ui.overlay.infobox.InfoBoxManager;
import net.runelite.client.util.*;

@Slf4j
@PluginDescriptor(
	name = "Larry: Farming Runs",
	description = "Larry plans the route. You plant the patches. He learns your teleports and unlocks as you play, so there's nothing to set up.",
	tags = {"farming", "farm run", "herb run", "tree run", "fruit tree", "hardwood", "seaweed",
		"hespori", "allotment", "contract", "compost", "seeds", "spirit tree", "teleport", "route",
		"patches", "timers", "ironman", "leprechaun", "planner", "helper"},
	// The Plugin Hub's name for Larry; the client keeps his data directory under it.
	internalName = "larry-farming-runs"
)
@PluginDependency(BankTagsPlugin.class)
public class LarryPlugin extends Plugin
{
	private static final EquipmentSlot[] EQUIPMENT_SLOTS = EquipmentSlot.values();
	/** Each of {@link #EQUIPMENT_SLOTS}' index in the worn container; the names match. */
	private static final int[] EQUIPMENT_SLOT_INDICES = Arrays.stream(EQUIPMENT_SLOTS)
		.mapToInt(slot -> EquipmentInventorySlot.valueOf(slot.name()).getSlotIdx()).toArray();

	/** Matches RuneLite widget colour/formatting tags. */
	private static final Pattern WIDGET_TAG = Pattern.compile("<[^>]+>");

	/**
	 * Varbits stored in the player state, because the planner reads them. Every other varbit
	 * change only asks for a re-plan.
	 */
	private static final Set<Integer> WATCHED_VARBITS = Stream.of(ItemCounts.LEPRECHAUN_STORAGE_VARBIT_IDS.stream(),
		BottomlessBucket.STORED_VARBITS.stream(), Arrays.stream(CapabilitySources.LOGIN_SCAN_VARBIT_IDS).boxed())
		.flatMap(ids -> ids).collect(Collectors.toUnmodifiableSet());

	/** The varps holding a teleport cooldown's last use. */
	private static final Set<Integer> COOLDOWN_VARPS = CapabilitySources.cooldownVarps();

	/** Seed pack: fallback advisor icon. */
	private static final int ADVISOR_FALLBACK_ICON_ITEM_ID = 22993;

	/** Login ticks to wait for the local player's name before reading the account anyway. */
	private static final int LOGIN_READY_MAX_TICKS = 10;
	/** Loads tried per login before tracking pauses for the session; see sendLoginSnapshot. */
	private static final int LOGIN_LOAD_ATTEMPTS = 3;

	@Inject
	private Client client;

	@Inject
	private ClientThread clientThread;

	@Inject
	private LarryConfig config;

	@Inject
	private ItemManager itemManager;

	@Inject
	private SpriteManager spriteManager;

	@Inject
	private ConfigManager configManager;

	@Inject
	private Gson gson;

	@Inject
	private InfoBoxManager infoBoxManager;

	@Inject
	private ClientToolbar clientToolbar;

	@Inject
	private BankView bankView;

	@Inject
	private ShortestPathHandoff shortestPath;

	private LarryPanel panel;
	private NavigationButton navButton;

	/**
	 * Volatile: written in {@code startUp} and {@code shutDown}, and read from the client
	 * thread and the config listener. An unsafely published engine can be seen
	 * half-constructed.
	 */
	private volatile StateEngine engine;

	/** Plans the farm runs over {@link #engine}'s account. Volatile for the same reason. */
	private volatile FarmingPlanner planner;

	private final int[] previousXp = new int[Skill.values().length];

	// Container snapshots for change detection
	private Item[] previousInventory;
	private int[] previousEquipmentIds;
	private int previousBankHash;
	private int previousSeedVaultHash;

	/**
	 * Item ids by lower-case name, for every item seen in a container this session.
	 *
	 * <p>Exists for the seed box, whose chat lines ("Stored 6 x Avantoe seed in your seed
	 * box") carry no id. Seeds being boxed were in the bag or bank moments earlier, so this
	 * has seen them by the time the line arrives.
	 *
	 * <p>Keys are canonical names, so a noted stack resolves to its unnoted item. Bank
	 * placeholders are excluded: they carry the real item's name against their own id, which
	 * the player owns none of. Not persisted.
	 */
	private final Map<String, Integer> itemIdsByName = new HashMap<>();

	/**
	 * The Check listing being read right now, or null when none is open.
	 *
	 * <p>A listing arrives as one chat message per seed with no closing line. It ends at the
	 * first message that is not one of its entries, or at the end of the tick.
	 */
	private SeedBoxListing seedBoxListing;

	/** Each quest's state on the last tick, to spot one starting or finishing. */
	private final Map<Quest, QuestState> previousQuestStates = new LinkedHashMap<>();

	/** The map region the player stood in at the last report, or -1 before the first. */
	private int lastRegionId = -1;

	/**
	 * Counts the Ardougne cloak's daily farm teleports, which the game exposes no var for.
	 * Armed by the menu click and confirmed by the arrival, so a click that teleported
	 * nobody is not charged against the day's allowance.
	 */
	private final ArdougneFarmTeleportWatch ardougneFarmTeleport = new ArdougneFarmTeleportWatch();

	/**
	 * Reads what is built in the player's own house while it loads: whose house it is from
	 * the click that led in, building mode or a solo ironman's account, the furniture from
	 * the load's object spawns.
	 */
	private final HouseWatch houseWatch = new HouseWatch();

	/** Ticks until the just-opened seed vault is checked for an empty one; zero for none. */
	private int seedVaultCheckIn;
	/** Ticks until a Portal Nexus that read empty as its interface opened is read again; zero for none. */
	private int nexusCheckIn;
	/**
	 * Deposit box inference: the inventory snapshot taken when the deposit box opens, diffed
	 * on inventory changes to infer bank additions. Non-null exactly while the box is open.
	 */
	private Map<Integer, ItemStack> depositBoxInventorySnapshot;

	// Login readiness gate
	private boolean loginReady = false;
	private boolean loginSnapshotPending = false;
	private int loginTickCounter = 0;
	/** Loads that have thrown since the last login, or since the last load that worked. */
	private int loginLoadFailures;

	// Farming patches. The game sends nearby patch states through a shared pool of
	// varbits whose meaning depends on the map region, so patches are sampled per tick
	// by (region, varbit), never from VarbitChanged. As in RuneLite's Time Tracking
	// plugin, sample only after two ticks in the same region (the varbits lag region
	// entry) and never while a modal widget is open (varbits are not sent then). A scan
	// is held a tick and dropped if the player has left the region, because on a teleport
	// out the varbits lead the move (see FarmingScanHold).

	/** Player location on the previous game tick, for the same-region gate. */
	private WorldPoint lastFarmTickLocation;
	/** This tick's patch scan, applied next tick if the player is still in its region. */
	private final FarmingScanHold farmScanHold = new FarmingScanHold();
	/** Farming regions sampled on the previous scan. A change suppresses offset learning once. */
	private Set<FarmingWorldMap.RegionDef> lastFarmRegions = new HashSet<>();
	/** Tick when the last modal widget closed; offset learning needs a quiet tick after it. */
	private int lastModalCloseTick = -1;

	private FarmingAdvisorInfoBox farmingAdvisorInfoBox;
	/** Item id of the advisor box's current icon, so it is only swapped when it changes. */
	private int advisorIconItemId;

	/**
	 * Whether a session on these worlds is the account's real progress.
	 *
	 * <p>PvP Arena worlds hand every player a preset loadout with most quests, stats and
	 * spellbooks unlocked. Reading that as the account would plan routes it cannot take, and
	 * because the engine outlives a hop, the saved state would carry them back to the real
	 * profile. RuneLite keeps a separate profile for these worlds, but that only separates
	 * storage, not the in-memory engine, so nothing is read on these worlds.
	 *
	 * @param worldTypes the current world's types, from {@link Client#getWorldType()}
	 * @return false when the session must leave the account untouched, true otherwise
	 */
	static boolean tracksProgressOn(Set<WorldType> worldTypes)
	{
		return !worldTypes.contains(WorldType.PVP_ARENA);
	}

	@Override
	protected void startUp()
	{
		ConfigStore store = ConfigStore.of(configManager);
		StateEngine stateEngine = new StateEngine(new StatePersistence(store, gson));
		FarmingPlannerPersistence plannerPersistence = new FarmingPlannerPersistence(store);
		FarmingPlanner farmingPlanner = FarmingPlanner.attachTo(stateEngine, plannerPersistence);
		farmingPlanner.setPreferences(ConfiguredCrops.from(store));
		boolean showBanks = plannerPersistence.flag(FarmingPlannerPersistence.SHOW_BANKS);
		farmingPlanner.setOfferedBanksShown(showBanks);

		// Published only once they hold the settings, so the client thread never sees them without.
		engine = stateEngine;
		planner = farmingPlanner;

		FarmingPanel farmingPanel = new FarmingPanel();
		// Client thread: the preview changes what the planner plans, and plans are built there.
		farmingPanel.setSpellbookCallback(book -> clientThread.invoke(() ->
			farmingPlanner.setSpellbookPreview(book == null ? null : Spellbook.valueOf(book))));
		// A hidden bank holds no withdrawals, so the switch re-plans as well as redraws.
		farmingPanel.restoreShowBanks(showBanks, show ->
		{
			plannerPersistence.saveFlag(FarmingPlannerPersistence.SHOW_BANKS, show);
			clientThread.invoke(() -> farmingPlanner.setOfferedBanksShown(show));
		});

		// EDT is fine here: these only choose what the panel draws and save a config key.
		// They touch no game state.
		plannerPersistence.bindFlag(FarmingPlannerPersistence.SHOW_SKIPPED, farmingPanel::restoreShowSkipped);
		plannerPersistence.bindFlag(FarmingPlannerPersistence.TRAVEL_OPEN, farmingPanel::restoreTravelOpen);
		plannerPersistence.bindFlag(FarmingPlannerPersistence.HOUSE_OPEN, farmingPanel::restoreHouseOpen);
		plannerPersistence.bindFlag(FarmingPlannerPersistence.MORE_GOALS_OPEN, farmingPanel::restoreMoreGoalsOpen);

		// A setting changed in the panel saves to its config key. The save posts a
		// ConfigChanged, and onConfigChanged re-plans from it.
		farmingPanel.setSettingCallback((key, value) -> ConfiguredCrops.write(store, key, value));
		farmingPanel.setStopCompostCallback(() -> clientThread.invoke(farmingPlanner::stopCompost));
		// Each key written posts a ConfigChanged, which re-plans as a single change does.
		farmingPanel.setResetCallback(() -> ConfiguredCrops.apply(store, ConfiguredCrops.valuesOf(FarmingPreferences.defaults())));

		panel = new LarryPanel(farmingPanel);
		IconProvider iconProvider = new IconProvider(itemManager, spriteManager);
		iconProvider.setOnImageLoaded(panel::repaint);
		// Asks for the spellbook sprites ahead of the picker's first paint, which would show them blank.
		for (Spellbook book : Spellbook.values())
		{
			iconProvider.getSpellbookIcon(book.name());
		}
		panel.setIconProvider(iconProvider);
		panel.setPlanner(farmingPlanner);

		navButton = NavigationButton.builder().tooltip("Larry").icon(ImageUtil.loadImageResource(LarryPlugin.class, "panel_icon.png"))
			.priority(6).panel(panel).build();
		clientToolbar.addNavigation(navButton);
		bankView.start();

		endSession();

		// Arm the login gate here when the plugin starts while already logged in.
		// GameStateChanged only fires on a transition, so waiting for LOGGED_IN would leave
		// every handler gated behind loginReady forever.
		clientThread.invokeLater(() ->
		{
			if (client.getGameState() != GameState.LOGGED_IN || !tracksProgressOn(client.getWorldType()))
			{
				return;
			}
			loginSnapshotPending = true;
			loginTickCounter = 0;
			readBaselines();
		});
	}

	@Override
	protected void shutDown()
	{
		if (navButton != null)
		{
			clientToolbar.removeNavigation(navButton);
			navButton = null;
		}
		if (panel != null)
		{
			panel.dispose();
			panel = null;
		}

		StateEngine stateEngine = engine;
		// Before the login snapshot runs the state was never loaded, and saving it would
		// write an empty account over the real one.
		if (stateEngine != null && loginReady)
		{
			stateEngine.forceSave();
		}
		engine = null;
		planner = null;
		// After the planner goes, so no later tick brings the bank button back.
		bankView.stop();
		// After any tick still in flight, which could otherwise send the path again.
		clientThread.invoke(shortestPath::stop);
		// RuneLite keeps the plugin instance across disable and enable, so a listing left
		// open here would swallow the next "2 x Thing." chat line after re-enabling, and a
		// held patch scan would reach the next engine, hours stale.
		endSession();
	}

	/**
	 * Drops everything that belongs to the session being left. The engine outlives a logout
	 * or hop, and the plugin instance outlives a disable, so anything still held would be
	 * credited to the next account or the next start.
	 *
	 * <p>That includes the change-detection baselines the handlers compare each event
	 * against. Each describes the account that was playing, so one kept past a logout would
	 * drop the next account's first change when it matched. The count of failed loads goes
	 * too, so the next login tries afresh.
	 */
	private void endSession()
	{
		Arrays.fill(previousXp, -1);
		previousInventory = null;
		previousEquipmentIds = null;
		previousBankHash = 0;
		previousSeedVaultHash = 0;
		previousQuestStates.clear();
		// The player state's region is transient, so the next session starts with none.
		lastRegionId = -1;
		lastModalCloseTick = -1;
		loginLoadFailures = 0;
		loginReady = false;
		loginSnapshotPending = false;
		depositBoxInventorySnapshot = null;
		seedVaultCheckIn = 0;
		nexusCheckIn = 0;
		// An open listing would read its first "2 x Thing." as a seed in the box.
		seedBoxListing = null;
		// A hop can land the next account at the Ardougne patch inside the window.
		ardougneFarmTeleport.clear();
		// A house half-read, or a click into one, belongs to the account that left.
		houseWatch.clear();
		removeFarmingAdvisorInfoBox();
		lastFarmTickLocation = null;
		lastFarmRegions = new HashSet<>();
		farmScanHold.clear();
	}

	@Provides
	LarryConfig provideConfig(ConfigManager configManager)
	{
		return configManager.getConfig(LarryConfig.class);
	}

	@Subscribe
	public void onPluginMessage(PluginMessage event)
	{
		shortestPath.onPluginMessage(event);
	}

	// ---------------------------------------------------------------
	// Settings
	// ---------------------------------------------------------------

	/**
	 * Pushes crop settings to the planner, whose advice is only rebuilt on request. The
	 * infobox and Shortest Path toggles need nothing here; both are read every tick.
	 *
	 * <p>Filtered by key, not just group: the plugin saves the account into the same group,
	 * posting a {@code ConfigChanged} per save.
	 *
	 * <p>Hopped to the client thread because the config panel writes from the EDT and the
	 * planner's dirty flag is client-thread state. Setting it from the EDT races a concurrent
	 * flush and loses the rebuild.
	 */
	@Subscribe
	public void onConfigChanged(ConfigChanged event)
	{
		if (LarryConfig.GROUP.equals(event.getGroup()) && ConfiguredCrops.isCropKey(event.getKey()))
		{
			reloadPreferences();
		}
	}

	/** Reloads the farming settings for the RuneLite profile switched to. */
	@Subscribe
	public void onProfileChanged(ProfileChanged event)
	{
		reloadPreferences();
	}

	/** Re-reads the farming settings on the client thread, once a planner is there to take them. */
	private void reloadPreferences()
	{
		clientThread.invokeLater(() ->
		{
			FarmingPlanner current = planner;
			if (current != null)
			{
				current.setPreferences(ConfiguredCrops.from(ConfigStore.of(configManager)));
			}
		});
	}

	// ---------------------------------------------------------------
	// Login and logout
	// ---------------------------------------------------------------

	@Subscribe
	public void onGameStateChanged(GameStateChanged event)
	{
		StateEngine stateEngine = engine;
		if (stateEngine == null)
		{
			return;
		}

		// Every scene load, house or not: a house's furniture spawns during its load.
		if (event.getGameState() == GameState.LOADING)
		{
			houseWatch.sceneLoading();
			return;
		}

		if (event.getGameState() == GameState.LOGGED_IN)
		{
			houseWatch.sceneLoaded();
			// LOGGED_IN is not a login. The client re-enters it after every loading screen
			// (teleports, boats, stairs). Re-reading the account then would reload the saved
			// state and wipe every live reading, such as the seed box read stamp.
			//
			// A real login arrives with no session established and none pending. The
			// LOGIN_SCREEN/HOPPING arm below clears both flags, so logouts, hops and fresh
			// starts still count.
			//
			// After the saved state failed to load on every attempt, stay paused until a
			// logout or hop rather than retrying at every loading screen.
			if (loginReady || loginSnapshotPending || loginLoadFailures >= LOGIN_LOAD_ATTEMPTS)
			{
				return;
			}
			if (!tracksProgressOn(client.getWorldType()))
			{
				log.debug("PvP Arena world: farm run planning paused until you leave");
				return;
			}
			loginSnapshotPending = true;
			loginTickCounter = 0;

			// Item compositions need the client thread. startUp makes the same call for a
			// plugin enabled mid-session.
			clientThread.invokeLater(this::readBaselines);
		}
		else if (event.getGameState() == GameState.LOGIN_SCREEN || event.getGameState() == GameState.HOPPING)
		{
			if (loginReady)
			{
				stateEngine.forceSave();
			}
			endSession();
			// A hop keeps the account and its run; the login screen may bring another account.
			if (event.getGameState() == GameState.LOGIN_SCREEN)
			{
				shortestPath.refresh(null, Set.of(), false);
			}
			LarryPanel shown = panel;
			if (shown != null)
			{
				shown.showLoggedOut();
			}
		}
	}

	/**
	 * The baselines this class diffs against to spot a quest changing state or a skill gaining
	 * experience, and the seed names a Check listing is read by. Client thread.
	 */
	@SuppressWarnings("deprecation") // Skill.OVERALL — no gameval replacement
	private void readBaselines()
	{
		previousQuestStates.clear();
		// With no baseline, the poll records every quest's state and reports none.
		pollQuestStates();
		for (Skill skill : Skill.values())
		{
			if (skill != Skill.OVERALL)
			{
				previousXp[skill.ordinal()] = client.getSkillExperience(skill);
			}
		}
		// Teaches itemIdsByName every farming seed's name. A seed box holds the seeds that are
		// not in the inventory, so without this a Check made before opening the bank would
		// resolve nothing and commit the box as empty.
		//
		// Names come from item compositions, not crop names, because the listing prints the
		// game's own wording. putIfAbsent, so ids reported by a real container win.
		for (CropData data : CropData.values())
		{
			int seed = data.getSeedItemId();
			if (seed <= 0)
			{
				continue;
			}
			ItemComposition comp = itemManager.getItemComposition(seed);
			if (comp != null && comp.getName() != null && !comp.getName().isEmpty())
			{
				itemIdsByName.putIfAbsent(comp.getName().toLowerCase(Locale.ROOT), seed);
			}
		}
	}

	/** A quest's state, or null for one that cannot be queried. */
	private QuestState questState(Quest quest)
	{
		try
		{
			return quest.getState(client);
		}
		catch (RuntimeException e)
		{
			return null;
		}
	}

	/**
	 * Reads the account into the engine.
	 *
	 * <p>Without a local player there is no profile to load, so this does nothing. A caller
	 * that set {@code loginReady} anyway would let the first save write an unloaded, empty
	 * state over the account's real one.
	 *
	 * <p>A load that throws leaves the engine holding part of the account, and a save would
	 * write that part over the whole profile. So a failure closes the save gate and re-arms
	 * the login gate to try again next tick. After {@link #LOGIN_LOAD_ATTEMPTS} failures the
	 * session stays paused, saving nothing, until the next login.
	 *
	 * @return false when there was no local player, the world is not tracked
	 *         ({@link #tracksProgressOn}) or the saved state failed to load, in which case
	 *         the caller must not open the login gate
	 */
	@SuppressWarnings("deprecation") // Skill.OVERALL — no gameval replacement
	private boolean sendLoginSnapshot(StateEngine stateEngine, FarmingPlanner farmingPlanner)
	{
		if (client.getLocalPlayer() == null || !tracksProgressOn(client.getWorldType()))
		{
			return false;
		}

		// The RS profile is available now.
		try
		{
			stateEngine.loadPersistedState();
		}
		catch (RuntimeException e)
		{
			loginReady = false;
			loginLoadFailures++;
			loginSnapshotPending = loginLoadFailures < LOGIN_LOAD_ATTEMPTS;
			if (loginSnapshotPending)
			{
				log.debug("Failed to load the saved account (attempt {}), retrying next tick", loginLoadFailures, e);
			}
			else
			{
				log.warn("Failed to load the saved account; planning paused until the next login, and nothing is saved", e);
			}
			return false;
		}
		loginLoadFailures = 0;

		Map<String, SkillState> skills = new LinkedHashMap<>();
		for (Skill skill : Skill.values())
		{
			if (skill == Skill.OVERALL)
			{
				continue;
			}
			skills.put(skill.getName(), new SkillState(client.getRealSkillLevel(skill), client.getSkillExperience(skill)));
		}

		stateEngine.onLogin(skills, toItemStacks(containerItems(InventoryID.INV)), readEquipment(containerItems(InventoryID.WORN)));

		// Records never-started quests too: absence is not "no". A capability behind an
		// unrecorded quest resolves unsure, which keeps offering a route the player cannot
		// take. Outside the var scan's try, so a failed varbit read still leaves every quest
		// written; questState swallows its own failures.
		seedQuestStates(stateEngine.getPlayerState(), this::questState);

		// Read the vars the planner reads, so values set before this session count at once.
		// Writes the player state directly, then asks for a single re-plan.
		try
		{
			PlayerState ps = stateEngine.getPlayerState();
			for (int varbitId : WATCHED_VARBITS)
			{
				// An id this client does not know is skipped: the plugin builds against a
				// floating RuneLite release, so a newer varbit may be missing from the
				// running client.
				try
				{
					ps.getVarbits().put(varbitId, client.getVarbitValue(varbitId));
				}
				catch (IndexOutOfBoundsException e)
				{
					log.debug("Varbit {} does not exist in this client, skipping", varbitId);
				}
			}

			// The scan writes the state directly, bypassing the engine's varbit events, so
			// the daily-teleport ledger must be primed explicitly. Otherwise an allowance
			// spent before this session looks untouched.
			farmingPlanner.primeDailyTeleportLedgerFromLogin();
			// Any Nexus slot already sent proves its destination. A zero here may be a slot not
			// sent yet, so this only adds.
			farmingPlanner.nexusAttuned(PortalNexus.attunedIn(this::varbitOrZero));

			// Live var changes are the only other source of quest stages, so read the
			// current values for quests progressed before this session.
			recordQuestStages(ps, QuestStages.BY_VARBIT, client::getVarbitValue);
			recordQuestStages(ps, QuestStages.BY_VARP, client::getVarpValue);
			// A teleport used before this session is still cooling down.
			for (int varpId : COOLDOWN_VARPS)
			{
				ps.getVarps().put(varpId, client.getVarpValue(varpId));
			}

			// Runes already in the pouch count from login.
			updateRunePouch();

			stateEngine.triggerResolve();
		}
		catch (RuntimeException e)
		{
			log.warn("Failed to read the account's vars at login", e);
		}
		// The profile loaded. A failed var scan only leaves some vars unread, which the live
		// handlers repair.
		return true;
	}

	/** Quest stages read at login from each quest's var; the scan stores only stages past zero. */
	private static void recordQuestStages(PlayerState ps, Map<Integer, String> questsByVar, IntUnaryOperator read)
	{
		questsByVar.forEach((varId, quest) ->
		{
			int stage = read.applyAsInt(varId);
			if (stage != 0)
			{
				ps.getQuestProgress().put(quest, stage);
			}
		});
	}

	/**
	 * Writes every quest's state into the player state at login, including NOT_STARTED.
	 *
	 * <p>Called from the login snapshot, because the player state is created lazily and can be
	 * replaced by a saved one. Only by then is {@code ps} certainly the live instance.
	 *
	 * @param ps      the live player state the quests are written into
	 * @param stateOf each quest's state as the client reports it, or null when unreadable
	 */
	static void seedQuestStates(PlayerState ps, Function<Quest, QuestState> stateOf)
	{
		for (Quest quest : Quest.values())
		{
			QuestStatus status = toQuestStatus(stateOf.apply(quest));
			if (status != null)
			{
				ps.getQuests().put(quest.getName(), status);
			}
		}
	}

	private static QuestStatus toQuestStatus(QuestState state)
	{
		if (state == null)
		{
			return null;
		}
		// The client's three states, under this plugin's names.
		return state == QuestState.FINISHED ? QuestStatus.COMPLETED
			: state == QuestState.IN_PROGRESS ? QuestStatus.IN_PROGRESS : QuestStatus.NOT_STARTED;
	}

	/** A varbit's value, or zero for an id this client does not know. */
	private int varbitOrZero(int varbitId)
	{
		try
		{
			return client.getVarbitValue(varbitId);
		}
		catch (IndexOutOfBoundsException e)
		{
			return 0;
		}
	}

	// ---------------------------------------------------------------
	// Skills
	// ---------------------------------------------------------------

	@Subscribe
	public void onStatChanged(StatChanged event)
	{
		StateEngine stateEngine = engine;
		if (stateEngine == null || !loginReady)
		{
			return;
		}

		Skill skill = event.getSkill();
		int previous = previousXp[skill.ordinal()];
		previousXp[skill.ordinal()] = event.getXp();
		// Only a gain over a known baseline; -1 marks none yet.
		if (previous >= 0 && event.getXp() > previous)
		{
			stateEngine.onStatChanged(skill.getName(), event.getXp(), event.getLevel());
		}
	}

	// ---------------------------------------------------------------
	// Chat: the seed box and the bottomless bucket
	// ---------------------------------------------------------------

	@Subscribe
	public void onChatMessage(ChatMessage event)
	{
		FarmingPlanner farmingPlanner = planner;
		if (engine == null || farmingPlanner == null || !loginReady)
		{
			return;
		}
		boolean gameChat = SeedBoxChat.isReadableGameChat(event.getType());
		if (!gameChat && event.getType() != ChatMessageType.MESBOX)
		{
			return;
		}

		// Tags are stripped only when present. This handler sees SPAM-tier skilling lines,
		// which rarely carry a tag, and the replace would allocate a string per message.
		String raw = event.getMessage();
		String message = raw.indexOf('<') < 0 ? raw : WIDGET_TAG.matcher(raw).replaceAll("");

		// The bottomless bucket answers Check and Fill in a message box as well as in chat.
		// It reads the raw text, since a box's line break stands between words.
		BottomlessBucket.Reading bucket = BottomlessBucket.read(raw);
		if (bucket != null)
		{
			farmingPlanner.bottomlessBucketRead(bucket);
			return;
		}
		if (!gameChat)
		{
			return;
		}
		farmingPlanner.chatSeen(message, Instant.now().getEpochSecond());

		// Checked before the movement lines. A whole-box statement is the only correction
		// for a drifted tally, since movement lines only adjust the count.
		if (SeedBoxChat.isSeedBoxReportedEmpty(message))
		{
			seedBoxListing = null;
			engine.onSeedBoxChanged(List.of());
			return;
		}
		if (SeedBoxChat.isSeedBoxContentsHeader(message))
		{
			seedBoxListing = new SeedBoxListing();
			return;
		}
		if (seedBoxListing != null && SeedBoxListing.read(message, seedBoxListing, itemIdsByName))
		{
			return;
		}
		// Anything else ends the listing. The entry pattern matches common chat shapes, so
		// an open listing would swallow the next unrelated "2 x Thing.".
		commitSeedBoxListing();

		SeedBoxChat.parseSeedBoxMove(message).ifPresent(this::applySeedBoxMove);
	}

	/**
	 * Hands a finished Check listing to the engine, if one was being read.
	 *
	 * <p>Committed once, at the end, not per line: each commit stamps the box as verified,
	 * so a per-line commit cut short would mark a half-read box as known. The whole listing
	 * arrives within one tick, so the tick ends it.
	 *
	 * <p>Entries that could not be named are dropped and the rest committed. Short is the
	 * safe direction: a missing seed asks the player to withdraw it, while an invented one is
	 * a planting they cannot make. See {@link #readBaselines}.
	 */
	private void commitSeedBoxListing()
	{
		SeedBoxListing listing = seedBoxListing;
		StateEngine stateEngine = engine;
		if (listing == null || stateEngine == null)
		{
			return;
		}
		seedBoxListing = null;
		if (listing.getLines() == 0)
		{
			// The game prints the header only when there is something to list, so this is
			// a lost listing, not an empty box. An empty box has its own message.
			return;
		}
		if (listing.getSeeds().size() < listing.getLines())
		{
			log.debug("Seed box listed {} lines and {} were names we know", listing.getLines(), listing.getSeeds().size());
		}
		stateEngine.onSeedBoxChanged(listing.getSeeds());
	}

	/**
	 * Folds a seed box movement into the tracked contents.
	 *
	 * <p>Seeds leaving are applied by name, resolved by the engine against the box. Seeds
	 * arriving need an item id from {@link #itemIdsByName}. An unknown name is dropped: an
	 * entry with a placeholder id satisfies no packing line and only makes the box look
	 * occupied.
	 */
	private void applySeedBoxMove(SeedBoxChat.SeedBoxMove move)
	{
		if (move.getQuantity() < 0)
		{
			engine.onSeedBoxTaken(move.getItemName(), -move.getQuantity());
			return;
		}

		Integer itemId = itemIdsByName.get(move.getItemName().toLowerCase(Locale.ROOT));
		if (itemId == null)
		{
			log.debug("Seed box stored an item never seen in a tracked container: {}", move.getItemName());
			return;
		}
		engine.onSeedBoxStored(new ItemStack(itemId, move.getQuantity(), move.getItemName()));
	}

	// ---------------------------------------------------------------
	// Game tick
	// ---------------------------------------------------------------

	@Subscribe
	public void onGameTick(GameTick event)
	{
		StateEngine stateEngine = engine;
		FarmingPlanner farmingPlanner = planner;
		if (stateEngine == null || farmingPlanner == null)
		{
			return;
		}

		// A Check listing arrives within one tick, so the tick ends it.
		commitSeedBoxListing();

		if (loginSnapshotPending)
		{
			loginTickCounter++;
			Player localPlayer = client.getLocalPlayer();
			String name = localPlayer != null ? localPlayer.getName() : null;

			// Ready only if the snapshot actually ran (it no-ops without a local player).
			// Otherwise the state was never loaded, and the first save would write an empty
			// account over the real one. Staying armed is the safe failure.
			if (((name != null && !name.isEmpty()) || loginTickCounter >= LOGIN_READY_MAX_TICKS)
				&& sendLoginSnapshot(stateEngine, farmingPlanner))
			{
				loginSnapshotPending = false;
				loginReady = true;
				log.debug("Login ready after {} tick(s)", loginTickCounter);

				// Only once the state exists, or the first region would be dropped and the plan
				// left position-blind until the player crosses a boundary.
				handleRegionTracking();
				LarryPanel shown = panel;
				if (shown != null)
				{
					shown.showLoggedIn();
				}
			}
			return;
		}

		if (!loginReady)
		{
			return;
		}

		// Before anything that routes from the player's position. The planner prices a
		// teleport at nothing for a player already at its arrival, so the region must be
		// this tick's.
		handleRegionTracking();

		// Before the re-plan, so a house scan committed this tick is planned this tick.
		handleHouse(farmingPlanner);

		// Charges the day's allowance when an armed Ardougne cloak teleport lands; see
		// ArdougneFarmTeleportWatch. After the region and before the re-plan, so a teleport
		// spent this tick is already gone from the allowance the route is picked against.
		if (ardougneFarmTeleport.isArmed())
		{
			WorldPoint at = playerLocation();
			if (at != null && ardougneFarmTeleport.arrived(client.getTickCount(), at.getX(), at.getY()))
			{
				farmingPlanner.recordArdougneFarmTeleport();
			}
		}

		handleFarming();

		// A Nexus that read empty as its interface opened is believed once its slots have had
		// two ticks to arrive, and only with the interface still open.
		if (nexusCheckIn > 0 && --nexusCheckIn == 0
			&& (isShown(InterfaceID.TelenexusTeleport.UNIVERSE) || isShown(InterfaceID.Telenexus.UNIVERSE)))
		{
			readNexus(true);
		}

		// Reads the vault a full tick after its interface opened, empty or not. An empty vault
		// has no container: the game sends none, so no container change fires. The tick's wait
		// lets a filled vault's container arrive first, and a vault closed before then is left
		// unread.
		if (seedVaultCheckIn > 0 && --seedVaultCheckIn == 0)
		{
			// A container the client already holds posts no change when the vault reopens
			// unchanged, so it is read here too. The hash drops a repeat.
			ItemContainer vault = client.getItemContainer(InventoryID.SEED_VAULT);
			if (!isShown(InterfaceID.SeedVault.UNIVERSE))
			{
				log.debug("Seed vault closed within a tick of opening; left unread");
			}
			else if (vault != null)
			{
				log.debug("Seed vault opened holding {} stacks", vault.count());
				readSeedVault(vault.getItems(), "its open interface");
			}
			else
			{
				readSeedVault(new Item[0], "its open interface, which has no container");
			}
		}

		// Read the contracted crop from varbit 7963, before the advisor box reconciles. It holds
		// the contract from login, so the crop never depends on having seen Guildmaster Jane
		// assign it; zero while the contract slot is empty.
		//
		// A value the table does not know clears the crop. The crop held from before belongs to
		// an earlier contract, and a wrong crop sends the player to the wrong patch.
		int contract = client.getVarbitValue(CapabilitySources.CONTRACT_PRODUCE_VARBIT);
		Crop contractCrop = ContractProduce.byVarbitValue(contract);
		if (contractCrop == null && contract != 0 && farmingPlanner.getContractCrop() != null)
		{
			log.debug("Unrecognised farming contract varbit value: {}", contract);
		}
		// The scheduler uses it to know which guild patch the contract sits in.
		farmingPlanner.setContractCrop(contractCrop);

		reconcileFarmingAdvisorInfoBox(farmingPlanner);

		pollQuestStates();

		// Before the engine's flush, so the re-plan it announces already knows a teleport
		// cast this tick is paid.
		farmingPlanner.watchTravel();
		// Likewise, so the re-plan waits while a seed is going into the ground.
		farmingPlanner.watchPlanting();
		// Batched: once per tick, not per event.
		stateEngine.flushIfDirty();
		// After the engine's flush, whose announcement re-plans too. This catches the
		// planner's own inputs and a run coming due with no game event at all.
		farmingPlanner.flushIfDirty();

		stateEngine.tickSave();

		LarryPanel shown = panel;
		if (shown != null)
		{
			shown.refresh();
		}
		bankView.refresh(farmingPlanner.getAdvice(), stateEngine.getPlayerState());
		shortestPath.refresh(farmingPlanner.getAdvice(), farmingPlanner.getTripRecord().getPacked(), config.shortestPath());
	}

	/** Quests starting or finishing this tick; the client posts no event for either. */
	private void pollQuestStates()
	{
		for (Quest quest : Quest.values())
		{
			QuestState currentState = questState(quest);
			if (currentState == null)
			{
				continue;
			}
			QuestState previousState = previousQuestStates.put(quest, currentState);
			if (previousState == null || previousState == currentState)
			{
				continue;
			}
			if (currentState == QuestState.FINISHED
				|| (previousState == QuestState.NOT_STARTED && currentState == QuestState.IN_PROGRESS))
			{
				engine.onQuestProgress(quest.getName(), toQuestStatus(currentState), null);
			}
		}
	}

	/**
	 * Per-tick farming patch sampling for the tracked regions the player stands in. A scan
	 * is only trusted once two consecutive ticks share a map region, because patch varbits
	 * arrive a tick after region entry.
	 */
	private void handleFarming()
	{
		// Patch varbits are only sent once the post-login welcome screen is dismissed, and
		// it does not register as modal. Nulling the location makes the same-region gate
		// demand two clean ticks after dismissal.
		if (isShown(InterfaceID.WelcomeScreen.MOTW))
		{
			lastFarmTickLocation = null;
			farmScanHold.clear();
			return;
		}

		WorldPoint current = playerLocation();
		WorldPoint previous = lastFarmTickLocation;
		lastFarmTickLocation = current;

		// Last tick's scan counts only if the player is still where it was read.
		if (current == null)
		{
			farmScanHold.clear();
		}
		else
		{
			for (FarmingScanHold.Scan scan : farmScanHold.release(farmRegionsAt(current)))
			{
				engine.updateFarming(scan.getRegion(), scan.getValues(), scan.isAllowOffsetLearning(), scan.getObservedAtEpochSec());
			}
			if (farmScanHold.wasDropped())
			{
				// The next scan applied follows the gap; forgetting the regions keeps it
				// from learning the offset.
				lastFarmRegions = new HashSet<>();
			}
		}

		if (previous == null || current == null || previous.getRegionID() != current.getRegionID())
		{
			return;
		}

		// Patch varbits are not sent while a modal widget is open, so a scan would read
		// stale values. Interfaces drawn over the inventory count too: the seed box, tool
		// leprechaun and bank pin all report MODAL_NOCLICKTHROUGH.
		for (WidgetNode widgetNode : client.getComponentTable())
		{
			if (widgetNode.getModalMode() != WidgetModalMode.NON_MODAL)
			{
				return;
			}
		}

		Set<FarmingWorldMap.RegionDef> regions = farmRegionsAt(previous);
		boolean regionChanged = !regions.equals(lastFarmRegions);
		lastFarmRegions = regions;
		if (regions.isEmpty())
		{
			return;
		}

		// The first scan after entering a region or closing a modal can land mid-way
		// through missed growth and would poison the learned farm-tick offset. Sample the
		// values but skip offset learning.
		boolean allowOffsetLearning = !regionChanged && client.getTickCount() - lastModalCloseTick > 1;

		long now = Instant.now().getEpochSecond();
		List<FarmingScanHold.Scan> scans = new ArrayList<>();
		for (FarmingWorldMap.RegionDef region : regions)
		{
			Map<Integer, Integer> values = new HashMap<>();
			for (FarmingWorldMap.PatchDef patch : region.getPatches())
			{
				values.put(patch.getVarbitId(), client.getVarbitValue(patch.getVarbitId()));
			}
			scans.add(new FarmingScanHold.Scan(region, values, allowOffsetLearning, now));
		}
		farmScanHold.hold(regions, scans);
	}

	/** The farming patch clusters whose bounds hold this point. */
	private static Set<FarmingWorldMap.RegionDef> farmRegionsAt(WorldPoint point)
	{
		return FarmingWorldMap.regionsAt(point.getRegionID()).stream()
			.filter(region -> region.isInBounds(point.getX(), point.getY(), point.getPlane())).collect(Collectors.toSet());
	}

	/** Show the advisor box exactly while a run is due. */
	private void reconcileFarmingAdvisorInfoBox(FarmingPlanner farmingPlanner)
	{
		// No player state means the account is being replaced, and the advice still
		// describes the one that is going.
		List<FarmingRunStatus> runs = runsOf(engine.getPlayerState() != null ? farmingPlanner.getAdvice() : null);
		if (!config.showFarmingAdvisor() || !FarmingAdvisorInfoBox.anythingDue(runs))
		{
			removeFarmingAdvisorInfoBox();
			return;
		}

		// The first due run's icon, falling back to a seed pack.
		int iconItemId = runs.stream().filter(run -> "DUE".equals(run.getStatus()) && run.getIconItemId() > 0)
			.mapToInt(FarmingRunStatus::getIconItemId).findFirst().orElse(ADVISOR_FALLBACK_ICON_ITEM_ID);
		if (farmingAdvisorInfoBox == null)
		{
			advisorIconItemId = iconItemId;
			farmingAdvisorInfoBox = new FarmingAdvisorInfoBox(itemManager.getImage(iconItemId), this,
				() -> runsOf(farmingPlanner.getAdvice()));
			infoBoxManager.addInfoBox(farmingAdvisorInfoBox);
		}
		else if (iconItemId != advisorIconItemId)
		{
			advisorIconItemId = iconItemId;
			farmingAdvisorInfoBox.setImage(itemManager.getImage(iconItemId));
			infoBoxManager.updateInfoBoxImage(farmingAdvisorInfoBox);
		}
	}

	/** The advice's runs, or null for no advice. */
	private static List<FarmingRunStatus> runsOf(FarmingAdvice advice)
	{
		return advice != null ? advice.getRuns() : null;
	}

	private void removeFarmingAdvisorInfoBox()
	{
		if (farmingAdvisorInfoBox != null)
		{
			infoBoxManager.removeInfoBox(farmingAdvisorInfoBox);
			farmingAdvisorInfoBox = null;
			advisorIconItemId = 0;
		}
	}

	/** Right-clicking the advisor box opens the side panel that explains what it names. */
	@Subscribe
	public void onOverlayMenuClicked(OverlayMenuClicked event)
	{
		OverlayMenuEntry entry = event.getEntry();
		if (entry != null && navButton != null && FarmingAdvisorInfoBox.MENU_OPTION.equals(entry.getOption())
			&& FarmingAdvisorInfoBox.MENU_TARGET.equals(entry.getTarget()))
		{
			clientToolbar.openPanel(navButton);
		}
	}

	/**
	 * Commits a scan of the player's own house on the first tick after its "Loading house"
	 * interface closes, and notices the player leaving a house. See {@link HouseWatch}.
	 */
	private void handleHouse(FarmingPlanner farmingPlanner)
	{
		if (!houseWatch.wantsRegion())
		{
			return;
		}
		Player local = client.getLocalPlayer();
		boolean inHouse = local != null && HouseWatch.isHouseRegion(
			WorldPoint.fromLocalInstance(client, local.getLocalLocation()).getRegionID());
		// Whether the "Loading house" interface is still up, polled only while a house load
		// waits on it: the interface's absence settles it, so a close event the client never
		// fires cannot leave a load waiting.
		HouseWatch.Scan scan = houseWatch.tick(inHouse, houseWatch.awaitsInterfaceClose() && isShown(InterfaceID.PohLoading.UNIVERSE));
		if (scan == null)
		{
			return;
		}
		log.debug("House scan committed: own house by {}, building mode varbit {}, found {}",
			scan.getSignal(), client.getVarbitValue(VarbitID.POH_BUILDING_MODE), scan.getFound());
		farmingPlanner.houseScanned(scan.getFound(), Instant.now().getEpochSecond());
	}

	/** Where the local player stands, or null with no local player. */
	private WorldPoint playerLocation()
	{
		Player local = client.getLocalPlayer();
		return local != null ? local.getWorldLocation() : null;
	}

	/** Whether the widget exists and is not hidden. */
	private boolean isShown(int componentId)
	{
		Widget widget = client.getWidget(componentId);
		return widget != null && !widget.isHidden();
	}

	private void handleRegionTracking()
	{
		WorldPoint at = playerLocation();
		if (at == null)
		{
			return;
		}
		int regionId = at.getRegionID();
		if (regionId != lastRegionId)
		{
			lastRegionId = regionId;
			engine.onRegionChanged(regionId);
		}
	}

	// ---------------------------------------------------------------
	// Vars
	// ---------------------------------------------------------------

	@Subscribe
	public void onVarbitChanged(VarbitChanged event)
	{
		StateEngine stateEngine = engine;
		FarmingPlanner farmingPlanner = planner;
		if (stateEngine == null || farmingPlanner == null || !loginReady)
		{
			return;
		}

		boolean read = false;
		int varbitId = event.getVarbitId();
		if (varbitId != -1)
		{
			int value = client.getVarbitValue(varbitId);
			if (WATCHED_VARBITS.contains(varbitId))
			{
				stateEngine.onVarbitValueChanged(varbitId, value);
				read = true;
			}

			String quest = QuestStages.BY_VARBIT.get(varbitId);
			if (quest != null)
			{
				stateEngine.onQuestProgress(quest, null, value);
				read = true;
			}

			// A spellbook preview is moot once the player actually switches books.
			if (varbitId == CapabilitySources.SPELLBOOK_VARBIT)
			{
				farmingPlanner.setSpellbookPreview(null);
			}

			// Re-read the pouch so pouched runes count toward rune counts.
			if (RunePouch.isContentVarbit(varbitId))
			{
				updateRunePouch();
				read = true;
			}

			// A saved Nexus slot taking a value proves that destination attuned, except in a
			// house not known to be the player's, whose own Nexus may be what wrote it.
			if (PortalNexus.isSlot(varbitId))
			{
				if (value != 0 && !houseWatch.isInOtherHouse())
				{
					farmingPlanner.nexusAttuned(Set.of(PortalNexus.destination(value)));
				}
				read = true;
			}
		}

		int varpId = event.getVarpId();
		String quest = QuestStages.BY_VARP.get(varpId);
		if (quest != null)
		{
			stateEngine.onQuestProgress(quest, null, client.getVarpValue(varpId));
			read = true;
		}
		if (COOLDOWN_VARPS.contains(varpId))
		{
			stateEngine.onVarpValueChanged(varpId, client.getVarpValue(varpId));
			read = true;
		}

		// Patch varbits are region-relative and polled in handleFarming(). Any other var
		// changing still re-plans, so the plan's countdowns follow the game.
		if (!read)
		{
			stateEngine.markStale();
		}
	}

	/** Re-reads the rune pouch contents from its varbits. Client thread. */
	private void updateRunePouch()
	{
		EnumComposition runeEnum = client.getEnum(EnumID.RUNEPOUCH_RUNE);
		if (runeEnum == null)
		{
			return;
		}
		engine.onRunePouchChanged(RunePouch.read(client::getVarbitValue, runeEnum::getIntValue));
	}

	// ---------------------------------------------------------------
	// Containers
	// ---------------------------------------------------------------

	@Subscribe
	public void onItemContainerChanged(ItemContainerChanged event)
	{
		if (engine == null || !loginReady)
		{
			return;
		}

		int containerId = event.getContainerId();
		Item[] items = event.getItemContainer().getItems();
		if (containerId == InventoryID.INV)
		{
			handleInventoryChanged(items);
		}
		else if (containerId == InventoryID.WORN)
		{
			handleEquipmentChanged(items);
		}
		else if (containerId == InventoryID.BANK)
		{
			readIfMoved(items, previousBankHash, h -> previousBankHash = h, engine::onBankChanged);
		}
		else if (containerId == InventoryID.SEED_VAULT)
		{
			readSeedVault(items, "its container change");
		}
	}

	/**
	 * Hands a container's contents to {@code read} if they moved since {@code previous}, the
	 * hash they had then, so a reopen with nothing moved is a no-op. The new hash is
	 * remembered before the read, so contents a read throws on are not read again until they
	 * move.
	 */
	private void readIfMoved(Item[] items, int previous, IntConsumer remember, Consumer<List<ItemStack>> read)
	{
		int hash = 1;
		for (Item item : items)
		{
			if (item.getId() != -1)
			{
				hash = 31 * hash + item.getId();
				hash = 31 * hash + item.getQuantity();
			}
		}
		if (hash != previous)
		{
			remember.accept(hash);
			read.accept(toItemStacks(items));
		}
	}

	/**
	 * Takes the vault's contents if they moved since the last read.
	 *
	 * @param source which path read them, for the debug log
	 */
	private void readSeedVault(Item[] items, String source)
	{
		readIfMoved(items, previousSeedVaultHash, h -> previousSeedVaultHash = h, stacks ->
		{
			log.debug("Seed vault read from {}: {} stacks", source, stacks.size());
			engine.onSeedVaultChanged(stacks);
		});
	}

	private void handleInventoryChanged(Item[] items)
	{
		if (Arrays.equals(previousInventory, items))
		{
			return;
		}
		previousInventory = items.clone();

		List<ItemStack> itemStacks = toItemStacks(items);

		// Infers bank deposits while the deposit box is open, by diffing the inventory against
		// its snapshot from when the box opened or the previous inference. Before updating the
		// inventory, so the bank updates in the same tick.
		if (depositBoxInventorySnapshot != null)
		{
			Map<Integer, ItemStack> current = byItem(itemStacks);

			// Items that decreased were deposited
			List<ItemStack> deposited = new ArrayList<>();
			for (ItemStack had : depositBoxInventorySnapshot.values())
			{
				ItemStack left = current.get(had.getUnnotedId());
				int have = left == null ? 0 : left.getQuantity();
				if (have < had.getQuantity())
				{
					deposited.add(new ItemStack(had.getUnnotedId(), had.getQuantity() - have, had.getName()));
				}
			}

			if (!deposited.isEmpty())
			{
				log.debug("Deposit box inference: {} item type(s) deposited", deposited.size());
				engine.onDepositInferred(deposited);
			}

			depositBoxInventorySnapshot = current;
		}

		engine.onInventoryChanged(itemStacks);
	}

	private void handleEquipmentChanged(Item[] items)
	{
		int[] currentIds = new int[EQUIPMENT_SLOT_INDICES.length];
		for (int i = 0; i < EQUIPMENT_SLOT_INDICES.length; i++)
		{
			int slotIdx = EQUIPMENT_SLOT_INDICES[i];
			currentIds[i] = slotIdx < items.length ? items[slotIdx].getId() : -1;
		}
		if (Arrays.equals(previousEquipmentIds, currentIds))
		{
			return;
		}
		previousEquipmentIds = currentIds;

		engine.onEquipmentChanged(readEquipment(items));
	}

	/** The worn items by slot, each named from its item composition. */
	private Map<EquipmentSlot, ItemStack> readEquipment(Item[] items)
	{
		Map<EquipmentSlot, ItemStack> equipment = new EnumMap<>(EquipmentSlot.class);
		for (int i = 0; i < EQUIPMENT_SLOTS.length; i++)
		{
			int slotIdx = EQUIPMENT_SLOT_INDICES[i];
			if (slotIdx < items.length && items[slotIdx].getId() != -1)
			{
				ItemComposition comp = itemManager.getItemComposition(items[slotIdx].getId());
				equipment.put(EQUIPMENT_SLOTS[i], new ItemStack(items[slotIdx].getId(), 1, comp.getName()));
			}
		}
		return equipment;
	}

	/**
	 * Occupied slots as item stacks. Bank placeholders pass through as themselves with
	 * quantity 0, which counts as nothing.
	 *
	 * <p>A note keeps its own id beside the item it stands for. A noted sapling cannot be
	 * planted, so it must not count as one, while a farmer takes a noted fee and the planner
	 * asks for that note by its id. Only the bag holds notes: the bank and the vault un-note
	 * what goes in.
	 */
	private List<ItemStack> toItemStacks(Item[] items)
	{
		List<ItemStack> itemStacks = new ArrayList<>();
		for (Item slot : items)
		{
			if (slot.getId() != -1)
			{
				// The item's canonical form: a noted item's un-noted base, otherwise the item
				// itself. A composition's id is the id it was asked for, so a note's base id is
				// the one its linked composition carries.
				//
				// A bank placeholder passes through unresolved. Its id must reach the bank
				// snapshot unchanged: the seed box and rune pouch are looked for in the bank by
				// id regardless of quantity, so a resolved placeholder would read as a
				// container the player still owns.
				ItemComposition item = itemManager.getItemComposition(slot.getId());
				int noteOf = 0;
				if (item.getNote() != -1)
				{
					item = itemManager.getItemComposition(item.getLinkedNoteId());
					noteOf = item.getId();
				}
				itemStacks.add(new ItemStack(slot.getId(), slot.getQuantity(), item.getName(), noteOf));
				// The name against its id, so a later chat line naming the item resolves to an
				// id; see itemIdsByName. Placeholders are skipped: a bank placeholder reports
				// the real item's name with its own id, which would overwrite a good entry with
				// an id the player owns none of.
				if (item.getPlaceholderTemplateId() == -1 && item.getName() != null && !item.getName().isEmpty())
				{
					itemIdsByName.put(item.getName().toLowerCase(Locale.ROOT), item.getId());
				}
			}
		}
		return itemStacks;
	}

	// ---------------------------------------------------------------
	// Interfaces and objects: the deposit box, the house, the Portal Nexus
	// ---------------------------------------------------------------

	@Subscribe
	public void onWidgetLoaded(WidgetLoaded event)
	{
		int group = event.getGroupId();
		if (group == InterfaceID.BANK_DEPOSITBOX)
		{
			depositBoxInventorySnapshot = byItem(toItemStacks(containerItems(InventoryID.INV)));
		}
		else if (group == InterfaceID.POH_LOADING && engine != null && loginReady)
		{
			String decided = houseWatch.houseLoading(HouseWatch.isSoloIronman(client.getVarbitValue(VarbitID.IRONMAN)),
				client.getVarbitValue(VarbitID.POH_BUILDING_MODE) == 1, client.getTickCount());
			log.debug("Loading a house: {}", decided);
		}
		else if (group == InterfaceID.TELENEXUS_TELEPORT || group == InterfaceID.TELENEXUS)
		{
			readNexus(false);
		}
		else if (group == InterfaceID.SEED_VAULT)
		{
			seedVaultCheckIn = 2;
		}
	}

	/**
	 * Reads the whole Portal Nexus while its teleport menu or its configure screen is open in
	 * the player's own house, where a slot reading zero is a real empty slot. Both draw from
	 * the slot varbits, and the configure screen redraws as they arrive, so every slot reading
	 * zero as the interface opens may be slots not yet sent. Anyone else's Nexus teaches nothing.
	 *
	 * @param settled whether the slots have had time to arrive, so an empty read is believed
	 */
	private void readNexus(boolean settled)
	{
		FarmingPlanner farmingPlanner = planner;
		if (engine == null || farmingPlanner == null || !loginReady || !houseWatch.isInOwnHouse())
		{
			return;
		}
		Set<Integer> destinations = PortalNexus.fullRead(this::varbitOrZero);
		if (destinations.isEmpty() && !settled)
		{
			// The interface loads before its tick, so three counts two full ticks.
			nexusCheckIn = 3;
			return;
		}
		log.debug("Portal Nexus read in full: destinations {}", destinations);
		farmingPlanner.nexusRead(destinations, Instant.now().getEpochSecond());
	}

	/** Every spawned object, for the house scan. Cheap while no scene is loading. */
	@Subscribe
	public void onGameObjectSpawned(GameObjectSpawned event)
	{
		houseWatch.objectSpawned(event.getGameObject().getId());
	}

	/** Wall decorations, for the house scan: the mounted jewellery hangs on walls. */
	@Subscribe
	public void onDecorativeObjectSpawned(DecorativeObjectSpawned event)
	{
		houseWatch.objectSpawned(event.getDecorativeObject().getId());
	}

	@Subscribe
	public void onWidgetClosed(WidgetClosed event)
	{
		// Farming offset learning must skip the tick after any modal closes: patch varbits
		// resume mid-tick and would read as a phantom growth tick.
		if (event.getModalMode() != WidgetModalMode.NON_MODAL)
		{
			lastModalCloseTick = client.getTickCount();
		}

		if (event.getGroupId() == InterfaceID.BANK_DEPOSITBOX)
		{
			depositBoxInventorySnapshot = null;
		}
	}

	/** A container's items, or none when the client holds no such container. */
	private Item[] containerItems(int containerId)
	{
		ItemContainer container = client.getItemContainer(containerId);
		return container != null ? container.getItems() : new Item[0];
	}

	/** Stacks of one item, notes and all, summed under its un-noted id, the one the bank holds. */
	private static Map<Integer, ItemStack> byItem(List<ItemStack> stacks)
	{
		return stacks.stream().collect(Collectors.toMap(ItemStack::getUnnotedId, stack -> stack,
			(a, b) -> a.withQuantity(a.getQuantity() + b.getQuantity())));
	}

	// ---------------------------------------------------------------
	// Menu clicks: Ardougne cloak teleports and ways into a house
	// ---------------------------------------------------------------

	@Subscribe
	public void onMenuOptionClicked(MenuOptionClicked event)
	{
		if (engine == null || !loginReady)
		{
			return;
		}

		// Whose house a click leads into. The "Loading house" interface spends it. The clicked
		// dialog option's line goes with it, or null when the click was no dialog option.
		Widget dialog = event.getMenuAction() == MenuAction.WIDGET_CONTINUE ? event.getWidget() : null;
		houseWatch.entryClicked(event.getParam1() == InterfaceID.Fairyrings.CONFIRM
			? HouseEntry.dialled(client.getVarbitValue(VarbitID.FAIRYRING_1), client.getVarbitValue(VarbitID.FAIRYRING_2),
				client.getVarbitValue(VarbitID.FAIRYRING_3))
			: HouseEntry.of(clickKind(event.getMenuAction()),
				event.getMenuOption(), event.getMenuTarget(), dialog != null ? dialog.getText() : null), client.getTickCount());

		// Only armed here. The tick handler confirms whether the teleport happened.
		if (ArdougneFarmTeleportWatch.isFarmTeleportOption(event.getMenuOption())
			&& ArdougneFarmTeleportWatch.isCloak(clickedItemId(event)))
		{
			WorldPoint from = playerLocation();
			if (from != null)
			{
				ardougneFarmTeleport.clicked(client.getTickCount(), from.getX(), from.getY());
			}
		}
	}

	/**
	 * A dialog option or a travel menu's row chosen with a key. The game runs this script for
	 * it and sends no menu click, so the house portal's "Go to your house" and the spirit
	 * tree's "Your house" are read here, before the script overwrites the line's text. Any
	 * component's line is read, as any clicked line is.
	 */
	@Subscribe
	public void onScriptPreFired(ScriptPreFired event)
	{
		if (event.getScriptId() != ScriptID.CHATBOX_KEYINPUT_MATCHED || engine == null || !loginReady)
		{
			return;
		}
		// The script's six integer arguments top the stack: the component, then its child.
		int[] stack = client.getIntStack();
		int at = client.getIntStackSize() - 6;
		if (at < 0 || stack[at + 1] < 0)
		{
			return;
		}
		Widget options = client.getWidget(stack[at]);
		Widget line = options == null ? null : options.getChild(stack[at + 1]);
		if (line != null)
		{
			houseWatch.entryClicked(HouseEntry.of(HouseEntry.Click.DIALOG, null, null, line.getText()), client.getTickCount());
		}
	}

	/** The kind of menu entry a click was, as {@link HouseEntry} tells house entries apart. */
	private static HouseEntry.Click clickKind(MenuAction action)
	{
		if (action == null)
		{
			return HouseEntry.Click.OTHER;
		}
		switch (action)
		{
			case GAME_OBJECT_FIRST_OPTION:
			case GAME_OBJECT_SECOND_OPTION:
			case GAME_OBJECT_THIRD_OPTION:
			case GAME_OBJECT_FOURTH_OPTION:
			case GAME_OBJECT_FIFTH_OPTION:
				return HouseEntry.Click.OBJECT;
			case WIDGET_CONTINUE:
				return HouseEntry.Click.DIALOG;
			default:
				return HouseEntry.Click.OTHER;
		}
	}

	/**
	 * The item a menu click was made on, whether it is being carried or worn.
	 *
	 * <p>{@code MenuOptionClicked.getItemId()} answers only for inventory item ops. A worn
	 * item's op carries no item id, so it is read off the equipment widget, as RuneLite's
	 * {@code MenuEntrySwapperPlugin} does. Most cloak teleports are made from the worn slot.
	 *
	 * @return the item id, or -1 when the click was not on an item
	 */
	private static int clickedItemId(MenuOptionClicked event)
	{
		int itemId = event.getItemId();
		if (itemId != -1)
		{
			return itemId;
		}
		Widget widget = event.getMenuEntry().getWidget();
		if (widget == null || WidgetUtil.componentToInterface(widget.getId()) != InterfaceID.WORNITEMS)
		{
			return -1;
		}
		// The slot widget holds the item in child 1.
		Widget child = widget.getChild(1);
		return child != null ? child.getItemId() : -1;
	}
}
