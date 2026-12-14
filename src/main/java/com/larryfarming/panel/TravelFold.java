package com.larryfarming.panel;

import com.larryfarming.snapshot.FarmingAdvice;
import com.larryfarming.snapshot.FarmingSettingGroup;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiConsumer;

/**
 * The side panel's travel fold: the two longest-run sliders, then one on/off square per
 * travel method, in a fixed order, in shut folds such as "Jewellery: 4 of 14" that count what
 * the player owns. Off means never use it, on any route, or for a combination rune, never take
 * it from the bank. A method the player has nothing for draws grey and still switches.
 *
 * <p>When nothing switched on and owned reaches a fairy ring, while the network itself is
 * open, the header turns amber and says so, readable with the fold shut.
 *
 * <p>The squares are rebuilt only when the advice's answer moves, so a refresh arriving
 * before a click's re-plan leaves the click on screen. Nothing here wraps, so a rebuild
 * cannot flicker.
 */
class TravelFold extends Fold
{
	/**
	 * Appended while nothing the player uses reaches a ring, so a shut fold still says so.
	 * It names the rings: the fold holds every travel method, and most still work. The
	 * settings header repeats it, so it reads with both folds shut.
	 */
	static final String BLOCKED = ": no way to a fairy ring";

	private final BiConsumer<String, String> send;

	/**
	 * Keyed on the groups, the icons and the run sliders, so a provider arriving later
	 * redraws the squares.
	 */
	private final RebuildGuard guard = new RebuildGuard();

	/**
	 * One shut fold per group, by its caption. Kept across rebuilds, so a square's click
	 * re-plans without shutting the group the player opened to make it.
	 */
	private final Map<String, Fold> groupFolds = new HashMap<>();

	/** @param send receives each switched square as its config key and new value */
	TravelFold(BiConsumer<String, String> send)
	{
		super("Travel");
		this.send = send;
		setVisible(false);
	}

	/** Draws the fold's squares from the advice. Hidden for advice without them. */
	void show(FarmingAdvice advice, IconProvider icons)
	{
		List<FarmingSettingGroup> groups = PanelText.listOf(advice.getTravelGroups());
		setVisible(!groups.isEmpty());
		if (groups.isEmpty())
		{
			return;
		}
		// The header's text and colour are set in place: a one-line label cannot flicker.
		warn(advice.isFairyRingBlocked(), BLOCKED);
		if (!guard.shouldRebuild(Arrays.asList(groups, icons, advice.getLongestRuns())))
		{
			return;
		}

		content().removeAll();
		advice.getLongestRuns().forEach(run -> content().add(SettingRow.of(run, send)));
		for (FarmingSettingGroup group : groups)
		{
			Fold fold = groupFolds.computeIfAbsent(group.getLabel(), Fold::new);
			long owned = group.getChoices().stream().filter(choice -> !choice.isMissing()).count();
			fold.setHeader(": " + owned + " of " + group.getChoices().size(), PanelColors.HEADER);
			fold.content().removeAll();
			fold.content().add(SettingGrid.toggles(group.getChoices(), icons, send));
			content().add(fold);
		}
		content().revalidate();
		content().repaint();
	}
}
