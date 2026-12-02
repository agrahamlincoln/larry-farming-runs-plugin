package com.larryfarming.panel;

import com.larryfarming.farming.engine.CropNames;
import com.larryfarming.snapshot.*;
import java.awt.*;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.List;
import java.util.function.*;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import javax.swing.*;
import javax.swing.border.Border;
import lombok.Setter;
import net.runelite.api.gameval.SpriteID;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;

/**
 * Walks the player through a farming run: every stop in the run's order, what to take,
 * and what to wear.
 *
 * <p>Read at a glance, never driven: the top of the panel follows the run on its own. On a
 * day with nothing due it shows when each run is ready; before setting off, the packing
 * list; once underway, the next stop. Set-and-forget controls sit in a shut fold at the
 * bottom.
 *
 * <p>Rows are an icon beside wrapping text on a GridBag, so text wraps to the sidebar width
 * instead of running off the edge.
 *
 * <p>Holds no reasoning of its own. The advisor decides teleports, seeds and gear before
 * the advice reaches this panel.
 */
public class FarmingPanel extends StretchPanel
{
	private static final Color COLOR_UNCERTAIN = ColorScheme.BRAND_ORANGE;
	private static final Color COLOR_SHORTFALL = ColorScheme.PROGRESS_ERROR_COLOR;
	/**
	 * The teleport icon size on a route line. The game draws spellbook sprites at 20px, and
	 * rescaling one blurs it (see {@link IconProvider#fitTo}).
	 */
	private static final int TRAVEL_ICON = 20;
	/** The game's item sprite width, used for a stop's crop icon. */
	private static final int ITEM_SPRITE_WIDTH = 36;
	/**
	 * Amber for every do-this line on a stop, matching the advisor infobox when a run is due.
	 * Not green, because green ({@code PROGRESS_COMPLETE_COLOR}) means "done" elsewhere in the
	 * panel.
	 */
	static final Color COLOR_DUE = new Color(255, 200, 50);

	/**
	 * The packing list's heading, shown only before the trip. Partway round, the bank row
	 * "Bank first" lists what is still missing, and "Next time you bank" what to put back,
	 * instead.
	 */
	private static final String CARRY_HEADING = "Take with you";

	/**
	 * The mood's tooltip while nothing is due and some run counts down, from the book On
	 * Leprechauns in the Prifddinas Grand Library. The panel's one piece of lore.
	 */
	static final String HUNGRY_PATIENCE = "They watch. They wait. But theirs is a hungry patience.";

	/** A {@code RunStatus} name, as the runs list carries them. */
	private static final String STATUS_PENDING = "PENDING";

	/** The settings fold's last control, which puts every setting back. */
	static final String RESET_LABEL = "Reset to the default route";

	private final JLabel titleLabel;
	/** Larry's face, name and the plugin version, at the top logged in or out. */
	private final BrandHeader brandHeader;
	/** The whole panel while no account is logged in. */
	private final LoggedOutCard loggedOutCard;
	private final SpellbookPicker spellbookPicker;
	/**
	 * The player's choice to draw skipped stops. Off by default because skipped stops
	 * outnumber the ones being walked. A day with nothing due follows it too: the runs list
	 * already says when each run is ready.
	 */
	private final JCheckBox showSkippedBox;
	/**
	 * Whether the banks the route passes are drawn. Separate from {@link #showSkippedBox}
	 * because an offered bank is available, not skipped. On by default: the rows are
	 * unnumbered and outside the stop count.
	 */
	private final JCheckBox showBanksBox;
	private final JTextArea respawnNote;
	private final JTextArea herbNote;

	/** When the next run is ready, on a day with nothing due. Re-worded in place. */
	private final JLabel nextRunLabel;

	/** The packing list's heading, with the spellbook chips at its right before the trip. */
	private final JPanel carryRow;
	private final JLabel carryHeading;
	/** The stores Larry has never looked in, above the grid they could change. */
	private final JTextArea lookOnceNote;
	/** The same line on a day with nothing due, above the runs it could bring due. */
	private final JTextArea lookOnceIdleNote;
	private final CarryView carryView;
	/** Under the packing grid: a band per later bank, over what that bank hands over. */
	private final JPanel laterContainer;

	/** Set for the length of a structural rebuild: whether the Later bands are on screen. */
	private boolean laterBandsDrawn;

	/** Set for the length of a structural rebuild: whether the player is partway round. */
	private boolean drawingUnderway;
	private final JLabel wearHeading;
	private final GearList wearList;

	/** The stop the player is heading for, drawn as a highlighted card above the rest. */
	private final JLabel nowHeading;
	private final JPanel nowContainer;
	private final JLabel stopsHeading;
	private final JPanel stopsContainer;

	/**
	 * What to work toward, shown only between runs, when there is time to act on it: the
	 * first {@link #GOALS_SHOWN} goals, then the rest up to {@link #GOALS_LISTED} in a shut
	 * fold. Past that the heading counts what it leaves out.
	 */
	private final JLabel goalsHeading;
	private final GearList goalsList;
	private final Fold moreGoals;
	private final GearList moreGoalsList;
	static final int GOALS_SHOWN = 5;
	static final int GOALS_LISTED = 10;

	/**
	 * The runs list: the panel's main content on a day with nothing due, and inside the
	 * settings fold otherwise. Moved between {@link #idleRunsSlot} and the fold.
	 */
	private final RunsListView runsList;
	private final JPanel idleRunsSlot;

	/**
	 * The WHEN RUNS ARE READY group under the runs list: whether a run starts once one patch
	 * needs a visit or waits for all of them, and which run goes first when herbs and
	 * hardwood fall due together. It stays in the settings fold when the list leaves it on a
	 * day with nothing due.
	 */
	private final JPanel planning;
	private final JLabel waitCaption;
	final ChoiceChips waitChips;
	private final JLabel runFirstCaption;
	private final ChoiceChips runFirstChips;

	/** Heads the optional-banks switch, shown while it is. */
	private final JLabel routeHeading;

	/**
	 * Receives a farming setting the player changed in the panel, as its config key and the
	 * value to write. The plugin saves it, and the re-plan that follows redraws the panel.
	 */
	@Setter
	private BiConsumer<String, String> settingCallback;

	/**
	 * Receives the player's click on "Stop now" beside the compost stock, which stops making
	 * compost until the stock falls below "Restock below". The plugin passes it to the
	 * planner; null until the plugin wires it.
	 */
	@Setter
	private Runnable stopCompostCallback;

	/**
	 * Set-and-forget controls: the runs, their crops, their order and when they fall due,
	 * the route's bank filter, the travel methods and the player's house.
	 */
	private final Fold settingsFold;
	private final TravelFold travel;

	/** What the player's house holds, seen or declared, after the travel methods. */
	private final HouseFold house;

	/** Puts every farming setting back to the default route, last in the settings fold. */
	private final SmallButton resetButton = new SmallButton(RESET_LABEL);

	/**
	 * Receives the player's confirmed "Reset to the default route" and writes the default
	 * route's value for every farming setting; null until the plugin wires it.
	 */
	@Setter
	private Runnable resetCallback;

	private Consumer<Boolean> showSkippedCallback;

	private Consumer<Boolean> showBanksCallback;

	/**
	 * The advice the rows on screen were built from, so a fold toggle can redraw at once
	 * instead of waiting for the next game event. The fold flags are in the guard's
	 * signature, so re-running {@link #display} rebuilds.
	 */
	private FarmingAdvice lastAdvice;

