package com.larryfarming.panel;

import java.awt.*;
import javax.swing.Icon;
import lombok.Getter;

/**
 * A small drawing centred in an icon of a size the caller picks, so it can stand where
 * another icon would, such as a checkbox's.
 */
abstract class Mark implements Icon
{
	private final Color colour;
	private final int markWidth;
	private final int markHeight;
	@Getter
	private final int iconWidth;
	@Getter
	private final int iconHeight;

	/** A mark {@code markWidth} by {@code markHeight}, in an icon at least that size. */
	Mark(Color colour, int markWidth, int markHeight, int width, int height)
	{
		this.colour = colour;
		this.markWidth = markWidth;
		this.markHeight = markHeight;
		iconWidth = Math.max(markWidth, width);
		iconHeight = Math.max(markHeight, height);
	}

	/** Draws the mark in the colour already set, its bounding box's top-left corner at the origin. */
	abstract void draw(Graphics2D g);

	@Override
	public void paintIcon(Component c, Graphics g, int x, int y)
	{
		Graphics2D g2 = (Graphics2D) g.create();
		try
		{
			g2.translate(x + (iconWidth - markWidth) / 2, y + (iconHeight - markHeight) / 2);
			g2.setColor(colour);
			draw(g2);
		}
		finally
		{
			g2.dispose();
		}
	}
}
