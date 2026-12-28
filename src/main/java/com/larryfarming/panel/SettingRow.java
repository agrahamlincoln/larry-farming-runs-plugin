package com.larryfarming.panel;

import com.larryfarming.snapshot.FarmingSettingPick;
import java.awt.BorderLayout;
import java.awt.Dimension;
import java.util.function.BiConsumer;
import javax.swing.*;

/**
 * A setting's label beside its control. Every such row in the panel is built here, so the
 * labels share one width and the controls line up down the panel.
 */
final class SettingRow
{
	/**
	 * Wide enough for the longest label, "Favourite herb" (74 pixels in the small font), and
	 * no wider, so the chips beside "Best seeds in" keep their room at sidebar width.
	 */
	private static final int LABEL_WIDTH = 75;
	private static final int ROW_HEIGHT = 23;

	private SettingRow()
	{
	}

	static JPanel of(String label, JComponent control)
	{
		// A plain panel, not a StretchPanel, whose own limit would override the row height set below.
		JPanel row = new JPanel(new BorderLayout(4, 0));
		row.setOpaque(false);
		row.setAlignmentX(JPanel.LEFT_ALIGNMENT);
		row.setBorder(BorderFactory.createEmptyBorder(3, 2, 0, 0));
		JLabel name = PanelText.label(label, PanelColors.HEADER);
		name.setPreferredSize(new Dimension(LABEL_WIDTH, ROW_HEIGHT - 3));
		row.add(name, BorderLayout.WEST);
		row.add(control, BorderLayout.CENTER);
		row.setMaximumSize(new Dimension(Short.MAX_VALUE, ROW_HEIGHT));
		return row;
	}

	/**
	 * A row for a setting of several values, drawn as its shape asks: chips, a dropdown or a
	 * slider. Built from scratch, for a block that is rebuilt whole.
	 *
	 * @param send receives the setting's key and the picked value
	 */
	static JPanel of(FarmingSettingPick pick, BiConsumer<String, String> send)
	{
		JComponent control;
		if (pick.getShape() == FarmingSettingPick.Shape.SLIDER)
		{
			control = new PickSlider(pick, send);
		}
		else if (pick.getShape() == FarmingSettingPick.Shape.DROPDOWN)
		{
			control = new PickDropdown(pick, send);
		}
		else
		{
			ChoiceChips chips = new ChoiceChips(send);
			chips.show(pick);
			control = chips;
		}
		JPanel row = of(pick.getLabel(), control);
		// On the row, so the hint shows over the label too, where a player looks first.
		row.setToolTipText(pick.getHint());
		return row;
	}
}