	private IconProvider lastIcons;

	private final RebuildGuard guard = new RebuildGuard();

	/**
	 * Updaters that re-word each countdown label in place.
	 *
	 * <p>Countdown text must stay out of the guard's signature, or the panel would rebuild and
	 * flicker every minute. The signature holds the finish instant instead.
	 *
	 * <p>Rebuilt with the rows, so a closure never outlives its label.
	 */
	private final List<Runnable> countdowns = new ArrayList<>();

	public FarmingPanel()
	{
		setLayout(new BoxLayout(this, BoxLayout.Y_AXIS));
		setBackground(ColorScheme.DARK_GRAY_COLOR);
		setBorder(BorderFactory.createEmptyBorder(8, 8, 8, 8));

		titleLabel = PanelText.label("", FontManager.getRunescapeBoldFont(), Color.WHITE);

		brandHeader = new BrandHeader();
		loggedOutCard = new LoggedOutCard();
		loggedOutCard.setVisible(false);

		spellbookPicker = new SpellbookPicker();

		// Under the route it filters, so the player flips it while reading the rows it hides.
		showSkippedBox = checkbox(null, 6);
		showSkippedBox.setVisible(false);
		// ActionListener, not ItemListener: setSelected() fires an ItemEvent, so an
		// ItemListener would treat restoring the saved value as a click and re-save it.
		showSkippedBox.addActionListener(e -> reportAndRedraw(showSkippedCallback, showSkippedBox.isSelected()));

		showBanksBox = checkbox("Banks you may pass", 6);
		showBanksBox.setVisible(false);
		showBanksBox.setSelected(true);
		showBanksBox.addActionListener(e -> reportAndRedraw(showBanksCallback, showBanksBox.isSelected()));

		respawnNote = note(COLOR_UNCERTAIN, BorderFactory.createEmptyBorder(4, 0, 0, 0));
		herbNote = note(COLOR_UNCERTAIN, BorderFactory.createEmptyBorder(4, 0, 0, 0));

		nextRunLabel = PanelText.label("", FontManager.getRunescapeFont(), Color.WHITE);
		nextRunLabel.setBorder(BorderFactory.createEmptyBorder(4, 0, 0, 0));

		// Each heading carries the gap above its section, so hiding a section hides its
		// spacing too.
		carryHeading = sectionHeading(CARRY_HEADING);
		carryRow = PanelText.panel(new BorderLayout());
		carryRow.add(carryHeading, BorderLayout.WEST);
		// Bottom-aligned with the heading's text, which sits on the heading's bottom inset.
		JPanel pickerSlot = PanelText.panel(new BorderLayout());
		pickerSlot.setBorder(BorderFactory.createEmptyBorder(6, 0, 2, 0));
		pickerSlot.add(spellbookPicker, BorderLayout.SOUTH);
		carryRow.add(pickerSlot, BorderLayout.EAST);
		// The line asking for the stores Larry has never looked in. Orange like the packing
		// list's own still-needed items: until the player looks, the plan may be short of
		// what they own.
		lookOnceNote = note(CarryView.COLOR_TO_WITHDRAW, BorderFactory.createEmptyBorder(0, 2, 4, 0));
		// With no seed known, nothing comes due, so a first login opens here.
		lookOnceIdleNote = note(CarryView.COLOR_TO_WITHDRAW, BorderFactory.createEmptyBorder(8, 2, 0, 0));
		carryView = new CarryView();
		laterContainer = PanelText.stack();
		wearHeading = sectionHeading("Wear");
		wearList = new GearList(FarmingUpgrade.Kind.EQUIP, 0, Integer.MAX_VALUE);

		nowHeading = sectionHeading("First stop");
		nowContainer = PanelText.stack();
		stopsHeading = sectionHeading("Then");
		stopsContainer = PanelColors.container(new JPanel());

		goalsHeading = sectionHeading("Between runs");
		goalsList = new GearList(FarmingUpgrade.Kind.GOAL, 0, GOALS_SHOWN);
		moreGoals = new Fold("");
		moreGoalsList = new GearList(FarmingUpgrade.Kind.GOAL, GOALS_SHOWN, GOALS_LISTED);
		moreGoals.content().add(moreGoalsList);
		moreGoals.setVisible(false);

		runsList = new RunsListView(sectionHeading("Runs"), PanelColors.container(new JPanel()), this::sendSetting, () ->
		{
			if (stopCompostCallback != null)
			{
				stopCompostCallback.run();
			}
		});
		idleRunsSlot = PanelText.stack();

		waitCaption = SiteList.caption("", 0);
		waitChips = settingChips();
		runFirstCaption = SiteList.caption("", 6);
		runFirstChips = settingChips();

		planning = PanelText.stack();
		planning.add(sectionHeading("When runs are ready"));
		planning.add(waitCaption);
		planning.add(waitChips);
		planning.add(runFirstCaption);
		planning.add(runFirstChips);
		planning.setVisible(false);

		routeHeading = sectionHeading("On the route");
		routeHeading.setVisible(false);

		settingsFold = new Fold("Settings");
		settingsFold.setBorder(BorderFactory.createEmptyBorder(12, 0, 0, 0));
		settingsFold.content().add(runsList);
		settingsFold.content().add(planning);
		settingsFold.content().add(routeHeading);
		settingsFold.content().add(showBanksBox);
		travel = new TravelFold(this::sendSetting);
		settingsFold.content().add(travel);
		house = new HouseFold(this::sendSetting);
		settingsFold.content().add(house);
		resetButton.addActionListener(e -> confirmReset());
		JPanel resetRow = PanelText.panel(new FlowLayout(FlowLayout.LEFT, 0, 0));
		resetRow.setBorder(BorderFactory.createEmptyBorder(10, 0, 0, 0));
		resetRow.add(resetButton);
		resetRow.setMaximumSize(new Dimension(Short.MAX_VALUE, resetRow.getPreferredSize().height));
		settingsFold.content().add(resetRow);

		add(brandHeader);
		add(titleLabel);
		add(loggedOutCard);
		add(respawnNote);
		add(herbNote);
		add(nextRunLabel);
		add(lookOnceIdleNote);
		add(idleRunsSlot);
		add(carryRow);
		add(lookOnceNote);
		add(carryView);
		add(wearHeading);
		add(wearList);
		add(laterContainer);
		add(nowHeading);
		add(nowContainer);
		add(stopsHeading);
		add(stopsContainer);
		add(showSkippedBox);
		add(goalsHeading);
		add(goalsList);
		add(moreGoals);
		add(settingsFold);
	}

	// The remembered panel flags. Each restore puts the saved value back on screen without
	// reporting it (setSelected fires no ActionEvent, and a fold's restore runs no callback),
	// and hands over the callback that receives the player's later changes, or null for none.
	// The plugin owns persistence.

	/** Restores the settings fold's open state. */
	public void restoreSettingsOpen(boolean open, Consumer<Boolean> callback)
	{
		settingsFold.restore(open, callback);
	}

	/** Restores the skipped-stops switch. */
	public void restoreShowSkipped(boolean show, Consumer<Boolean> callback)
	{
		showSkippedBox.setSelected(show);
		showSkippedCallback = callback;
	}

	/** Restores the bank-row switch. */
	public void restoreShowBanks(boolean show, Consumer<Boolean> callback)
	{
		showBanksBox.setSelected(show);
		showBanksCallback = callback;
	}

