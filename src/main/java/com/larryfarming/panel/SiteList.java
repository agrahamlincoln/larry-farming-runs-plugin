package com.larryfarming.panel;

import com.larryfarming.snapshot.FarmingSettingChoice;
import com.larryfarming.snapshot.FarmingSettingGroup;
import java.awt.*;
import java.util.List;
import java.util.function.BiConsumer;
import javax.swing.*;
import net.runelite.client.ui.ColorScheme;
import net.runelite.client.ui.FontManager;

/**
 * Settings as two columns of whole-row checkboxes, in the order given, which never changes:
 * the sites a run visits, filled top to bottom, and what the player's house holds, filled
 * row by row under captions.
 *
 * <p>On is ticked. Off is an empty box with faded text, as a switched-off run row fades. A
 * setting that cannot apply shows a padlock in the box's place and grey text, and takes no
 * click: grey means impossible. A locked setting short of a level shows that level in the
 * box's place instead, in a locked seed's level colour. A house item Larry has seen built
 * shows an eye in the box's place and white text, and takes no click either: what he saw
 * is not the player's to change.
 *
 * <p>A click flips the box and its text at once, before the re-plan that follows it. Nothing
 * here wraps, so the block holding it can be rebuilt without the re-measure flicker.
 */
final class SiteList extends StretchPanel
{
	private static final int COLUMNS = 2;
	private static final int ROW_HEIGHT = 19;
	private static final int COLUMN_GAP = 10;
	/** Above every caption but the first, so each group reads apart from the one before. */
	private static final int CAPTION_GAP = 5;

	private SiteList()
	{
		setLayout(new GridBagLayout());
		setOpaque(false);
		setAlignmentX(LEFT_ALIGNMENT);
	}

	/** The sites, two columns filled top to bottom. */
	SiteList(List<FarmingSettingChoice> sites, BiConsumer<String, String> send)
	{
		this();
		int rows = (sites.size() + COLUMNS - 1) / COLUMNS;
		for (int i = 0; i < sites.size(); i++)
		{
			addRow(sites.get(i), i / rows, i % rows, send);
		}
	}

	/**
	 * Each group under its caption, two columns filled left to right, all in one grid so the
	 * columns line up down the whole list.
	 */
	static SiteList inGroups(List<FarmingSettingGroup> groups, BiConsumer<String, String> send)
	{
		SiteList list = new SiteList();
		int y = 0;
		for (FarmingSettingGroup group : groups)
		{
			GridBagConstraints c = PanelText.cell(0, y, GridBagConstraints.WEST);
			c.gridwidth = COLUMNS;
			list.add(caption(group.getLabel(), y == 0 ? 0 : CAPTION_GAP), c);
			y++;
			List<FarmingSettingChoice> choices = group.getChoices();
			for (int i = 0; i < choices.size(); i++)
			{
				list.addRow(choices.get(i), i % COLUMNS, y + i / COLUMNS, send);
			}
			y += (choices.size() + COLUMNS - 1) / COLUMNS;
		}
		return list;
	}

	/** A caption over settings, as every settings block in the panel heads its groups. */
	static JLabel caption(String text, int gapAbove)
	{
		JLabel caption = PanelText.label(text, PanelColors.HEADER);
		caption.setBorder(BorderFactory.createEmptyBorder(gapAbove, 2, 3, 0));
		return caption;
	}

	private void addRow(FarmingSettingChoice choice, int column, int line, BiConsumer<String, String> send)
	{
		GridBagConstraints c = PanelText.cell(column, line, GridBagConstraints.WEST);
		c.fill = GridBagConstraints.HORIZONTAL;
		// The last column takes the spare width, so every name keeps its own.
		c.weightx = column == COLUMNS - 1 ? 1 : 0;
		c.insets = new Insets(0, 0, 0, column < COLUMNS - 1 ? COLUMN_GAP : 0);
		JComponent row = row(choice, send);
		row.setPreferredSize(new Dimension(row.getPreferredSize().width, ROW_HEIGHT));
		add(row, c);
	}

	/**
	 * One setting: the panel's checkbox, or in the box's place an eye for a seen house item,
	 * and for a locked one the level it needs or else a padlock.
	 */
	private static JComponent row(FarmingSettingChoice choice, BiConsumer<String, String> send)
	{
		JCheckBox box = FarmingPanel.checkbox(choice.getLabel(), 0);
		// A mark takes the box's place at the box's own size.
		Icon boxIcon = UIManager.getIcon("CheckBox.icon");
		int width = boxIcon != null ? boxIcon.getIconWidth() : Padlock.WIDTH + 4;
		int height = boxIcon != null ? boxIcon.getIconHeight() : Padlock.HEIGHT + 2;
		if (choice.isSeen() && !choice.isLocked())
		{
			return marked(choice.getLabel(), box, new Eye(PanelColors.HEADER, width, height), Color.WHITE);
		}
		if (choice.isLocked())
		{
			Icon mark = choice.getLevel() > 0 ? new LevelMark(choice.getLevel(), width, height)
				: new Padlock(ColorScheme.MEDIUM_GRAY_COLOR, width, height);
			JLabel locked = marked(choice.getLabel(), box, mark, ColorScheme.MEDIUM_GRAY_COLOR);
			locked.setToolTipText(choice.getTip());
			return locked;
		}
		box.setSelected(choice.isOn());
		box.setForeground(colour(choice.isOn()));
		box.addActionListener(e ->
		{
			box.setForeground(colour(box.isSelected()));
			send.accept(choice.getKey(), String.valueOf(box.isSelected()));
		});
		return box;
	}

	/**
	 * A label laid out as the checkbox it stands for, with a mark in the box's place, so its
	 * text lines up with the rest.
	 */
	private static JLabel marked(String name, JCheckBox like, Icon mark, Color text)
	{
		JLabel label = PanelText.label(name, text);
		label.setIcon(mark);
		label.setIconTextGap(like.getIconTextGap());
		label.setBorder(like.getBorder());
		return label;
	}

	/**
	 * The level a locked setting needs, in the box's place, drawn as a locked seed's level
	 * is: the stack-count yellow over a dark shadow. It takes the box's place rather than
	 * following the name, because two columns of names with a level after each are wider
	 * than the sidebar.
	 */
	static final class LevelMark extends Mark
	{
		private final String level;

		LevelMark(int level, int width, int height)
		{
			super(PanelColors.LEVEL, width, height, width, height);
			this.level = String.valueOf(level);
		}

		@Override
		void draw(Graphics2D g)
		{
			g.setFont(FontManager.getRunescapeSmallFont());
			FontMetrics metrics = g.getFontMetrics();
			int x = (getIconWidth() - metrics.stringWidth(level)) / 2;
			int baseline = (getIconHeight() + metrics.getAscent()) / 2 - 1;
			PanelText.drawShadowed(g, level, x, baseline, PanelColors.LEVEL);
		}
	}

	private static Color colour(boolean on)
	{
		return on ? PanelColors.HEADER : RunsListView.COLOR_OFF;
	}
}
