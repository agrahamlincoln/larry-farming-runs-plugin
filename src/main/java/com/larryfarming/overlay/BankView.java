package com.larryfarming.overlay;

import com.larryfarming.farming.engine.BankList;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.FarmingAdvice;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.util.*;
import java.util.stream.IntStream;
import javax.inject.Inject;
import lombok.RequiredArgsConstructor;
import net.runelite.api.Client;
import net.runelite.api.Point;
import net.runelite.api.gameval.InterfaceID;
import net.runelite.api.gameval.SpriteID;
import net.runelite.api.gameval.VarbitID;
import net.runelite.api.widgets.*;
import net.runelite.client.callback.ClientThread;
import net.runelite.client.config.ConfigManager;
import net.runelite.client.game.*;
import net.runelite.client.plugins.PluginManager;
import net.runelite.client.plugins.bank.BankSearch;
import net.runelite.client.plugins.banktags.*;
import net.runelite.client.plugins.banktags.tabs.Layout;
import net.runelite.client.plugins.banktags.tabs.LayoutManager;
import net.runelite.client.ui.FontManager;
import net.runelite.client.ui.overlay.*;

/**
 * Larry's button in the bank's title bar, and the view it opens: the bank showing only the
 * run's items, laid out by {@link BankList} through the Bank Tags plugin, with the amount over
 * each item. Client thread only, apart from {@link #start} and {@link #stop}.
 */
@RequiredArgsConstructor(onConstructor = @__(@Inject))
public class BankView extends WidgetItemOverlay {

    /** The tag's name, which Bank Tags prints in the bank's title. */
    private static final String NAME = "Larry's list";

    /** The button's place in the title bar. */
    private static final int BUTTON_X = 380;
    private static final int BUTTON_Y = 5;
    private static final int BUTTON_SIZE = 25;
    private static final int ICON_SIZE = 16;

    /** {@link VarbitID#BANK_CURRENTTAB} while the potion store is open. */
    private static final int POTION_STORE_TAB = 15;

    /** Larry's face, as a sprite a widget can draw. The game's own ids are never negative. */
    private static final SpriteOverride FACE = new SpriteOverride() {
        @Override
        public int getSpriteId() {
            return -5_277_539;
        }

        @Override
        public String getFileName() {
            return "/com/larryfarming/panel_icon.png";
        }
    };

    private final Client client;
    private final ClientThread clientThread;
    private final ItemManager itemManager;
    private final SpriteManager spriteManager;
    private final OverlayManager overlayManager;
    private final ConfigManager configManager;
    private final PluginManager pluginManager;
    private final TagManager tagManager;
    private final LayoutManager layoutManager;
    private final BankSearch bankSearch;
    /**
     * The running Bank Tags plugin, injected by the service it serves. Asking for the plugin by
     * its own class would build a second copy.
     */
    private final BankTagsService bankTags;

    private Widget button;
    private Widget icon;
    private List<BankList.Slot> slots = List.of();
    /** The slots by the item that fills each, under the item's id and its placeholder's. */
    private final Map<Integer, BankList.Slot> byItem = new HashMap<>();
    /** The layout given to Bank Tags. */
    private Layout layout;
    /** The ids last put in {@link #layout}. Bank Tags fills its gaps with items the player tagged themselves. */
    private int[] placed;
    /** The player's own tag tab, for Bank Tags to reopen the bank on; see {@link #restoreRemembered}. */
    private String remembered;

    {
        drawAfterLayer(InterfaceID.Bankmain.ITEMS);
    }

    public void start() {
        spriteManager.addSpriteOverrides(new SpriteOverride[]{FACE});
        clientThread.invoke(() -> tagManager.registerTag(NAME, byItem::containsKey));
        overlayManager.add(this);
    }

    public void stop() {
        overlayManager.remove(this);
        clientThread.invoke(() -> {
            if (isOpen()) {
                close();
            }
            showButton(false);
            tagManager.unregisterTag(NAME);
            layoutManager.removeLayout(NAME);
        });
        spriteManager.removeSpriteOverrides(new SpriteOverride[]{FACE});
    }