	/** Restores the travel fold's open state. */
	public void restoreTravelOpen(boolean open, Consumer<Boolean> callback)
	{
		travel.restore(open, callback);
	}

	/** Restores the house fold's open state. */
	public void restoreHouseOpen(boolean open, Consumer<Boolean> callback)
	{
		house.restore(open, callback);
	}

	/** Restores the open state of the fold holding the goals past the first few. */
	public void restoreMoreGoalsOpen(boolean open, Consumer<Boolean> callback)
	{
		moreGoals.restore(open, callback);
	}

	/**
	 * Reports a click on a route switch, and redraws at once rather than waiting for a
	 * snapshot that may not come while the player is idle or logged out.
	 */
	private void reportAndRedraw(Consumer<Boolean> callback, boolean show)
	{
		if (callback != null)
		{
			callback.accept(show);
		}
		display(lastAdvice, lastIcons);
	}

	private void sendSetting(String key, String value)
	{
		if (settingCallback != null && key != null)
		{
			settingCallback.accept(key, value);
		}
	}

	/**
	 * Shows the settings that order and pace every run. Each sits on a long-lived control
	 * and is set in place, so calling this on every refresh cannot flicker.
	 */
	private void showRunPacing(FarmingAdvice advice)
	{
		FarmingSettingPick runFirst = advice.getRunFirst();
		if (runFirst != null)
		{
			runFirstCaption.setText(runFirst.getLabel());
			runFirstChips.show(runFirst);
		}
		runFirstCaption.setVisible(runFirst != null);
		runFirstChips.setVisible(runFirst != null);
		FarmingSettingPick wait = advice.getWaitForEveryPatch();
		if (wait != null)
		{
			waitCaption.setText(wait.getLabel());
			waitChips.show(wait);
		}
		waitCaption.setVisible(wait != null);
		waitChips.setVisible(wait != null);
		planning.setVisible(runFirst != null || wait != null);
	}

	/** A row of chips under a caption in the settings fold, each pick sent as a setting. */
	private ChoiceChips settingChips()
	{
		ChoiceChips chips = new ChoiceChips(this::sendSetting);
		chips.setAlignmentX(LEFT_ALIGNMENT);
		chips.setBorder(BorderFactory.createEmptyBorder(0, 2, 0, 0));
		return chips;
	}

	/**
	 * The panel's one checkbox style, for the fold boxes and the farming settings alike,
	 * with {@code top} pixels of space above it.
	 */
	static JCheckBox checkbox(String text, int top)
	{
		JCheckBox box = new JCheckBox(text);
		box.setFont(FontManager.getRunescapeSmallFont());
		box.setForeground(PanelColors.HEADER);
		box.setOpaque(false);
		box.setFocusPainted(false);
		box.setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		box.setBorder(BorderFactory.createEmptyBorder(top, 0, 0, 0));
		return box;
	}

	/**
	 * Forces the next {@link #display} to rebuild even if the advice is unchanged.
	 *
	 * <p>Call when the panel is switched to: its rows wrapped against a width from when it was
	 * last visible, and the guard's signature cannot see a layout change.
	 */
	public void forgetLastBuild()
	{
		guard.reset();
	}

	/**
	 * Receives a request to plan for a different spellbook, as the book's name, or null to
	 * follow the player's own.
	 */
	public void setSpellbookCallback(Consumer<String> callback)
	{
		spellbookPicker.setSpellbookCallback(callback);
	}

