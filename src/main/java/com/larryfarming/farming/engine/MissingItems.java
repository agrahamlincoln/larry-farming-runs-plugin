package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.detection.CapabilityResolver;
import com.larryfarming.farming.detection.RunePurse;
import com.larryfarming.farming.model.Bank;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.FarmingCarryItem;
import java.util.*;
import java.util.stream.Collectors;
import net.runelite.api.gameval.ItemID;

/**
 * The warning on the next stop's card when the bag lacks something the stop cannot be done
 * without. Partway round, it also catches a player who walked past the bank that held it.
 * Before setting off, the packing list names what the bank holds, so the card warns only of
 * a tool stored with the leprechaun when none stands at the stop.
 */
final class MissingItems {

    private MissingItems() {
    }

    /**
     * What the stop cannot be done without: the spade, the dibber, an axe for a tree to
     * fell, the gardener's coins, and the seeds. The bucket, the seed box
     * and the like make the stop easier but never stop it, so they raise no warning.
     */
    private static final Set<Integer> NEEDED = needed();

    private static Set<Integer> needed() {
        Set<Integer> ids = new HashSet<>(CarryPlanner.formsOf(ItemID.BRONZE_AXE));
        ids.add(ItemID.SPADE);
        ids.add(ItemID.DIBBER);
        ids.add(ItemID.COINS);
        return ids;
    }

    /**
     * What the next stop needs that the bag lacks: "No axe in your bag. Bank at Catherby
     * first.", or "Not enough ranarr seed" where some are carried. Empty when nothing is
     * missing.
     *
     * <p>Only what the stop itself uses: the way there is left out, since a player standing
     * at the stop has spent the tablet that brought them. Only what is owned: an item owned
     * nowhere is already greyed on the packing list, and no bank holds it. A tool stored with
     * the leprechaun counts as missing only where no leprechaun stands, and then the player
     * collects it from another leprechaun, not a bank.
     *
     * <p>A seed line's carried count includes saplings, so a carried seed of a tree crop
     * reads as some in the bag.
     *
     * @param here        the next arrival's stops, its plantings index for index
     * @param leprechaun  whether a tool leprechaun stands at that arrival
     * @param underway    whether the player has set off, so a banked item is left behind
     * @param bank        the bank to name, or null to name none
     */
    static String at(List<StopPlan> here, List<List<Crop>> plantedHere, boolean leprechaun, boolean underway,
            Bank bank, PlayerState state, CapabilityResolver resolver, FarmingInputs inputs) {
        List<StopPlan> standingThere = here.stream().map(CarryPlanner::withoutTravel).collect(Collectors.toList());
        List<FarmingCarryItem> missing = new ArrayList<>();
        List<FarmingCarryItem> tooFew = new ArrayList<>();
        List<FarmingCarryItem> stored = new ArrayList<>();
        for (FarmingCarryItem line : CarryPlanner.plan(standingThere, plantedHere, state, resolver, inputs,
                new RunePurse(state, resolver.runesToFetch()))) {
            if (line.getKind() != FarmingCarryItem.Kind.SEED && !NEEDED.contains(line.getItemId())) {
                continue;
            }
            if (line.getAvailability() == FarmingCarryItem.Availability.AT_LEPRECHAUN && !leprechaun) {
                stored.add(line);
            } else if (line.getAvailability() == FarmingCarryItem.Availability.BANKED && underway) {
                (line.getCarriedCount() > 0 ? tooFew : missing).add(line);
            }
        }
        String collect = stored.isEmpty() ? "" : "No leprechaun here. Collect your " + LoadoutPlanner.inSentence(stored, "and")
                + " from another patch first.";
        if (missing.isEmpty() && tooFew.isEmpty()) {
            return collect;
        }
        StringBuilder said = new StringBuilder();
        if (!missing.isEmpty()) {
            said.append("No ").append(LoadoutPlanner.inSentence(missing, "or")).append(" in your bag.");
        }
        if (!tooFew.isEmpty()) {
            said.append(said.length() == 0 ? "" : " ").append("Not enough ")
                    .append(LoadoutPlanner.inSentence(tooFew, "and")).append(" in your bag.");
        }
        if (bank != null) {
            said.append(' ').append(bank.getRowTitle()).append(" first.");
        }
        return (said + " " + collect).trim();
    }
}
