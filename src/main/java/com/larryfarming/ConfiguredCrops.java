package com.larryfarming;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.model.*;
import com.larryfarming.persistence.ConfigStore;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Reads the saved farming settings into the preferences the planner works on, and writes
 * the ones the side panel changes.
 *
 * <p>Every key comes from {@link FarmingKeys}. An unsaved key reads as the default, so the
 * defaults live in {@link com.larryfarming.farming.model.Preset#DEFAULT} alone.
 *
 * <p>Values are config strings. A patch pick holds a {@link Crop} name or
 * {@link FarmingKeys#OFF}, the favourite herb and the herb to plant ahead each a herb's
 * {@link Crop} name or {@link FarmingKeys#NO_FAVOURITE}, the two compost thresholds, the
 * two longest-run limits and the seconds a teleport must save a whole number, and every
 * other key "true" or "false".
 */
final class ConfiguredCrops
{
	/** Every key a farming setting is saved under. */
	private static final Set<String> KEYS = valuesOf(FarmingPreferences.defaults()).keySet();

	private ConfiguredCrops()
	{
	}

	/**
	 * Whether this changed setting is one the farm-run planner cares about.
	 *
	 * <p>The plugin saves its own state into the same config group, so a listener matching
	 * on the group alone would re-plan on every save.
	 */
	static boolean isCropKey(String key)
	{
		return KEYS.contains(key);
	}

	static FarmingPreferences from(ConfigStore store)
	{
		FarmingPreferences defaults = FarmingPreferences.defaults();
		Map<String, String> values = valuesOf(defaults);
		values.replaceAll((key, unsaved) -> Objects.requireNonNullElse(store.getConfiguration(key), unsaved));
		// The shared tablet switch, while saved off, holds every tablet off, the Salve graveyard
		// tablet's saved switch included, until the player switches a tablet.
		Set<TravelMethod> off = Arrays.stream(TravelMethod.values()).filter(method -> !isOn(values, method.getKey())
			|| (method.getGroup() == TravelMethod.Group.TABLETS && !isOn(values, FarmingKeys.TELEPORT_TABLETS))).collect(Collectors.toSet());
		Set<String> sitesOff = FarmingKeys.SITES.stream().filter(site -> !isOn(values, site)).collect(Collectors.toSet());
		Set<Capability> declared = HouseItem.all().stream().filter(item -> isOn(values, item.getKey()))
			.map(HouseItem::getCapability).collect(Collectors.toSet());
		Map<String, Crop> picks = new HashMap<>();
		Set<String> forCompost = new HashSet<>();
		Set<String> chosen = new HashSet<>();
		for (PatchPick pick : FarmingKeys.PICKS.values())
		{
			String site = pick.getSite();
			String value = store.getConfiguration(pick.getKey());
			// While the patch's own key is unsaved, its crop switches set it once any of them
			// is saved away from the default: it plants the first switch on, saved or default.
			// A settings profile saves every key at its default, which is no choice of the
			// player's.
			boolean switched = false;
			Crop switchedOn = null;
			for (Crop option : pick.getSwitches())
			{
				boolean on = isOn(values, FarmingKeys.CROPS.get(option));
				switched |= value == null && on != defaults.allows(option);
				switchedOn = switchedOn == null && on ? option : switchedOn;
			}
			// OFF, or a name no crop has, plants nothing. Only a pick away from the preset's is the
			// player's choice: resetting to the preset saves every pick at its default.
			Crop crop = switched ? switchedOn : value != null ? Crop.named(value) : defaults.pickAt(site);
			picks.put(site, crop);
			if (crop != defaults.pickAt(site))
			{
				chosen.add(site);
			}
			// A crop a switch chooses is planted every run, so it is for compost only when saved as such.
			if (pick.getCompostKey() != null && isOn(values, pick.getCompostKey())
				&& (!switched || store.getConfiguration(pick.getCompostKey()) != null))
			{
				forCompost.add(site);
			}
		}
		return defaults.toBuilder().picks(picks).forCompost(forCompost).picksChosen(chosen).enabled(thoseOn(values, FarmingKeys.CROPS))
			.picksFruitInPassing(isOn(values, FarmingKeys.PICK_FRUIT_IN_PASSING)).travelOff(off).sitesOff(sitesOff).houseDeclared(declared)
			// The preferences drop a name that is no herb choice.
			.favouriteHerb(Crop.named(values.get(FarmingKeys.FAVOURITE_HERB)))
			.plantsBestSeedsEverywhere(isOn(values, FarmingKeys.BEST_SEEDS_EVERYWHERE))
			.herbRunFirst(isOn(values, FarmingKeys.HERB_RUN_FIRST))
			.waitsForEveryPatch(isOn(values, FarmingKeys.WAIT_FOR_EVERY_PATCH))
			.fruitTreesWaitForSaplings(isOn(values, FarmingKeys.FRUIT_TREES_WAIT_FOR_SAPLINGS))
			.replantsGrownTrees(isOn(values, FarmingKeys.REPLANT_GROWN_TREES))
			.replantsBushes(isOn(values, FarmingKeys.REPLANT_BUSHES))
			.packsPlainHerbSack(isOn(values, FarmingKeys.PACK_PLAIN_HERB_SACK))
			.plantsLowerTrees(isOn(values, FarmingKeys.REPLANT_WITH_LOWER_TREES))
			.paysToClearTrees(isOn(values, FarmingKeys.PAY_TO_CLEAR_TREES))
			.preplantsGuildHerb(isOn(values, FarmingKeys.PREPLANT_GUILD_HERB))
			.clearsForContracts(isOn(values, FarmingKeys.CLEAR_FOR_CONTRACTS))
			.boostsWithGardenPie(isOn(values, FarmingKeys.BOOST_WITH_GARDEN_PIE))
			// The preferences drop a name that is no pre-plant herb.
			.preplantHerb(Crop.named(values.get(FarmingKeys.PREPLANT_HERB)))
			.levelWaits(thoseOn(values, FarmingKeys.LEVEL_WAITS))
			.paysFarmers(thoseOn(values, FarmingKeys.PAYS))
			.compostsWithFertileSoil(isOn(values, FarmingKeys.COMPOST_WITH_FERTILE_SOIL))
			.makeCompostBelow(readNumber(store, FarmingKeys.MAKE_COMPOST_BELOW, defaults.makeCompostBelow()))
			.stopCompostAt(readNumber(store, FarmingKeys.STOP_COMPOST_AT, defaults.stopCompostAt()))
			.longestRunSeconds(readNumber(store, FarmingKeys.LONGEST_RUN_SECONDS, defaults.longestRunSeconds()))
			.longestTreeRunSeconds(readNumber(store, FarmingKeys.LONGEST_TREE_RUN_SECONDS, defaults.longestTreeRunSeconds()))
			.teleportSavesSeconds(readNumber(store, FarmingKeys.TELEPORT_SAVES_SECONDS, defaults.teleportSavesSeconds())).build();
	}

	/** The crops or runs whose switch is on. */
	private static <K> Set<K> thoseOn(Map<String, String> values, Map<K, String> switches)
	{
		return switches.keySet().stream().filter(key -> isOn(values, switches.get(key))).collect(Collectors.toSet());
	}

	private static boolean isOn(Map<String, String> values, String key)
	{
		return Boolean.parseBoolean(values.get(key));
	}

	/** A saved whole number, or the default when it is unsaved or not a number. */
	private static int readNumber(ConfigStore store, String key, int unsaved)
	{
		try
		{
			// An unsaved key reads null, which parseInt rejects like any other non-number.
			return Integer.parseInt(store.getConfiguration(key));
		}
		catch (NumberFormatException ex)
		{
			return unsaved;
		}
	}

	/**
	 * Sets every farming setting named here to its value, writing only those that differ:
	 * each write posts a {@code ConfigChanged}.
	 *
	 * @return how many settings were written
	 */
	static int apply(ConfigStore store, Map<String, String> values)
	{
		Map<String, String> current = valuesOf(from(store));
		// The preferences hold no value of their own for the shared tablet switch.
		current.put(FarmingKeys.TELEPORT_TABLETS, String.valueOf(sharedTabletsOn(store)));
		int written = 0;
		for (Map.Entry<String, String> setting : values.entrySet())
		{
			if (!setting.getValue().equals(current.get(setting.getKey())))
			{
				store.setConfiguration(setting.getKey(), setting.getValue());
				written++;
			}
		}
		return written;
	}

	/** The value each farming key holds under these preferences, for every key. */
	static Map<String, String> valuesOf(FarmingPreferences prefs)
	{
		Map<String, Object> values = new HashMap<>();
		FarmingKeys.CROPS.forEach((crop, key) -> values.put(key, prefs.allows(crop)));
		for (TravelMethod method : TravelMethod.values())
		{
			values.put(method.getKey(), prefs.uses(method));
		}
		// Each tablet's own switch says what it holds, so the shared tablet switch is written on.
		values.put(FarmingKeys.TELEPORT_TABLETS, true);
		for (String site : FarmingKeys.SITES)
		{
			values.put(site, prefs.visits(site));
		}
		for (HouseItem item : HouseItem.all())
		{
			values.put(item.getKey(), prefs.declares(item));
		}
		for (PatchPick pick : FarmingKeys.PICKS.values())
		{
			Crop crop = prefs.picks().get(pick.getSite());
			values.put(pick.getKey(), crop == null ? FarmingKeys.OFF : crop.name());
			if (pick.getCompostKey() != null)
			{
				values.put(pick.getCompostKey(), prefs.plantsForCompost(pick.getSite()));
			}
		}
		values.put(FarmingKeys.PICK_FRUIT_IN_PASSING, prefs.picksFruitInPassing());
		Crop favourite = prefs.favouriteHerb();
		values.put(FarmingKeys.FAVOURITE_HERB, favourite == null ? FarmingKeys.NO_FAVOURITE : favourite.name());
		values.put(FarmingKeys.BEST_SEEDS_EVERYWHERE, prefs.plantsBestSeedsEverywhere());
		values.put(FarmingKeys.HERB_RUN_FIRST, prefs.herbRunFirst());
		values.put(FarmingKeys.WAIT_FOR_EVERY_PATCH, prefs.waitsForEveryPatch());
		values.put(FarmingKeys.FRUIT_TREES_WAIT_FOR_SAPLINGS, prefs.fruitTreesWaitForSaplings());
		values.put(FarmingKeys.REPLANT_GROWN_TREES, prefs.replantsGrownTrees());
		values.put(FarmingKeys.REPLANT_BUSHES, prefs.replantsBushes());
		values.put(FarmingKeys.PACK_PLAIN_HERB_SACK, prefs.packsPlainHerbSack());
		values.put(FarmingKeys.REPLANT_WITH_LOWER_TREES, prefs.plantsLowerTrees());
		values.put(FarmingKeys.PAY_TO_CLEAR_TREES, prefs.paysToClearTrees());
		values.put(FarmingKeys.PREPLANT_GUILD_HERB, prefs.preplantsGuildHerb());
		values.put(FarmingKeys.CLEAR_FOR_CONTRACTS, prefs.clearsForContracts());
		values.put(FarmingKeys.BOOST_WITH_GARDEN_PIE, prefs.boostsWithGardenPie());
		values.put(FarmingKeys.PREPLANT_HERB, prefs.preplantHerb() == null ? FarmingKeys.NO_FAVOURITE : prefs.preplantHerb().name());
		FarmingKeys.LEVEL_WAITS.forEach((run, key) -> values.put(key, prefs.levelWaits().contains(run)));
		FarmingKeys.PAYS.forEach((run, key) -> values.put(key, prefs.paysFarmers().contains(run)));
		values.put(FarmingKeys.COMPOST_WITH_FERTILE_SOIL, prefs.compostsWithFertileSoil());
		values.put(FarmingKeys.MAKE_COMPOST_BELOW, prefs.makeCompostBelow());
		values.put(FarmingKeys.STOP_COMPOST_AT, prefs.stopCompostAt());
		values.put(FarmingKeys.LONGEST_RUN_SECONDS, prefs.longestRunSeconds());
		values.put(FarmingKeys.LONGEST_TREE_RUN_SECONDS, prefs.longestTreeRunSeconds());
		values.put(FarmingKeys.TELEPORT_SAVES_SECONDS, prefs.teleportSavesSeconds());
		Map<String, String> saved = new HashMap<>();
		values.forEach((key, value) -> saved.put(key, value.toString()));
		return saved;
	}

	/** Whether the shared tablet switch is on; unsaved, it is. */
	private static boolean sharedTabletsOn(ConfigStore store)
	{
		String shared = store.getConfiguration(FarmingKeys.TELEPORT_TABLETS);
		return shared == null || Boolean.parseBoolean(shared);
	}

	/**
	 * Saves a setting the side panel changed. Refuses any key outside {@link FarmingKeys},
	 * so the panel can write farming settings and nothing else in the group, such as saved
	 * progress.
	 *
	 * <p>The favourite herb and its tick move together. Picking an unticked herb as the
	 * favourite ticks it, and unticking the favourite leaves no favourite. Each pair is
	 * written in the order that never saves a favourite without its tick.
	 *
	 * <p>Each write posts a {@code ConfigChanged}, which re-plans the run.
	 *
	 * @return whether the value was written
	 */
	static boolean write(ConfigStore store, String key, String value)
	{
		if (!isCropKey(key) || value == null)
		{
			return false;
		}
		Map<String, String> writes = new LinkedHashMap<>();
		FarmingPreferences prefs = from(store);
		if (FarmingKeys.FAVOURITE_HERB.equals(key))
		{
			// An immutable list throws on a null lookup.
			Crop herb = Crop.named(value);
			if (herb != null && FarmingPreferences.HERB_CHOICES.contains(herb) && !prefs.allows(herb))
			{
				writes.put(FarmingKeys.CROPS.get(herb), "true");
			}
		}
		else if (prefs.favouriteHerb() != null && key.equals(FarmingKeys.CROPS.get(prefs.favouriteHerb())) && !Boolean.parseBoolean(value))
		{
			writes.put(FarmingKeys.FAVOURITE_HERB, FarmingKeys.NO_FAVOURITE);
		}
		if (!sharedTabletsOn(store))
		{
			// The first write turns the shared tablet switch on and saves what each tablet reads now as its own switch.
			for (TravelMethod tablet : TravelMethod.values())
			{
				if (tablet.getGroup() == TravelMethod.Group.TABLETS)
				{
					writes.put(tablet.getKey(), String.valueOf(prefs.uses(tablet)));
				}
			}
			writes.put(FarmingKeys.TELEPORT_TABLETS, "true");
		}
		writes.put(key, value);
		writes.forEach(store::setConfiguration);
		return true;
	}
}
