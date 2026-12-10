package com.larryfarming;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.model.*;
import com.larryfarming.persistence.ConfigStore;
import java.util.*;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

/**
 * Reads the saved farming settings into the preferences the planner works on, and writes
 * the ones the side panel changes.
 *
 * <p>Every key comes from {@link FarmingKeys}. An unsaved key reads as the default, so the
 * defaults live in {@link com.larryfarming.farming.model.Preset#DEFAULT} alone.
 *
 * <p>Values are config strings. A patch pick holds a {@link Crop} name or
 * {@link FarmingKeys#OFF}, the favourite herb a herb's {@link Crop} name or
 * {@link FarmingKeys#NO_FAVOURITE}, the two compost thresholds and the two longest-run
 * limits a whole number, and every other key "true" or "false".
 */
final class ConfiguredCrops
{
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
		return key != null && FarmingKeys.all().contains(key);
	}

	static FarmingPreferences from(ConfigStore store)
	{
		if (store == null)
		{
			return FarmingPreferences.defaults();
		}
		return read(key -> store.getConfiguration(LarryConfig.GROUP, key));
	}

	private static FarmingPreferences read(UnaryOperator<String> saved)
	{
		FarmingPreferences defaults = FarmingPreferences.defaults();
		Set<Crop> enabled = EnumSet.noneOf(Crop.class);
		for (Map.Entry<Crop, String> tick : FarmingKeys.CROPS.entrySet())
		{
			if (read(saved, tick.getValue(), defaults.allows(tick.getKey())))
			{
				enabled.add(tick.getKey());
			}
		}
		Set<TravelMethod> off = EnumSet.noneOf(TravelMethod.class);
		for (TravelMethod method : TravelMethod.values())
		{
			// The shared tablet switch, while saved off, holds every tablet off, the Salve graveyard
			// tablet's saved switch included, until the player switches a tablet.
			boolean shared = method.getGroup() != TravelMethod.Group.TABLETS || read(saved, FarmingKeys.TELEPORT_TABLETS, true);
			if (!shared || !read(saved, method.getKey(), defaults.uses(method)))
			{
				off.add(method);
			}
		}
		Set<String> sitesOff = new HashSet<>();
		for (String site : FarmingKeys.SITES)
		{
			if (!read(saved, site, defaults.visits(site)))
			{
				sitesOff.add(site);
			}
		}
		Set<Capability> declared = EnumSet.noneOf(Capability.class);
		for (HouseItem item : HouseItem.all())
		{
			if (read(saved, item.getKey(), defaults.declares(item)))
			{
				declared.add(item.getCapability());
			}
		}
		Map<String, Crop> picks = new HashMap<>();
		Set<String> forCompost = new HashSet<>();
		Set<String> chosen = new HashSet<>();
		for (PatchPick pick : FarmingKeys.PICKS.values())
		{
			String site = pick.getSite();
			String value = saved.apply(pick.getKey());
			// While the patch's own key is unsaved, its crop switches set it once any of them
			// is saved away from the default: it plants the first switch on, saved or default.
			// A settings profile saves every key at its default, which is no choice of the
			// player's.
			boolean switched = false;
			Crop switchedOn = null;
			for (Crop option : pick.getSwitches())
			{
				boolean on = read(saved, FarmingKeys.CROPS.get(option), defaults.allows(option));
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
			// A crop a switch chooses is planted every run, so it is not for compost.
			if (pick.getCompostKey() != null && read(saved, pick.getCompostKey(), defaults.plantsForCompost(site) && !switched))
			{
				forCompost.add(site);
			}
		}
		String favourite = saved.apply(FarmingKeys.FAVOURITE_HERB);
		return defaults.toBuilder().picks(picks).forCompost(forCompost).picksChosen(chosen).enabled(enabled).picksFruitInPassing(read(saved, FarmingKeys.PICK_FRUIT_IN_PASSING,
				defaults.picksFruitInPassing())).travelOff(off).sitesOff(sitesOff).houseDeclared(declared)
			// The preferences drop a name that is no herb choice.
			.favouriteHerb(favourite == null ? defaults.favouriteHerb() : Crop.named(favourite))
			.plantsBestSeedsEverywhere(read(saved, FarmingKeys.BEST_SEEDS_EVERYWHERE, defaults.plantsBestSeedsEverywhere()))
			.herbRunFirst(read(saved, FarmingKeys.HERB_RUN_FIRST, defaults.herbRunFirst()))
			.waitsForEveryPatch(read(saved, FarmingKeys.WAIT_FOR_EVERY_PATCH, defaults.waitsForEveryPatch()))
			.fruitTreesWaitForSaplings(read(saved, FarmingKeys.FRUIT_TREES_WAIT_FOR_SAPLINGS, defaults.fruitTreesWaitForSaplings()))
			.replantsGrownTrees(read(saved, FarmingKeys.REPLANT_GROWN_TREES, defaults.replantsGrownTrees()))
			.levelWaits(FarmingKeys.LEVEL_WAITS.keySet().stream()
				.filter(run -> read(saved, FarmingKeys.LEVEL_WAITS.get(run), defaults.levelWaits().contains(run)))
				.collect(Collectors.toSet()))
			.compostsWithFertileSoil(read(saved, FarmingKeys.COMPOST_WITH_FERTILE_SOIL, defaults.compostsWithFertileSoil()))
			.makeCompostBelow(readNumber(saved, FarmingKeys.MAKE_COMPOST_BELOW, defaults.makeCompostBelow()))
			.stopCompostAt(readNumber(saved, FarmingKeys.STOP_COMPOST_AT, defaults.stopCompostAt()))
			.longestRunSeconds(readNumber(saved, FarmingKeys.LONGEST_RUN_SECONDS, defaults.longestRunSeconds()))
			.longestTreeRunSeconds(readNumber(saved, FarmingKeys.LONGEST_TREE_RUN_SECONDS, defaults.longestTreeRunSeconds())).build();
	}

	/** A saved whole number, or the default when it is unsaved or not a number. */
	private static int readNumber(UnaryOperator<String> saved, String key, int unsaved)
	{
		try
		{
			// An unsaved key reads null, which parseInt rejects like any other non-number.
			return Integer.parseInt(saved.apply(key));
		}
		catch (NumberFormatException ex)
		{
			return unsaved;
		}
	}

	/**
	 * Sets every farming setting named here to its value, writing only those that differ:
	 * each write posts a {@code ConfigChanged}. A key outside {@link FarmingKeys} is ignored.
	 *
	 * @return how many settings were written
	 */
	static int apply(ConfigStore store, Map<String, String> values)
	{
		if (store == null)
		{
			return 0;
		}
		Map<String, String> current = valuesOf(from(store));
		// The preferences hold no value of their own for the shared tablet switch.
		current.put(FarmingKeys.TELEPORT_TABLETS, String.valueOf(sharedTabletsOn(store)));
		int written = 0;
		for (Map.Entry<String, String> setting : values.entrySet())
		{
			if (isCropKey(setting.getKey()) && setting.getValue() != null && !setting.getValue().equals(current.get(setting.getKey())))
			{
				store.setConfiguration(LarryConfig.GROUP, setting.getKey(), setting.getValue());
				written++;
			}
		}
		return written;
	}

	/** The value each farming key holds under these preferences, for every key. */
	static Map<String, String> valuesOf(FarmingPreferences prefs)
	{
		Map<String, String> values = new HashMap<>();
		for (Map.Entry<Crop, String> tick : FarmingKeys.CROPS.entrySet())
		{
			values.put(tick.getValue(), String.valueOf(prefs.allows(tick.getKey())));
		}
		for (TravelMethod method : TravelMethod.values())
		{
			values.put(method.getKey(), String.valueOf(prefs.uses(method)));
		}
		// Each tablet's own switch says what it holds, so the shared tablet switch is written on.
		values.put(FarmingKeys.TELEPORT_TABLETS, "true");
		for (String site : FarmingKeys.SITES)
		{
			values.put(site, String.valueOf(prefs.visits(site)));
		}
		for (HouseItem item : HouseItem.all())
		{
			values.put(item.getKey(), String.valueOf(prefs.declares(item)));
		}
		for (PatchPick pick : FarmingKeys.PICKS.values())
		{
			Crop crop = prefs.picks().get(pick.getSite());
			values.put(pick.getKey(), crop == null ? FarmingKeys.OFF : crop.name());
			if (pick.getCompostKey() != null)
			{
				values.put(pick.getCompostKey(), String.valueOf(prefs.plantsForCompost(pick.getSite())));
			}
		}
		values.put(FarmingKeys.PICK_FRUIT_IN_PASSING, String.valueOf(prefs.picksFruitInPassing()));
		Crop favourite = prefs.favouriteHerb();
		values.put(FarmingKeys.FAVOURITE_HERB, favourite == null ? FarmingKeys.NO_FAVOURITE : favourite.name());
		values.put(FarmingKeys.BEST_SEEDS_EVERYWHERE, String.valueOf(prefs.plantsBestSeedsEverywhere()));
		values.put(FarmingKeys.HERB_RUN_FIRST, String.valueOf(prefs.herbRunFirst()));
		values.put(FarmingKeys.WAIT_FOR_EVERY_PATCH, String.valueOf(prefs.waitsForEveryPatch()));
		values.put(FarmingKeys.FRUIT_TREES_WAIT_FOR_SAPLINGS, String.valueOf(prefs.fruitTreesWaitForSaplings()));
		values.put(FarmingKeys.REPLANT_GROWN_TREES, String.valueOf(prefs.replantsGrownTrees()));
		FarmingKeys.LEVEL_WAITS.forEach((run, key) -> values.put(key, String.valueOf(prefs.levelWaits().contains(run))));
		values.put(FarmingKeys.COMPOST_WITH_FERTILE_SOIL, String.valueOf(prefs.compostsWithFertileSoil()));
		values.put(FarmingKeys.MAKE_COMPOST_BELOW, String.valueOf(prefs.makeCompostBelow()));
		values.put(FarmingKeys.STOP_COMPOST_AT, String.valueOf(prefs.stopCompostAt()));
		values.put(FarmingKeys.LONGEST_RUN_SECONDS, String.valueOf(prefs.longestRunSeconds()));
		values.put(FarmingKeys.LONGEST_TREE_RUN_SECONDS, String.valueOf(prefs.longestTreeRunSeconds()));
		return values;
	}

	/** Whether the shared tablet switch is on; unsaved, it is. */
	private static boolean sharedTabletsOn(ConfigStore store)
	{
		return read(key -> store.getConfiguration(LarryConfig.GROUP, key), FarmingKeys.TELEPORT_TABLETS, true);
	}

	private static boolean read(UnaryOperator<String> saved, String key, boolean unsaved)
	{
		String value = saved.apply(key);
		return value == null ? unsaved : Boolean.parseBoolean(value);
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
		if (store == null || !isCropKey(key) || value == null)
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
		for (Map.Entry<String, String> write : writes.entrySet())
		{
			store.setConfiguration(LarryConfig.GROUP, write.getKey(), write.getValue());
		}
		return true;
	}

}
