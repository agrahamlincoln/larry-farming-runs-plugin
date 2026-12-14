package com.larryfarming.panel;

import com.larryfarming.snapshot.FarmingCarryItem;
import java.awt.*;
import java.util.List;
import java.util.stream.Collectors;
import javax.swing.BorderFactory;
import javax.swing.JPanel;
import javax.swing.border.Border;
import net.runelite.client.ui.ColorScheme;

/**
 * The bag for a run, laid out the way the game lays out an inventory.
 *
 * <p>Sprites in a four-wide grid, with names on hover, so the player can check the bag at a
 * glance.
 */
class CarryView extends StretchPanel
{
	/** The game inventory's width. */
	static final int COLUMNS = 4;

	/** Owned but not carried: one withdrawal away. */
	static final Color COLOR_TO_WITHDRAW = ColorScheme.BRAND_ORANGE;
	/** The orange outline of an item still to withdraw. */
	static final Border TO_WITHDRAW_BORDER = BorderFactory.createLineBorder(COLOR_TO_WITHDRAW);

	/**
	 * Shown when the seeds are only accounted for inside a seed box whose contents have not
	 * been checked. Worded as the in-game errand that settles it.
	 * {@code CarryPlanner.theBoxWouldFinishIt} explains the state.
	 *
	 * <p>Shared by this grid's hover and the bank row's line so the two cannot drift.
	 */
	static final String CHECK_SEED_BOX = "Check your seed box";

	CarryView()
	{
		PanelText.stack(this);
		setBorder(BorderFactory.createEmptyBorder(2, 4, 4, 0));
	}

	/**
	 * Redraws the bag. Called only when the carry signature has changed, since the caller
	 * guards structural rebuilds. An empty or null bag hides the view.
	 *
	 * @param carry   what to pack now, the squares drawn
	 * @param wholeTrip every line of the trip, later banks' included, checked for errands
	 *                that come before setting off
	 */
	void rebuild(List<FarmingCarryItem> carry, List<FarmingCarryItem> wholeTrip, IconProvider icons)
	{
		removeAll();
		setVisible(carry != null && !carry.isEmpty());
		if (isVisible())
		{
			add(SettingGrid.grid(carry.stream().map(item -> square(item, icons)).collect(Collectors.toList()), icons));
			// Potting is an errand before setting off, even for seeds a later bank hands over,
			// so it shows without a hover. One line however many trees: one trip to a pot and
			// a watering can covers them all.
			if (wholeTrip != null && wholeTrip.stream().anyMatch(item -> FarmingCarryItem.POT_SEEDS_FIRST.equals(item.getNote())))
			{
				// Amber like the seed box check: an errand to do, not an item to fetch.
				add(PanelText.small(FarmingCarryItem.POT_SEEDS_FIRST, FarmingPanel.COLOR_DUE));
			}
		}
	}

	/**
	 * A hover of two lines: the item, then what to know about it. Separate lines, so the
	 * note reads as its own sentence instead of hanging off the name by a dash.
	 */
	static String twoLines(String first, String second)
	{
		return "<html>" + PanelText.escape(first) + "<br>" + PanelText.escape(second) + "</html>";
	}

	/** "3 × Toadflax seed", or a bare name where the count is not the point. */
	static String label(FarmingCarryItem item)
	{
		return item.getQuantity() > 0 ? item.getQuantity() + " × " + item.getName() : item.getName();
	}

	/**
	 * One inventory square, bordered green when carried or with the leprechaun, orange when
	 * banked or in the seed box, and unbordered when the player owns none.
	 */
	private static JPanel square(FarmingCarryItem item, IconProvider icons)
	{
		ItemSquare cell = new ItemSquare(item, icons, item.isOwned());

		// The tooltip names the item and the border gives its state. The tooltip adds words
		// only for what a border cannot show: an item note, or the two states below.
		cell.setToolTipText(item.getNote() == null || item.getNote().isEmpty() ? label(item) : twoLines(label(item), item.getNote()));
		switch (item.getAvailability())
		{
			case CARRIED:
				cell.setBorder(SettingSquare.ON_BORDER);
				break;
			case AT_LEPRECHAUN:
				// Green like CARRIED: nothing to fetch from the bank. Taken out at a patch with a
				// leprechaun; the stop's card warns where none stands.
				cell.setBorder(SettingSquare.ON_BORDER);
				cell.setToolTipText(twoLines(label(item), "With the leprechaun."));
				break;
			case IN_SEED_BOX:
				// Orange like BANKED: not settled until the player checks the box.
				cell.setBorder(TO_WITHDRAW_BORDER);
				cell.setToolTipText(twoLines(label(item), CHECK_SEED_BOX + "."));
				break;
			case BANKED:
				cell.setBorder(TO_WITHDRAW_BORDER);
				break;
			default:
				cell.setBorder(SettingSquare.PLAIN_BORDER);
				break;
		}
		return cell;
	}
}