	/**
	 * Shows a run, rebuilding only when the advice itself has changed.
	 *
	 * <p>Called on every game event. The rows hold wrapping text, and recreating it on each
	 * call would flicker the panel.
	 */
	public void display(FarmingAdvice advice, IconProvider icons)
	{
		lastAdvice = advice;
		lastIcons = icons;

		if (advice == null)
		{
			// reset() rather than a sentinel signature: the containers are emptied out of
			// band here, so a stale signature must not later read as "unchanged".
			guard.reset();
			countdowns.clear();
			nowContainer.removeAll();
			stopsContainer.removeAll();
			runsList.clear();
			carryView.rebuild(null, null, icons);
			laterContainer.removeAll();
			wearList.rebuild(null, icons, 0);
			goalsList.rebuild(null, icons, 0);
			moreGoalsList.rebuild(null, icons, 0);
			titleLabel.setVisible(false);
			loggedOutCard.setVisible(true);
			brandHeader.showMood(BrandHeader.DESCRIPTOR, null);
			showSections(Phase.NONE, false, false, false, false);
			revalidate();
			repaint();
			return;
		}

		int visits = countFrom(advice, 0, FarmingPanel::isNumbered);
		Phase phase = visits == 0 ? Phase.IDLE : advice.isUnderway() ? Phase.UNDERWAY : Phase.PACKING;
		boolean idle = phase == Phase.IDLE;
		boolean underway = phase == Phase.UNDERWAY;
		// Underway, every row before the next stop is behind the player: a finished stop (it
		// turned into a skip when planted) or a bank already passed. Those rows are never
		// drawn, so the skipped count and the banks switch start where the drawing does.
		int from = underway ? nextStopIndex(advice) : 0;
		// Counted from the rows so the fold label matches exactly what the fold hides: every
		// arrival that is not a VISIT. Must match the fold rule below, so the label never
		// offers more or fewer rows than clicking reveals.
		int foldedStops = countFrom(advice, from, stop -> stop.getOutcome() != FarmingStopAdvice.Outcome.VISIT);
		int foldedPatches = foldedPatches(advice);

		boolean drawSkipped = showSkippedBox.isSelected();
		boolean drawBanks = showBanksBox.isSelected();

		// Live values, set before the guard on every refresh. Each sits on a long-lived,
		// non-wrapping component, so re-wording it cannot flicker. Keep them out of the
		// signature, or every change would tear down the wrapping rows below.
		// A day with nothing due has no run to name, and the header above already says Larry.
		titleLabel.setText(idle ? "" : advice.getRunName());
		titleLabel.setVisible(!idle);
		loggedOutCard.setVisible(false);
		boolean pending = anyRunIn(advice.getRuns(), STATUS_PENDING);
		boolean due = anyRunIn(advice.getRuns(), RunsListView.STATUS_DUE);
		brandHeader.showMood(mood(idle, underway, pending || due), idle && pending && !due ? HUNGRY_PATIENCE : null);
		// The picker keeps its own change check, so calling it every refresh is cheap.
		spellbookPicker.rebuild(advice.getCarryFor(), advice.getSpellbookOpen(), icons);
		String nextRun = nextRunText(advice.getRuns(), Instant.now().getEpochSecond());
		nextRunLabel.setText(nextRun);

		// The same text whether open or shut, so the label does not change under the cursor.
		// One number counts skipped stops and set-aside patches together, and the box shows
		// only while that total is above zero. Counting stops alone could read "Show 0 skipped"
		// while patches are set aside.
		showSkippedBox.setText("Show " + (foldedStops + foldedPatches) + " skipped");
		// The optional banks still ahead. Recommended bank stops are always drawn.
		int banks = countFrom(advice, from, stop -> stop.getKind() == FarmingStopAdvice.Kind.BANK_OPTIONAL);

		boolean suggesting = showNote(respawnNote, advice.getRespawnAction());
		boolean untickedSeeds = showNote(herbNote, advice.getHerbNote());

		String look = advice.getLookOnce();
		boolean unlooked = PanelText.hasText(look);
		if (unlooked && !look.equals(lookOnceNote.getText()))
		{
			lookOnceNote.setText(look);
			lookOnceIdleNote.setText(look);
		}

		// Visibility changes relayout the parent, but the guard's early return skips
		// revalidate(). Sections and switches are safe only while every input deciding their
		// visibility (the phase, outcomes, kinds, each stop's set-aside list) is also in the
		// signature. The notes and the next-run line are live values on long-lived
		// components, deliberately outside it.
		showSections(phase, suggesting, untickedSeeds, unlooked, !nextRun.isEmpty());
		showSkippedBox.setVisible(foldedStops > 0 || foldedPatches > 0);
		showBanksBox.setVisible(visits > 0 && banks > 0);
		routeHeading.setVisible(showBanksBox.isVisible());
		placeRunsList(phase);
		showRunPacing(advice);
		travel.show(advice, icons);
		house.show(advice);
		// Mirrors the travel fold's own warning, which it shows only while it has squares.
		settingsFold.warn(travel.isVisible() && advice.isFairyRingBlocked(), TravelFold.BLOCKED);

		if (!guard.shouldRebuild(signatureOf(advice, phase, drawSkipped, drawBanks)))
		{
			// Same rows: only re-word the countdowns in place.
			for (Runnable countdown : countdowns)
			{
				countdown.run();
			}
			runsList.showDetails(advice);
			return;
		}

		// The rows wrap against the panel's inner width less the route box's border. Read off
		// the panel, since a box hidden until now reports no width of its own.
		int width = Math.max(0, getWidth() - getInsets().left - getInsets().right - 2);

		countdowns.clear();
		nowContainer.removeAll();
		stopsContainer.removeAll();
		drawingUnderway = underway;
		// Split at the first later bank: what to pack now, then what each bank hands over.
		List<FarmingCarryItem> packNow = advice.getCarryNow();
		laterBandsDrawn = phase == Phase.PACKING && !packNow.isEmpty();
		boolean haveNow = false;
		int number = 0;
		boolean divider = false;
		List<FarmingStopAdvice> stops = advice.getStops();
		for (int index = 0; index < stops.size(); index++)
		{
			FarmingStopAdvice stop = stops.get(index);
			// Every VISIT is numbered, extras included, except unnumbered bank rows. Numbered
			// before the fold, so folded skips leave no gaps.
			//
			// Numbering and drawing are separate decisions. Optional banks are unnumbered but
			// follow the bank switch, not the skipped-stops fold.
			boolean numbered = isNumbered(stop);
			if (numbered)
			{
				number++;
			}
			// The starting bank row stays: it names what to fetch at the next bank opened.
			if (index < from && stop.getKind() != FarmingStopAdvice.Kind.BANK_START)
			{
				continue;
			}
			if (stop.getKind() == FarmingStopAdvice.Kind.BANK_OPTIONAL)
			{
				if (!drawBanks)
				{
					continue;
				}
			}
			else if (stop.getKind() == FarmingStopAdvice.Kind.BANK_START)
			{
				// Before the trip, the packing grid above already lists what to withdraw.
				if (phase == Phase.PACKING)
				{
					continue;
				}
			}
			else if (stop.getOutcome() != FarmingStopAdvice.Outcome.VISIT && !drawSkipped)
			{
				continue;
			}
			JPanel row = buildStopRow(stop, number, icons, drawSkipped);
			// Partway round, a starting row with something to fetch is fetched before the next
			// stop, so it sits above that stop's card rather than among the stops after it.
			if (stop.getKind() == FarmingStopAdvice.Kind.BANK_START && !haveNow && !stop.getWithdraw().isEmpty())
			{
				nowContainer.add(sized(row, width));
				continue;
			}
			// The first numbered stop is where the player is heading: finished stops turn
			// into skips, so the card moves down the route on its own.
			if (numbered && !haveNow)
			{
				// The card has no box around it, so it takes the border's two pixels back. Not
				// before layout: sized() would wrap the card against a 2px width.
				nowContainer.add(sized(asNowCard(row), width > 0 ? width + 2 : 0));
				haveNow = true;
				continue;
			}
			if (divider)
			{
				stopsContainer.add(PanelColors.divider());
			}
			stopsContainer.add(sized(row, width));
			divider = true;
		}
		nowHeading.setText(sectionLabel(underway ? "Next stop" : "First stop"));
		// The next stop's card, a starting bank row fetched before it, or both.
		boolean anyNow = nowContainer.getComponentCount() > 0;
		nowHeading.setVisible(anyNow);
		nowContainer.setVisible(anyNow);
		stopsHeading.setText(sectionLabel(haveNow ? "Then" : "Route"));
		stopsHeading.setVisible(divider);
		stopsContainer.setVisible(divider);

		List<FarmingCarryItem> carry = advice.getCarry();
		carryView.rebuild(phase == Phase.PACKING ? (laterBandsDrawn ? packNow : carry) : null, carry, icons);
		carryHeading.setVisible(carry != null && !carry.isEmpty());
		rebuildLater(laterBandsDrawn ? stops : null, drawBanks, icons);

		boolean wear = wearList.rebuild(phase == Phase.PACKING ? advice.getUpgrades() : null, icons, width);
		wearHeading.setVisible(wear);
		List<FarmingUpgrade> goalRows = idle ? advice.getUpgrades() : null;
		boolean goals = goalsList.rebuild(goalRows, icons, width);
		goalsHeading.setVisible(goals);
		long found = PanelText.listOf(goalRows).stream().filter(upgrade -> upgrade.getKind() == FarmingUpgrade.Kind.GOAL).count();
		goalsHeading.setText(sectionLabel(found > GOALS_LISTED ? "Between runs · top " + GOALS_LISTED + " of " + found : "Between runs"));
		boolean more = moreGoalsList.rebuild(goalRows, icons, Math.max(0, width - moreGoals.content().getInsets().left));
		moreGoals.setVisible(more);
		if (more)
		{
			long rest = Math.min(found, GOALS_LISTED) - GOALS_SHOWN;
			moreGoals.setHeader(rest + (rest == 1 ? " more goal" : " more goals"), PanelColors.HEADER);
		}

		// Inside the settings fold the list sits behind the fold content's left inset.
		int runsWidth = idle || width == 0 ? width : Math.max(0, width - settingsFold.content().getInsets().left);
		runsList.rebuild(advice, icons, runsWidth);

		revalidate();
		repaint();
	}

	/**
	 * A band and a grid for every later bank that hands something over, in walk order. An
	 * optional bank counts only while the bank switch draws it.
	 *
	 * @param stops the walkthrough, or null to clear the bands
	 */
	private void rebuildLater(List<FarmingStopAdvice> stops, boolean drawBanks, IconProvider icons)
	{
		laterContainer.removeAll();
		if (stops != null)
		{
			for (FarmingStopAdvice stop : stops)
			{
				boolean later = stop.getKind() == FarmingStopAdvice.Kind.BANK
					|| (drawBanks && stop.getKind() == FarmingStopAdvice.Kind.BANK_OPTIONAL);
				if (!later || stop.getWithdraw().isEmpty())
				{
					continue;
				}
				laterContainer.add(laterBand(stop.getPatchName()));
				// The bank row's own grid, so a band and its row below cannot drift apart.
				JPanel grid = PanelText.stack();
				addWithdrawals(grid, stop, icons, false);
				laterContainer.add(grid);
			}
		}
		laterContainer.setVisible(laterContainer.getComponentCount() > 0);
	}

