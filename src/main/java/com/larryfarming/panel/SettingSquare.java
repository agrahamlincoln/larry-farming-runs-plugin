package com.larryfarming.panel;

import java.awt.*;
import javax.swing.*;
import javax.swing.border.Border;
import lombok.Getter;
import lombok.Setter;
import net.runelite.client.ui.ColorScheme;

/**
 * One clickable square in a farming setting grid: a crop or item to switch on or off.
 *
 * <p>Drawn like an {@link ItemSquare}, with three states on top. On draws a green outline, the
 * spellbook picker's live-choice green, because faint alone reads too close to full colour on
 * a grid of similar sprites. Off draws the sprite faint with no outline. Locked draws it grey,
 * faint, with a padlock and the level it needs; a square not yet plantable but not impossible
 * shows the level alone, at full colour. Missing, for an item the player does not own,
 * draws it grey with no padlock and stays clickable; off as well draws it grey and faint.
 *
 * <p>Every setting grid in the panel uses this one square, so on and off read the same in each.
 *
 * <p>The states change in place, so a click shows at once without waiting for the re-plan
 * that follows it.
 */
class SettingSquare extends JPanel
{
	/** How strongly an unticked sprite shows, and any other faint icon. */
	static final AlphaComposite DIM = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.35f);
	/** The tag fades less than the sprite, so it stays readable. */
	private static final AlphaComposite DIM_TAG = AlphaComposite.getInstance(AlphaComposite.SRC_OVER, 0.45f);

	private static final Color COLOR_TAG = Color.WHITE;
	private static final Color COLOR_LEVEL = PanelColors.LEVEL;
	private static final Icon LOCK = new Padlock(ColorScheme.LIGHT_GRAY_COLOR, 0, 0);
	private static final Color COLOR_LOCK_BACK = new Color(0, 0, 0, 160);

	/** The unmarked square: no outline, but the same footprint as the outlined one. */
	static final Border PLAIN_BORDER = BorderFactory.createEmptyBorder(1, 1, 1, 1);
	/** The green outline of an item carried or a setting on. */
	static final Border ON_BORDER = BorderFactory.createLineBorder(ColorScheme.PROGRESS_COMPLETE_COLOR);

	private final ImageIcon sprite;
	private final ImageIcon greySprite;
	private final String tag;
	private final String level;
	private final boolean locked;
	private final boolean missing;
	@Getter
	private boolean on;
	/** Whether a locked square that is on still shows the outline; see {@link #outlineWhileLocked}. */
	private boolean lockedOutline;
	/**
	 * Whether an unlocked square shows its level in the corner, as a locked one does: a pick
	 * that plants once the player reaches the level, which is not impossible.
	 */
	@Setter
	private boolean levelShown;
	/** A small icon in the bottom-right corner at full strength, or null for none. */
	@Setter
	private ImageIcon badge;

	/**
	 * @param greySprite the sprite drained of colour, drawn while locked or missing
	 * @param missing    true for an item the player does not own
	 */
	SettingSquare(ImageIcon sprite, ImageIcon greySprite, String tag, int level, boolean locked, boolean on, boolean missing)
	{
		this.sprite = sprite;
		this.greySprite = greySprite;
		this.tag = tag;
		this.level = String.valueOf(level);
		this.locked = locked;
		this.on = on;
		this.missing = missing;
		ItemSquare.shape(this);
		setBorder(isOutlined() ? ON_BORDER : PLAIN_BORDER);
		if (!locked)
		{
			setCursor(Cursor.getPredefinedCursor(Cursor.HAND_CURSOR));
		}
	}

	/** Whether the sprite is drawn drained of colour: locked, or not owned. */
	boolean isGrey()
	{
		return (locked || missing) && greySprite != null;
	}

	/** Whether the sprite is drawn faint: locked, or switched off. */
	boolean isFaint()
	{
		return locked || !on;
	}

	/**
	 * Whether the square shows the green outline that marks it on. A locked square does only
	 * when {@link #outlineWhileLocked} asked for it.
	 */
	boolean isOutlined()
	{
		return on && (!locked || lockedOutline);
	}

	/** Outlines the square while it is on, even locked: a preset pick above the player's level is still the pick. */
	void outlineWhileLocked()
	{
		lockedOutline = true;
		setBorder(isOutlined() ? ON_BORDER : PLAIN_BORDER);
	}

	void setOn(boolean on)
	{
		this.on = on;
		setBorder(isOutlined() ? ON_BORDER : PLAIN_BORDER);
		repaint();
	}

	@Override
	protected void paintComponent(Graphics g)
	{
		super.paintComponent(g);
		Graphics2D g2 = (Graphics2D) g.create();
		try
		{
			Composite full = g2.getComposite();
			ImageIcon shown = isGrey() ? greySprite : sprite;
			boolean faint = isFaint();
			if (shown != null)
			{
				if (faint)
				{
					g2.setComposite(DIM);
				}
				shown.paintIcon(this, g2, (getWidth() - shown.getIconWidth()) / 2, (getHeight() - shown.getIconHeight()) / 2);
				g2.setComposite(full);
			}
			g2.setFont(getFont());
			if (locked || levelShown)
			{
				int ascent = g2.getFontMetrics().getAscent();
				PanelText.drawShadowed(g2, level, 3, ascent + 1, COLOR_LEVEL);
			}
			if (locked)
			{
				// The padlock on a dark backing, so it reads over any sprite.
				g2.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
				g2.setColor(COLOR_LOCK_BACK);
				g2.fillRoundRect(getWidth() - 13, 6, 10, 9, 2, 2);
				LOCK.paintIcon(this, g2, getWidth() - 12, 3);
			}
			else if (tag != null && !tag.isEmpty())
			{
				if (!on)
				{
					g2.setComposite(DIM_TAG);
				}
				PanelText.drawShadowed(g2, tag, 3, getHeight() - 3, COLOR_TAG);
			}
			if (badge != null)
			{
				g2.setComposite(full);
				badge.paintIcon(this, g2, getWidth() - badge.getIconWidth() - 2, getHeight() - badge.getIconHeight() - 2);
			}
		}
		finally
		{
			g2.dispose();
		}
	}
}
