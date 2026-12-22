package com.larryfarming.overlay;

import com.larryfarming.farming.engine.BankList;
import com.larryfarming.snapshot.FarmingAdvice;
import com.larryfarming.snapshot.FarmingCarryItem;
import com.larryfarming.snapshot.FarmingStopAdvice;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import javax.inject.Inject;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import net.runelite.api.coords.WorldPoint;
import net.runelite.client.eventbus.EventBus;
import net.runelite.client.events.PluginMessage;

/**
 * Hands the next stop to the Shortest Path plugin, which draws the way there by the player's
 * own settings, through its plugin messages. Without that plugin the messages reach no one.
 * Client thread only.
 */
@Slf4j
@RequiredArgsConstructor(onConstructor = @__(@Inject))
public class ShortestPathHandoff {

    private static final String SHORTEST_PATH = "shortestpath";
    /** The id Larry's {@code getTarget} carries, so he reads only his own answer. */
    private static final String ID = "larry";

    private final EventBus eventBus;

    /** The tiles last sent, or none while Larry has nothing to show. */
    private List<WorldPoint> sent = List.of();
    /** The tiles Larry stopped showing, to clear if Shortest Path still shows them. */
    private List<WorldPoint> stale = List.of();

    /**
     * Sends the way to the next stop when it changes. Once there is none, asks Shortest Path
     * what it shows: it drops a path the player has walked, and a later one may be the
     * player's own, so {@link #onPluginMessage} clears only Larry's.
     */
    public void refresh(FarmingAdvice advice, Set<Integer> packed, boolean enabled) {
        List<WorldPoint> next = enabled ? next(advice, packed) : List.of();
        if (next.equals(sent)) {
            return;
        }
        log.debug("Shortest Path target: {}", next);
        stale = sent;
        sent = next;
        eventBus.post(next.isEmpty() ? new PluginMessage(SHORTEST_PATH, "getTarget", Map.of("id", ID))
                : new PluginMessage(SHORTEST_PATH, "path", Map.of("target", next)));
    }

    /** Clears Larry's path if Shortest Path answers that it still shows it. */
    public void onPluginMessage(PluginMessage message) {
        Map<String, Object> data = message.getData();
        if (SHORTEST_PATH.equals(message.getNamespace()) && message.getName().equals("currentTarget")
                && ID.equals(data.get("id")) && Boolean.TRUE.equals(data.get("set")) && data.get("target") instanceof List
                && new HashSet<>(stale).equals(new HashSet<>((List<?>) data.get("target")))) {
            eventBus.post(new PluginMessage(SHORTEST_PATH, "clear", Map.of()));
        }
    }

    /**
     * Clears Larry's path as the plugin stops, unasked: a stopped plugin hears no answer. A
     * player who walked it and set their own loses theirs, which only a mid-trip stop risks.
     */
    public void stop() {
        if (!sent.isEmpty()) {
            eventBus.post(new PluginMessage(SHORTEST_PATH, "clear", Map.of()));
        }
        sent = List.of();
    }

    /**
     * The stand tiles of the first stop to work, once the player is on the way: partway round,
     * or with a run due, something fetched for it and nothing left to take out of the bank.
     * None otherwise, so a run falling due draws nothing over whatever the player is doing,
     * even for a player whose bag never needs the bank.
     *
     * <p>The way follows the rows that carry tiles, each named on the panel, so the player
     * can always see why it points where it does. A bank is a stop to work while it still
     * lists something to take out, and the list empties as the player takes it. The starting
     * row carries tiles only when it is named for a bank; headed "Bank first", and on an
     * optional bank, the trip there is the player's to choose.
     *
     * @param packed the item ids Larry asked for that the player has fetched this trip
     */
    static List<WorldPoint> next(FarmingAdvice advice, Set<Integer> packed) {
        if (advice == null || !advice.isUnderway() && (packed.isEmpty() || !FarmingAdvisorInfoBox.anythingDue(advice.getRuns())
                || BankList.linesOf(advice).stream().anyMatch(item -> item.getAvailability() == FarmingCarryItem.Availability.BANKED))) {
            return List.of();
        }
        return advice.getStops().stream()
                .filter(stop -> stop.getKind() == FarmingStopAdvice.Kind.PATCH
                        || stop.getWithdraw().stream().anyMatch(item -> item.getAvailability() == FarmingCarryItem.Availability.BANKED))
                .map(FarmingStopAdvice::getTargets)
                .filter(targets -> !targets.isEmpty()).findFirst().orElse(List.of());
    }
}