	/** "LATER: BANK AT CATHERBY" on a filled strip, so the band reads apart from the bag. */
	private static JPanel laterBand(String bank)
	{
		JLabel label = PanelText.label(sectionLabel("Later: " + bank), PanelColors.META);
		JPanel strip = new JPanel(new BorderLayout());
		strip.setBackground(PanelColors.CONTAINER_BG);
		strip.setBorder(BorderFactory.createEmptyBorder(3, 4, 3, 4));
		strip.add(label);
		JPanel band = PanelText.panel(new BorderLayout());
		band.setBorder(BorderFactory.createEmptyBorder(8, 0, 2, 0));
		band.add(strip);
		band.setMaximumSize(new Dimension(Integer.MAX_VALUE, band.getPreferredSize().height));
		return band;
	}

	/**
	 * Where the player is in a farm run, which decides what the top of the panel shows: the
	 * runs on a day with nothing due, the packing list before setting off, the next stop
	 * once underway.
	 */
	private enum Phase
	{
		NONE,
		IDLE,
		PACKING,
		UNDERWAY
	}

	/**
	 * Shows the sections the phase always has and hides the rest. Sections that also hide
	 * themselves when empty (bag, gear lists, route boxes) are only ever turned off here;
	 * the rebuild turns them on, so the guard's early return cannot leave one on screen
	 * empty.
	 */
	private void showSections(Phase phase, boolean respawn, boolean herbs, boolean unlooked, boolean nextRun)
	{
		boolean any = phase != Phase.NONE;
		boolean idle = phase == Phase.IDLE;
		boolean packing = phase == Phase.PACKING;
		respawnNote.setVisible(any && respawn);
		herbNote.setVisible(any && herbs);
		nextRunLabel.setVisible(idle && nextRun);
		idleRunsSlot.setVisible(idle);
		carryRow.setVisible(packing);
		lookOnceNote.setVisible(packing && unlooked);
		lookOnceIdleNote.setVisible(idle && unlooked);
		spellbookPicker.setVisible(packing);
		carryView.setVisible(packing && carryView.isVisible());
		laterContainer.setVisible(packing && laterContainer.isVisible());
		wearHeading.setVisible(packing && wearHeading.isVisible());
		wearList.setVisible(packing && wearList.isVisible());
		goalsHeading.setVisible(idle && goalsHeading.isVisible());
		goalsList.setVisible(idle && goalsList.isVisible());
		moreGoals.setVisible(idle && moreGoals.isVisible());
		settingsFold.setVisible(any);
		if (!any)
		{
			nowHeading.setVisible(false);
			nowContainer.setVisible(false);
			stopsHeading.setVisible(false);
			stopsContainer.setVisible(false);
			showSkippedBox.setVisible(false);
			showBanksBox.setVisible(false);
			routeHeading.setVisible(false);
			travel.setVisible(false);
			house.setVisible(false);
		}
	}

	/** Asks before a reset, since it overwrites every farming setting at once. */
	private void confirmReset()
	{
		String[] options = {"Reset", "Cancel"};
		boolean reset = JOptionPane.showOptionDialog(this, "Every farming setting goes back to the default route.", "Larry",
			JOptionPane.DEFAULT_OPTION, JOptionPane.WARNING_MESSAGE, null, options, options[1]) == 0;
		if (reset && resetCallback != null)
		{
			resetCallback.run();
		}
	}

	/**
	 * Puts the runs list on the panel itself on a day with nothing due, where it answers "when
	 * is my next run", and into the settings fold otherwise, where it holds the run switches.
	 */
	private void placeRunsList(Phase phase)
	{
		JPanel home = phase == Phase.IDLE ? idleRunsSlot : settingsFold.content();
		if (runsList.getParent() == home)
		{
			return;
		}
		// First in the settings fold, ahead of the settings that order the runs. Adding the
		// list takes it out of its old parent.
		home.add(runsList, 0);
		home.revalidate();
		settingsFold.content().revalidate();
	}

	/** Restyles a stop row as the card for the stop the player is heading to. */
	private static JPanel asNowCard(JPanel row)
	{
		row.setOpaque(true);
		row.setBackground(PanelColors.CONTAINER_BG);
		row.setBorder(BorderFactory.createCompoundBorder(BorderFactory.createMatteBorder(0, 3, 0, 0, COLOR_DUE),
			BorderFactory.createEmptyBorder(6, 4, 6, 4)));
		return row;
	}

	/**
	 * Larry's mood under his name: his one line of personality, so it never carries a fact
	 * the plan needs. The plan below says what is due and when.
	 *
	 * @param timed whether any run is due or counting down
	 */
	static String mood(boolean idle, boolean underway, boolean timed)
	{
		if (underway)
		{
			return "Keeping watch.";
		}
		if (!idle)
		{
			return "Up and about.";
		}
		// A day with no run counting down and none due means no patch has been seen yet,
		// or every run is shut.
		return timed ? "Having a drink." : "Waiting on your patches.";
	}

	private static boolean anyRunIn(List<FarmingRunStatus> runs, String status)
	{
		return runs != null && runs.stream().anyMatch(run -> status.equals(run.getStatus()));
	}

	/**
	 * "Herb run ready in 1h 20m" for the run that finishes soonest, or "" when no run is
	 * counting down. Worded on every refresh, so the countdown ticks in place.
	 *
	 * @param now the current epoch second
	 */
	static String nextRunText(List<FarmingRunStatus> runs, long now)
	{
		return PanelText.listOf(runs).stream().filter(run -> run.getReadyAtEpochSec() > now)
			.min(Comparator.comparingLong(FarmingRunStatus::getReadyAtEpochSec))
			.map(run -> run.getRunName() + " ready in " + FarmingDurations.until(run.getReadyAtEpochSec(), now)).orElse("");
	}

	/**
	 * Draws what to fetch at this bank as a captioned grid of inventory squares, using the
	 * packing grid's sprites. Draws nothing when there is nothing to fetch.
	 *
	 * <p>Every square is orange. The list holds only what is missing at this point in the
	 * route, so the packing grid's green "already carried" border never applies. An item's
	 * availability describes the bag at departure, not at this bank.
	 *
	 * <p>Exception: {@code IN_SEED_BOX} items leave the grid and become one "check your seed
	 * box" line underneath ({@code CarryPlanner.theBoxWouldFinishIt} sets that state only
	 * where fetching would be unnecessary).
	 *
	 * @param captioned whether to head the grid "Withdraw". The starting row's heading says
	 *     it already before setting off, and a Later band names its bank instead
	 */
	private static void addWithdrawals(JPanel text, FarmingStopAdvice stop, IconProvider icons, boolean captioned)
	{
		List<FarmingCarryItem> withdraw = stop.getWithdraw();
		List<FarmingCarryItem> fetch = withdraw.stream()
			.filter(item -> item.getAvailability() != FarmingCarryItem.Availability.IN_SEED_BOX).collect(Collectors.toList());
		boolean checkSeedBox = fetch.size() < withdraw.size();
		if (!fetch.isEmpty())
		{
			if (captioned)
			{
				text.add(PanelText.small("Withdraw", COLOR_DUE));
			}
			addBankGrid(text, fetch, icons, true);
		}
		// One line however many seeds: checking the box once answers them all.
		if (checkSeedBox)
		{
			text.add(PanelText.small(CarryView.CHECK_SEED_BOX, COLOR_DUE));
		}
	}

