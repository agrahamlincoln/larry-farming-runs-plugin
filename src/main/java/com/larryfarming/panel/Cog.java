package com.larryfarming.panel;

import java.awt.*;

/** A cog, the mark of the settings: eight teeth round a ring. */
final class Cog extends Mark
{
	/** The cog's own width and height. */
	private static final int SIZE = 18;
	private static final Stroke RING = new BasicStroke(3);

	Cog(Color colour)
	{
		super(colour, SIZE, SIZE, SIZE, SIZE);
	}

	@Override
	void draw(Graphics2D g)
	{
		g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
		g.translate(SIZE / 2, SIZE / 2);
		for (int tooth = 0; tooth < 8; tooth++)
		{
			g.fillRect(-2, -9, 4, 5);
			g.rotate(Math.PI / 4);
		}
		// A stroked ring, so the hole shows whatever the cog is drawn over.
		g.setStroke(RING);
		g.drawOval(-5, -5, 9, 9);
	}
}