    /** Brings the button, and the view while it is open, up to date with the advice. */
    public void refresh(FarmingAdvice advice, PlayerState state) {
        Widget bank = client.getWidget(InterfaceID.Bankmain.UNIVERSE);
        if (bank == null || advice == null) {
            return;
        }
        boolean open = isOpen();
        show(BankList.of(advice, state, open ? slots : List.of()));
        int[] ids = BankList.layout(slots);
        if (open && slots.isEmpty()) {
            close();
            open = false;
        } else if (open && (layout == null || bankTags.getActiveLayout() != layout)) {
            // Editing an item's tags makes Bank Tags reopen the tag without this layout, and
            // remember it, so the tag can open before this view has a layout at all.
            open();
        } else if (open && (!Arrays.equals(placed, ids)
                || IntStream.range(0, ids.length).anyMatch(i -> ids[i] != -1 && layout.getItemAtPos(i) != ids[i]))) {
            // Edited in place: opening the tag again would shut an open "Withdraw-X" amount box.
            placed = ids;
            layout.resize(ids.length);
            for (int i = 0; i < ids.length; i++) {
                layout.setItemAtPos(ids[i], i);
            }
            // With tag tabs off, Bank Tags lets the player drag a slot and saves where it went.
            layoutManager.removeLayout(NAME);
            bankSearch.layoutBank();
        }
        boolean offer = pluginManager.isPluginActive((BankTagsPlugin) bankTags) && !inPotionStore()
                && (open || slots.stream().anyMatch(BankList.Slot::isInBank));
        // Each opening of the bank builds its widgets afresh.
        if (offer && (button == null || bank.getChild(button.getIndex()) != button)) {
            button = graphic(bank, BUTTON_X, BUTTON_Y, BUTTON_SIZE);
            button.setName("<col=ff9040>" + NAME);
            button.setHasListener(true);
            button.setOnOpListener((JavaScriptCallback) event -> toggle());
            int inset = (BUTTON_SIZE - ICON_SIZE) / 2;
            icon = graphic(bank, BUTTON_X + inset, BUTTON_Y + inset, ICON_SIZE);
            icon.setSpriteId(FACE.getSpriteId());
        }
        showButton(offer);
    }

    private void show(List<BankList.Slot> now) {
        if (now.equals(slots)) {
            return;
        }
        slots = now;
        byItem.clear();
        for (BankList.Slot slot : slots) {
            if (slot.getMark() != BankList.Mark.GONE) {
                byItem.put(slot.getItemId(), slot);
                byItem.put(itemManager.getItemComposition(slot.getItemId()).getPlaceholderId(), slot);
            }
        }
        // An item with no placeholder reports -1.
        byItem.remove(-1);
    }

    private static Widget graphic(Widget parent, int x, int y, int size) {
        Widget graphic = parent.createChild(-1, WidgetType.GRAPHIC);
        graphic.setOriginalX(x);
        graphic.setOriginalY(y);
        graphic.setOriginalWidth(size);
        graphic.setOriginalHeight(size);
        graphic.revalidate();
        return graphic;
    }

    private void toggle() {
        if (isOpen()) {
            close();
        } else if (!inPotionStore()) {
            remembered = configManager.getConfiguration(BankTagsPlugin.CONFIG_GROUP, "tab");
            // A tag filters the tab on show, so show them all.
            client.setVarbit(VarbitID.BANK_CURRENTTAB, 0);
            open();
        }
        showButton(true);
    }

    private void open() {
        placed = BankList.layout(slots);
        layout = new Layout(NAME, placed.clone());
        // Only the plugin opens a tag with a layout that is not first saved to the player's config.
        ((BankTagsPlugin) bankTags).openTag(NAME, layout, 0);
        restoreRemembered();
    }

    private void close() {
        bankTags.closeBankTag();
        restoreRemembered();
    }

    /** Bank Tags reopens the bank on the last tag opened, and forgets it when a tag is closed. */
    private void restoreRemembered() {
        configManager.setConfiguration(BankTagsPlugin.CONFIG_GROUP, "tab", remembered == null ? "" : remembered);
    }

    /**
     * Whether the bank's potion store is open. A tag opened over it leaves the store open
     * underneath, where deposits fail.
     */
    private boolean inPotionStore() {
        return client.getVarbitValue(VarbitID.BANK_CURRENTTAB) == POTION_STORE_TAB;
    }

    private void showButton(boolean shown) {
        if (button != null) {
            button.setHidden(!shown);
            icon.setHidden(!shown);
            button.setSpriteId(isOpen() ? SpriteID.Miscgraphics3._1 : SpriteID.Miscgraphics3._0);
            button.setAction(0, isOpen() ? "Hide" : "Show");
        }
    }

    private boolean isOpen() {
        return NAME.equals(bankTags.getActiveTag());
    }

    @Override
    public void renderItemOverlay(Graphics2D graphics, int itemId, WidgetItem item) {
        BankList.Slot slot = isOpen() ? byItem.get(itemId) : null;
        if (slot == null || slot.getText().isEmpty()) {
            return;
        }
        graphics.setFont(FontManager.getRunescapeSmallFont());
        Rectangle bounds = item.getCanvasBounds();
        int x = bounds.x + bounds.width - graphics.getFontMetrics().stringWidth(slot.getText());
        OverlayUtil.renderTextLocation(graphics, new Point(x, bounds.y + bounds.height), slot.getText(), slot.getMark().getColor());
    }
}