	/**
	 * A bank row's grid of squares, deposits and withdrawals alike.
	 *
	 * @param due whether they are something to do, bordered orange. A deposit the bag has
	 *     room to keep draws without one
	 */
	private static void addBankGrid(JPanel text, List<FarmingCarryItem> items, IconProvider icons, boolean due)
	{
		List<JPanel> squares = new ArrayList<>(items.size());
		for (FarmingCarryItem item : items)
		{
			ItemSquare cell = ItemSquare.of(item, icons, true);
			cell.setBorder(due ? CarryView.TO_WITHDRAW_BORDER : SettingSquare.PLAIN_BORDER);
			cell.setToolTipText(CarryView.label(item));
			squares.add(cell);
		}
		InventoryBackdrop grid = SettingGrid.grid(squares, icons);
		grid.setBorder(BorderFactory.createEmptyBorder(2, 0, 2, 0));
		text.add(grid);
	}

	/**
	 * Draws what to put back at this bank, above what to take out. Orange when the bag lacks
	 * room without it; grey, as a tidy-up, while the bag has room.
	 */
	private static void addDeposits(JPanel text, FarmingStopAdvice stop, IconProvider icons)
	{
		List<FarmingCarryItem> deposit = stop.getDeposit();
		if (deposit.isEmpty())
		{
			return;
		}
		boolean urgent = stop.isDepositUrgent();
		text.add(PanelText.small("Deposit", urgent ? COLOR_DUE : PanelColors.META));
		addBankGrid(text, deposit, icons, urgent);
	}

	/** Every kind of bank row. All get the same margin mark. */
	private static boolean isBankRow(FarmingStopAdvice stop)
	{
		return stop.getKind() == FarmingStopAdvice.Kind.BANK || isUnnumberedBankRow(stop);
	}

	/**
	 * Bank rows that take no number: an optional bank is outside the sequence, and the
	 * starting bank comes before it. Decides numbering only, not drawing.
	 */
	private static boolean isUnnumberedBankRow(FarmingStopAdvice stop)
	{
		return stop.getKind() == FarmingStopAdvice.Kind.BANK_OPTIONAL || stop.getKind() == FarmingStopAdvice.Kind.BANK_START;
	}

	/**
	 * A row that takes a number, by the rule that numbers the rows: every {@code VISIT}
	 * except unnumbered bank rows. A bank stop at an arrival already listed counts separately.
	 */
	private static boolean isNumbered(FarmingStopAdvice stop)
	{
		return stop.getOutcome() == FarmingStopAdvice.Outcome.VISIT && !isUnnumberedBankRow(stop);
	}

	/** Counts the stops from {@code from} on that {@code which} picks. */
	private static int countFrom(FarmingAdvice advice, int from, Predicate<FarmingStopAdvice> which)
	{
		List<FarmingStopAdvice> stops = advice.getStops();
		return (int) stops.subList(from, stops.size()).stream().filter(which).count();
	}

	private static JLabel sectionHeading(String text)
	{
		return SiteList.caption(sectionLabel(text), 10);
	}

	/** A section heading's text as drawn: every section label is upper case. */
	private static String sectionLabel(String text)
	{
		return text.toUpperCase();
	}

	/**
	 * Gives a row its wrapping width before first paint. Without it the text measures as one
	 * line and visibly reflows once layout assigns a width.
	 */
	static JPanel sized(JPanel row, int width)
	{
		if (width > 0)
		{
			row.setSize(width, row.getPreferredSize().height);
			row.doLayout();
		}
		return row;
	}

	/**
	 * Where the next stop sits in the stop list: the first numbered visit, or the list's
	 * end when none is left.
	 */
	private static int nextStopIndex(FarmingAdvice advice)
	{
		List<FarmingStopAdvice> stops = advice.getStops();
		return IntStream.range(0, stops.size()).filter(i -> isNumbered(stops.get(i))).findFirst().orElse(stops.size());
	}

	/**
	 * Counts the set-aside patch lines inside visited stops. A skipped stop's lines are not
	 * counted: they reveal with their row, which the folded stops already count.
	 */
	private static int foldedPatches(FarmingAdvice advice)
	{
		return advice.getStops().stream().filter(stop -> stop.getOutcome() == FarmingStopAdvice.Outcome.VISIT)
			.mapToInt(stop -> setAside(stop).size()).sum();
	}

	/** An empty, long-lived note line, worded in place on each refresh. */
	private static JTextArea note(Color colour, Border border)
	{
		JTextArea line = PanelText.small("", colour);
		line.setBorder(border);
		return line;
	}

	/**
	 * Puts a live note's words on its long-lived area, when there are any.
	 *
	 * @return whether the note has anything to say
	 */
	private static boolean showNote(JTextArea note, String words)
	{
		boolean any = PanelText.hasText(words);
		if (any)
		{
			note.setText(words);
		}
		return any;
	}

	/** Adds a small line in {@code colour}, when there is anything to say. */
	private static void addLine(JPanel text, String line, Color colour)
	{
		if (PanelText.hasText(line))
		{
			text.add(PanelText.small(line, colour));
		}
	}

	/**
	 * One stop: its seed sprite, the patch, the route, and what goes in the ground.
	 *
	 * @param drawSkipped whether the skipped-stops fold is open, which also lists a stop's
	 *     set-aside patches
	 */
	private JPanel buildStopRow(FarmingStopAdvice stop, int number, IconProvider icons, boolean drawSkipped)
	{
		boolean visiting = stop.getOutcome() == FarmingStopAdvice.Outcome.VISIT;

		JPanel row = PanelText.panel(new GridBagLayout());
		row.setBorder(BorderFactory.createEmptyBorder(5, 6, 5, 4));

		GridBagConstraints gbc = PanelText.marginConstraints();

		// Margin: one crop per planting, stacked, at the game's sprite size (rescaling
		// distorts it). A row planting nothing shows the crop it harvests, and a bank row
		// the minimap bank symbol. A skipped stop gets no crop.
		Component margin = marginOf(stop, visiting, icons);
		if (margin == null && visiting && stop.getKind() == FarmingStopAdvice.Kind.PATCH)
		{
			// No crop to show (a contract errand alone, say). Reserve the margin so every visited
			// patch row's text shares one left edge. Other non-patch rows keep full width.
			margin = Box.createRigidArea(new Dimension(ITEM_SPRITE_WIDTH + 5, 0));
		}
		if (margin != null)
		{
			gbc.gridheight = GridBagConstraints.REMAINDER;
			row.add(margin, gbc);
			gbc.gridheight = 1;
		}

		JPanel text = PanelText.stack();

		// A wrapping area, not a JLabel: a skipped stop's heading is long and a JLabel
		// would truncate it with an ellipsis.
		// An offered bank is a choice, not a step, so it reads quieter than the stops.
		boolean step = visiting && stop.getKind() != FarmingStopAdvice.Kind.BANK_OPTIONAL;
		JTextArea name = PanelText.textArea(headingOf(stop, number), headingColour(stop),
			step ? FontManager.getRunescapeBoldFont() : FontManager.getRunescapeSmallFont());
		text.add(name);
		if (!visiting && stop.getReadyAtEpochSec() > 0)
		{
			countdowns.add(() -> name.setText(headingOf(stop, number)));
		}

		// A skip's reason leads its hover. Route hedges and default-route hints follow it.
		String tooltip = hover(visiting ? null : stop.getBecause(), stop.getNote());
		row.setToolTipText(tooltip);
		name.setToolTipText(tooltip);

		if (visiting)
		{
			addVisitLines(text, stop, icons);
		}
		// A skip shows its reason on the row, not only in the hover, unless the heading
		// already carries it (the stop has a subject).
		else if (!PanelText.hasText(stop.getSubject()) && !headingCarriesBecause(stop))
		{
			addLine(text, stop.getBecause(), PanelColors.SKIPPED);
		}

		// Last on a visit, which leads with what the player acts on. On a skip the heading
		// covers only the most urgent patch, and these lines cover the rest.
		addSetAside(text, stop, drawSkipped);

		PanelText.addFill(row, gbc, 1, text);
		return row;
	}

