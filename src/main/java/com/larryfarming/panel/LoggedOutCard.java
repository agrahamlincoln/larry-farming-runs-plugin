package com.larryfarming.panel;

import java.awt.*;
import javax.swing.*;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;

/** What the panel shows while no account is logged in: Larry, his line, and a nudge to log in. */
class LoggedOutCard extends StretchPanel
{
	static final String LOG_IN = "Log in to plan a farm run.";

	LoggedOutCard()
	{
		PanelText.stack(this);
		setOpaque(true);
		setBackground(ColorScheme.DARKER_GRAY_COLOR);
		setBorder(BorderFactory.createEmptyBorder(14, 8, 14, 8));

		add(centred(new JLabel(BrandHeader.face(4))));
		add(Box.createVerticalStrut(10));
		add(centred(PanelText.label("Larry plans the route.", PanelColors.HEADER)));
		add(centred(PanelText.label("You plant the patches.", PanelColors.HEADER)));
		add(Box.createVerticalStrut(12));
		add(centred(PanelText.label(LOG_IN, FontManager.getRunescapeFont(), Color.WHITE)));
		add(Box.createVerticalStrut(12));
		add(centred(PanelText.label(LarryVersion.NAMED, PanelColors.META)));
	}

	private static JComponent centred(JComponent inner)
	{
		JPanel row = PanelText.panel(new FlowLayout(FlowLayout.CENTER, 0, 0));
		row.add(inner);
		return row;
	}
}
