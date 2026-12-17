package com.larryfarming.panel;

import com.larryfarming.snapshot.FarmingSettingPick;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.stream.Collectors;
import javax.swing.JComboBox;
import net.runelite.client.ui.FontManager;

/**
 * A setting that takes one of many values, as a dropdown of the options' labels in their
 * fixed order. Built once per rebuild, like every {@link SettingRow}. Picking one sends its
 * value; the listener is added after the selection is placed, so building never sends.
 *
 * <p>The side panel's one dropdown: a RuneLite combo box in the small font that never takes
 * the focus.
 */
class PickDropdown extends JComboBox<String>
{
	/** @param send receives the setting's key and the picked value */
	PickDropdown(FarmingSettingPick pick, BiConsumer<String, String> send)
	{
		List<String> values = pick.getOptions().stream().map(FarmingSettingPick.Option::getValue).collect(Collectors.toList());
		pick.getOptions().forEach(option -> addItem(option.getLabel()));
		setFont(FontManager.getRunescapeSmallFont());
		setFocusable(false);
		setToolTipText(pick.getHint());
		int at = values.indexOf(pick.getSelected());
		if (at >= 0)
		{
			setSelectedIndex(at);
		}
		addActionListener(e ->
		{
			if (getSelectedIndex() >= 0)
			{
				send.accept(pick.getKey(), values.get(getSelectedIndex()));
			}
		});
	}
}