	/**
	 * A visited stop's lines under its heading: the route, what to do there, the bank grids
	 * and the plantings.
	 */
	private void addVisitLines(JPanel text, FarmingStopAdvice stop, IconProvider icons)
	{
		String detail = stop.getInstruction();
		if (PanelText.hasText(detail))
		{
			text.add(routeLine(stop, detail, icons));
		}
		// Before anything to do here: the stop cannot be done without it. Orange, as
		// everything still needed is.
		addLine(text, stop.getWarning(), CarryView.COLOR_TO_WITHDRAW);

		// Check/harvest acts, above the planting lines. One line per act in the given
		// order. The sequence matters (a bush checked before it is dug up), so the lines
		// stay unsorted and unmerged.
		for (String act : stop.getActions())
		{
			addLine(text, act, COLOR_DUE);
		}

		addDeposits(text, stop, icons);
		// While packing, a later bank's withdrawals stand in its band at the top; drawing
		// them here too would show the same grid twice.
		boolean inABand = laterBandsDrawn && (stop.getKind() == FarmingStopAdvice.Kind.BANK
			|| stop.getKind() == FarmingStopAdvice.Kind.BANK_OPTIONAL);
		if (!inABand)
		{
			// Before setting off the starting row's heading says "Withdraw" already.
			addWithdrawals(text, stop, icons, stop.getKind() != FarmingStopAdvice.Kind.BANK_START || drawingUnderway);
		}

		// One line for every crop, counted in patches, not seeds (an allotment takes three seeds
		// but is one planting), leaving out the crops an act line already replants.
		List<FarmingPlantAdvice> plants = plants(stop).stream().filter(plant -> !plant.isSaid()).collect(Collectors.toList());
		if (!plants.isEmpty())
		{
			text.add(PanelText.small(plantingOf(plants), COLOR_DUE));
		}

		// After the plantings, since the tools are needed until the stop is done. Grey: it
		// saves slots, and nothing fails without it.
		addLine(text, stop.getLeprechaun(), PanelColors.META);

		// Grey and last of the stop's own lines: it qualifies the work above, and the guess
		// may be why the player is sent here at all.
		addLine(text, stop.getAssumption(), PanelColors.META);

		// isOptional is not displayed: optional crops already have a player toggle in
		// settings, and the flag only drives routing.
	}

	/**
	 * A hover from the clauses that have something to say, or null for none.
	 *
	 * <p>Null rather than "": {@code setToolTipText("")} shows an empty tooltip box.
	 */
	private static String hover(String... clauses)
	{
		String joined = Arrays.stream(clauses).filter(PanelText::hasText).collect(Collectors.joining(" — "));
		return joined.isEmpty() ? null : joined;
	}

	/**
	 * One grey line per patch at this arrival that nobody is working, with its reason in
	 * the hover. Drawn on visited and skipped rows alike, so every patch gets either a
	 * planting line or one of these. Hidden with the skipped stops when the fold is shut.
	 */
	private void addSetAside(JPanel text, FarmingStopAdvice stop, boolean drawSkipped)
	{
		if (!drawSkipped)
		{
			return;
		}
		for (FarmingPatchNote aside : setAside(stop))
		{
			JTextArea line = PanelText.small(patchNoteText(aside), PanelColors.SKIPPED);
			line.setToolTipText(hover(aside.getBecause()));
			text.add(line);
			if (aside.getReadyAtEpochSec() > 0)
			{
				countdowns.add(() -> line.setText(patchNoteText(aside)));
			}
		}
	}

	/**
	 * A row's heading: its number and place when the trip is on, its place and why not
	 * when it is off.
	 *
	 * <p>A skipped heading carries a countdown, so {@link #countdowns} re-words it in place.
	 */
	private static String headingOf(FarmingStopAdvice stop, int number)
	{
		// No number: the counter has not advanced for this row, so prefixing it would
		// repeat the previous row's number.
		if (isUnnumberedBankRow(stop))
		{
			return stop.getPatchName();
		}
		return stop.getOutcome() == FarmingStopAdvice.Outcome.VISIT ? number + ". " + stop.getPatchName()
			: stop.getPatchName() + " — " + statusOf(stop);
	}

	/**
	 * The route line, with its teleport icon inline on the first line. The row's margin
	 * column belongs to the crop.
	 */
	private static JPanel routeLine(FarmingStopAdvice stop, String detail, IconProvider icons)
	{
		JPanel line = PanelText.panel(new GridBagLayout());
		PanelText.addIconAndFill(line, GridBagConstraints.NORTHWEST, travelIcon(stop, icons), 4,
			PanelText.small(detail, stop.isUncertain() ? COLOR_UNCERTAIN : PanelColors.ROUTE));
		return line;
	}

	/**
	 * The planting line, each crop counted in patches as the act lines are: "Plant toadflax",
	 * "Plant toadflax, limpwurt, watermelon ×2". The crops read lower case mid-sentence, as the
	 * game writes them.
	 */
	static String plantingOf(List<FarmingPlantAdvice> plants)
	{
		return "Plant " + plants.stream()
			.map(plant -> CropNames.inSentence(plant.getName()) + FarmingPlantAdvice.countOf(plant.getPatches()))
			.collect(Collectors.joining(", "));
	}

	/**
	 * A stop's margin: the bank symbol on a bank row; on a visit, one crop per planting
	 * stacked top to bottom, or the crop it harvests when it plants nothing. Null for a
	 * skipped stop or a visit with nothing to picture.
	 */
	private static JComponent marginOf(FarmingStopAdvice stop, boolean visiting, IconProvider icons)
	{
		if (isBankRow(stop))
		{
			return marginLabel(icons == null ? null : icons.getSpriteIcon(SpriteID.Mapfunction.BANK, 16));
		}
		if (!visiting)
		{
			return null;
		}
		List<FarmingPlantAdvice> pictured = plants(stop).stream().filter(plant -> plant.getProduceItemId() > 0)
			.collect(Collectors.toList());
		if (pictured.isEmpty())
		{
			int harvest = stop.getIconItemId();
			return marginLabel(icons == null || harvest <= 0 ? null : icons.getInventoryIcon(harvest, true));
		}
		JPanel column = PanelText.stack();
		column.setBorder(BorderFactory.createEmptyBorder(0, 0, 0, 4));
		for (int i = 0; i < pictured.size(); i++)
		{
			if (i > 0)
			{
				column.add(Box.createRigidArea(new Dimension(0, 2)));
			}
			column.add(cropIcon(pictured.get(i), icons));
		}
		return column;
	}

