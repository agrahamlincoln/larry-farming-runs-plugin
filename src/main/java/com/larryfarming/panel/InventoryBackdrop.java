package com.larryfarming.panel;

import java.awt.*;
import javax.swing.JPanel;

/**
 * The colour of the game's inventory panel, painted behind the slots of an item grid.
 *
 * <p>Only the slots, its children, are filled. The gaps and any trailing cells keep the
 * panel's own background.
 *
 * <p>A flat colour, not the sprite: the inventory sprite carries a bevel and shading that
 * show up as artifacts when tiled or scaled into a sidebar grid. The colour still comes from
 * the sprite so it follows any change the game makes.
 */
class InventoryBackdrop extends JPanel
{
	private final IconProvider icons;

	InventoryBackdrop(LayoutManager layout, IconProvider icons)
	{
		super(layout);
		this.icons = icons;
		// Transparent: paintComponent fills only the slots.
		setOpaque(false);
		setAlignmentX(LEFT_ALIGNMENT);
	}

	@Override
	protected void paintComponent(Graphics g)
	{
		super.paintComponent(g);
		Color panel = icons == null ? null : icons.getInventoryPanelColour();
		// Fallback until the sprite loads (every first paint of a session).
		g.setColor(panel == null ? PanelColors.CONTAINER_BG : panel);
		// Reads x/y/width/height directly: getBounds() allocates a Rectangle per child, and
		// this runs on every snapshot's repaint.
		for (int i = 0, count = getComponentCount(); i < count; i++)
		{
			Component child = getComponent(i);
			// A slot not yet laid out has no area, and filling none draws nothing.
			g.fillRect(child.getX(), child.getY(), child.getWidth(), child.getHeight());
		}
	}
}