	/** A lone margin icon, inset as the stacked crops are, or null for no sprite. */
	static JLabel marginLabel(Icon sprite)
	{
		if (sprite == null)
		{
			return null;
		}
		JLabel icon = new JLabel(sprite);
		icon.setBorder(BorderFactory.createEmptyBorder(1, 0, 0, 5));
		return icon;
	}

	/** One planting's crop in the margin, named in the hover. */
	private static JLabel cropIcon(FarmingPlantAdvice plant, IconProvider icons)
	{
		JLabel icon = new JLabel(icons == null ? null : icons.getInventoryIcon(plant.getProduceItemId(), true));
		icon.setBorder(BorderFactory.createEmptyBorder(1, 1, 1, 1));
		icon.setToolTipText(plant.getName());
		return icon;
	}

	/** The tablet, worn item or spell icon this route is taken on, or null for neither. */
	private static ImageIcon travelIcon(FarmingStopAdvice stop, IconProvider icons)
	{
		if (icons == null)
		{
			return null;
		}
		if (stop.getTravelItemId() > 0)
		{
			// Cropped to the art: a lone icon needs no shared scale, and a tablet needs
			// every pixel at this size.
			return icons.getGearIcon(stop.getTravelItemId(), TRAVEL_ICON, true);
		}
		return icons.getSpriteIcon(stop.getTravelSpriteId(), TRAVEL_ICON);
	}

	/**
	 * A skipped stop's short status from its skip reason, plus time left where something is
	 * growing.
	 */
	private static String statusOf(FarmingStopAdvice stop)
	{
		FarmingSkipReason reason = stop.getSkipReason();
		String subject = stop.getSubject();
		boolean hasSubject = PanelText.hasText(subject);
		if (reason == FarmingSkipReason.STANDING_CROP && hasSubject)
		{
			return "keep the " + subject;
		}
		if (headingCarriesBecause(stop))
		{
			return stop.getBecause();
		}
		return (hasSubject ? subject + " " : "") + reasonText(reason, stop.getReadyAtEpochSec());
	}

	/**
	 * A skip reason's words, "skipped" when it has none, plus time left where something is
	 * growing. A standing crop is left in on purpose, so it gets no countdown.
	 */
	private static String reasonText(FarmingSkipReason reason, long readyAtEpochSec)
	{
		if (reason == FarmingSkipReason.STANDING_CROP)
		{
			return reason.getLabel();
		}
		return withCountdown(reason != null ? reason.getLabel() : "skipped", readyAtEpochSec);
	}

	/**
	 * Whether a skip's heading says its whole reason: a seed or level shortfall, whose
	 * clause ("no acorn", "toadflax needs 38 Farming") is short and more exact than the
	 * label. The row then draws no second line saying the same thing.
	 */
	private static boolean headingCarriesBecause(FarmingStopAdvice stop)
	{
		FarmingSkipReason reason = stop.getSkipReason();
		String because = stop.getBecause();
		return (reason == FarmingSkipReason.NO_SEED || reason == FarmingSkipReason.NEEDS_LEVEL) && PanelText.hasText(because);
	}

	/** "growing, ready in 2h 10m", or the label alone when no finish time is known. */
	private static String withCountdown(String label, long readyAtEpochSec)
	{
		String left = FarmingDurations.until(readyAtEpochSec, Instant.now().getEpochSecond());
		return left.isEmpty() ? label : label + ", ready in " + left;
	}

	private static Color headingColour(FarmingStopAdvice stop)
	{
		// Checked before the outcome: an overflow row is a VISIT (so the fold never hides
		// it) and would otherwise draw white like an ordinary stop.
		if (stop.getKind() == FarmingStopAdvice.Kind.OVERFLOW)
		{
			return COLOR_SHORTFALL;
		}
		// Optional banks draw light, not grey: grey means "nobody is going here".
		if (stop.getKind() == FarmingStopAdvice.Kind.BANK_OPTIONAL)
		{
			return PanelColors.ROUTE;
		}
		switch (stop.getOutcome())
		{
			case VISIT:
				return stop.isUncertain() ? COLOR_UNCERTAIN : Color.WHITE;
			case SKIP:
				return PanelColors.SKIPPED;
			default:
				return COLOR_SHORTFALL;
		}
	}

	/**
	 * A stop's plants, never null: a builder that sets no plants leaves the field null. Its
	 * acts, withdrawals and deposits default to empty lists, so they are read directly.
	 */
	private static List<FarmingPlantAdvice> plants(FarmingStopAdvice stop)
	{
		return PanelText.listOf(stop.getPlants());
	}

	private static List<FarmingPatchNote> setAside(FarmingStopAdvice stop)
	{
		return PanelText.listOf(stop.getSetAside());
	}

	/** A set-aside patch line, e.g. "Flower — growing, ready in 32m". */
	private static String patchNoteText(FarmingPatchNote aside)
	{
		return aside.getPatchName() + " — " + reasonText(aside.getReason(), aside.getReadyAtEpochSec());
	}

	/**
	 * Every structural input of the rebuilt rows, and nothing that ticks. Live values set in
	 * place (title, notes, worded countdowns) stay out, or each change would rebuild the
	 * wrapping rows and flicker.
	 *
	 * @param drawSkipped whether the skipped-stops fold is open
	 */
	private static List<Object> signatureOf(FarmingAdvice advice, Phase phase, boolean drawSkipped, boolean drawBanks)
	{
		// Each entry sits at a fixed position, so no two inputs can be mistaken for each other.
		List<Object> signature = new ArrayList<>();
		// The phase and both folds decide which rows and sections exist. So does the cut-off
		// for rows behind the player, which needs no entry of its own: it follows from the
		// phase and each stop's kind and outcome, all signed below.
		signature.add(phase);
		signature.add(drawSkipped);
		signature.add(drawBanks);
		RunsListView.addSignature(signature, advice);
		// Previewing a book with the same kit changes no item but must still rebuild.
		signature.add(advice.getCarryFor());
		signature.add(advice.getSpellbookOpen());
		signature.add(advice.getStops().stream().map(FarmingPanel::shapeOf).collect(Collectors.toList()));
		// The note can change alone (e.g. owning a ring of charos changes the coins note, not
		// the quantity).
		signature.add(shapesOf(PanelText.listOf(advice.getCarry())));
		signature.add(shapesOf(advice.getCarryNow()));
		signature.add(PanelText.listOf(advice.getUpgrades()));
		return signature;
	}

	/**
	 * A stop as its row is built. The finish instant stays in, never the worded countdown,
	 * and so does each set-aside line's reason, the tooltip set only on a rebuild. The landing
	 * goes, since no row draws it. The deposits are their item ids alone, since a deposit
	 * tile draws no count, so a harvest piling up does not redraw.
	 */
	private static List<Object> shapeOf(FarmingStopAdvice stop)
	{
		List<Integer> deposit = stop.getDeposit().stream().map(FarmingCarryItem::getItemId).collect(Collectors.toList());
		return List.of(stop.toBuilder().landing(null)
			// The list changes while the player stands at the bank, so the guard must see it.
			.withdraw(shapesOf(stop.getWithdraw())).deposit(List.of()).build(), deposit);
	}

	/**
	 * Carry lines as the panel draws them: without the count already carried, which no line
	 * shows. Availability stays, since it decides grid square versus seed-box line.
	 */
	private static List<FarmingCarryItem> shapesOf(List<FarmingCarryItem> items)
	{
		return items.stream().map(item -> item.withCarriedCount(0)).collect(Collectors.toList());
	}
}
