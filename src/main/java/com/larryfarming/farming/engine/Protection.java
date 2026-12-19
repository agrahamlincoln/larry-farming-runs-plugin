package com.larryfarming.farming.engine;

import com.larryfarming.engine.ItemCounts;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.engine.farming.CropState;
import com.larryfarming.engine.farming.PatchPrediction;
import com.larryfarming.engine.farming.PatchType;
import com.larryfarming.farming.catalogue.CropData;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.catalogue.PatchAttributes;
import com.larryfarming.farming.model.FarmingRun;
import com.larryfarming.farming.model.PatchRef;
import com.larryfarming.farming.model.RunId;
import com.larryfarming.farming.model.RunStop;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.FarmingPlantAdvice;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Supplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import lombok.RequiredArgsConstructor;
import lombok.Value;

/**
 * What the farmers take to protect the patches, for the runs whose "Pay the farmers" box is
 * ticked.
 *
 * <p>Paid only from what the player already owns: a fee the player is short of shows as
 * missing on the packing list, no stop is planned to gather it, and the patch goes in
 * unprotected. Owned counts the bank, as the bag does, and the fee item noted, which farmers
 * take. The trip's stops claim the stock in route order, so two stops never both count the
 * same coconuts.
 *
 * <p>Paid per patch: a planting this visit, or a crop planted while the player stood here and
 * not yet paid for, which keeps the stop until it is.
 */
public final class Protection {

    /**
     * The game's line when a farmer is paid, which names the fee but not the patch. The amount
     * may be written as a word for one.
     */
    private static final Pattern PAID = Pattern.compile("You pay the gardener (\\S+) (.+) to protect the patch\\.");

    private Protection() {
    }

    /** One fee item at one stop, and how many of it in all. */
    @Value
    static class Fee {
        CropData crop;
        int amount;

        /** This fee and another of the same item, as one. */
        Fee plus(Fee more) {
            return new Fee(crop, amount + more.amount);
        }

        /** "coconut ×25", or "basket of tomatoes" for one, as a row's lines name an item. */
        String inSentence() {
            return LoadoutPlanner.inSentence(crop.getFeeName()) + FarmingPlantAdvice.countOf(amount);
        }
    }

    /** What one stop pays, and what it is short of, each one fee item to an entry. */
    @Value
    static class AtStop {
        static final AtStop NONE = new AtStop(List.of(), List.of());

        List<Fee> paid;
        List<Fee> unpaid;
    }

    /** What the player owns of each fee item, spent stop by stop in route order. */
    @RequiredArgsConstructor
    static final class Stock {
        private final Map<Integer, Integer> left = new HashMap<>();
        private final FarmingInputs inputs;
        private final PlayerState state;

        /**
         * What this stop pays for the crops going in and the ones planted here and still
         * owed, taken from the stock. A fee the stock cannot cover is unpaid in full, and
         * leaves the stock for a later stop whose fee it can.
         */
        AtStop pay(RunStop stop, List<Crop> planting) {
            // Only where this stop's run pays its farmers and the farmer here charges this player.
            if (!inputs.getPreferences().paysFarmers().contains(boxFor(stop.patchType())) || !protectable(stop, state)) {
                return AtStop.NONE;
            }
            List<Crop> crops = new ArrayList<>(planting);
            for (PatchRef ref : state != null && stop.isIn(state.getRegionId()) ? stop.getPatches() : List.<PatchRef>of()) {
                PatchPrediction seen = inputs.patchAt(ref);
                // A crop already in the ground is paid from the bag or not at all: the bank is
                // away from the farm, and leaving it ends the wait for the fee.
                CropData owed = owes(ref, seen, inputs) ? CropData.forCrop(seen.getCrop()) : null;
                if (owed != null && ItemCounts.countCarried(state, owed.getFeeItemId())
                        + ItemCounts.countCarried(state, owed.getFeeNotedId()) >= owed.getFeeAmount()) {
                    crops.add(seen.getCrop());
                }
            }
            Map<Integer, Fee> paid = new LinkedHashMap<>();
            Map<Integer, Fee> unpaid = new LinkedHashMap<>();
            for (Crop crop : crops) {
                CropData fee = CropData.forCrop(crop);
                if (fee == null || fee.getFeeAmount() == 0 || guarded(stop.primaryPatch(), fee, inputs)) {
                    continue;
                }
                // A fee with no note (numulite) counts id 0 too, which no one owns.
                int have = left.computeIfAbsent(fee.getFeeItemId(), id -> ItemCounts.countOwned(state, id)
                        + ItemCounts.countOwned(state, fee.getFeeNotedId()));
                boolean affords = have >= fee.getFeeAmount();
                if (affords) {
                    left.put(fee.getFeeItemId(), have - fee.getFeeAmount());
                }
                // One entry per fee item, merged across the patches that take it.
                (affords ? paid : unpaid).merge(fee.getFeeItemId(), new Fee(fee, fee.getFeeAmount()), Fee::plus);
            }
            return new AtStop(List.copyOf(paid.values()), List.copyOf(unpaid.values()));
        }
    }

    /**
     * Each visit's payments, claiming the stock in the order given, null for a stop that is
     * not visited. The packing list and the bag read this; the rows claim the same stock in the
     * same order, so the three agree.
     */
    static List<AtStop> over(List<StopPlan> plans, List<List<Crop>> cropFor, FarmingInputs inputs, PlayerState state) {
        Stock stock = new Stock(inputs, state);
        List<AtStop> all = new ArrayList<>(plans.size());
        for (int index = 0; index < plans.size(); index++) {
            all.add(plans.get(index).isVisit() ? stock.pay(plans.get(index).getStop(), cropFor.get(index)) : null);
        }
        return all;
    }

    /**
     * Whether a crop planted here waits on a fee the player carries, so the stop is still
     * worth standing at though every patch is growing.
     */
    static boolean owesAt(RunStop stop, FarmingInputs inputs, PlayerState state) {
        return !new Stock(inputs, state).pay(stop, List.of()).getPaid().isEmpty();
    }

    /** Whether a chat line is a "You pay the gardener ..." payment. */
    public static boolean isPayment(String message) {
        return message.startsWith("You pay the gardener ");
    }

    /**
     * The patch a "You pay the gardener ..." line paid for: one owed at a stop where the player
     * stands, whose fee is that amount of that item, or null for a line that is no payment or
     * matches none. Two allotments paid alike are interchangeable, so the first is taken. A
     * payment counts with the run's box off too, so ticking it later asks for no second fee.
     *
     * @param inputs read only for a payment line, as most chat lines are not
     */
    public static PatchRef paidFor(String message, Supplier<FarmingInputs> inputs, PlayerState state) {
        Matcher line = PAID.matcher(message);
        if (!line.matches()) {
            return null;
        }
        String count = line.group(1).replace(",", "");
        int amount = count.matches("\\d{1,9}") ? Integer.parseInt(count) : 1;
        String item = line.group(2).toLowerCase(Locale.ROOT);
        FarmingInputs seen = inputs.get();
        for (List<FarmingRun> variants : FarmingCatalogue.runsById().values()) {
            for (FarmingRun run : variants) {
                for (RunStop stop : run.getStops()) {
                    for (PatchRef ref : stop.isIn(state.getRegionId()) && protectable(stop, state) ? stop.getPatches() : List.<PatchRef>of()) {
                        PatchPrediction patch = seen.patchAt(ref);
                        CropData fee = owes(ref, patch, seen) ? CropData.forCrop(patch.getCrop()) : null;
                        // The game's plural names the item: each word's first three letters
                        // appear in it, so "curry leaves" pays a curry leaf fee.
                        if (fee != null && fee.getFeeAmount() == amount && Arrays.stream(fee.getFeeName().toLowerCase(Locale.ROOT).split(" "))
                                .allMatch(word -> item.contains(word.substring(0, Math.min(3, word.length()))))) {
                            return ref;
                        }
                    }
                }
            }
        }
        return null;
    }

    /** A crop the tracker saw go in this session, growing, and not paid for since. */
    private static boolean owes(PatchRef ref, PatchPrediction seen, FarmingInputs inputs) {
        return seen != null && seen.getCrop() != null && seen.getPlantedAtEpochSec() > 0 && seen.getState() == CropState.GROWING
                && !Long.valueOf(seen.getPlantedAtEpochSec()).equals(inputs.getPaid().get(ref))
                && !guarded(ref, CropData.forCrop(seen.getCrop()), inputs);
    }

    /**
     * Whether the farm's flower patch protects this crop for the run, so the fee would buy
     * nothing: a fully grown flower that guards it, or a scarecrow, as long as the run leaves
     * it standing. A flower still growing guards nothing yet, and one the run picks stops.
     */
    private static boolean guarded(PatchRef patch, CropData crop, FarmingInputs inputs) {
        for (List<FarmingRun> variants : crop == null || crop.getGuardedBy().isEmpty() ? List.<List<FarmingRun>>of()
                : FarmingCatalogue.runsById().values()) {
            for (FarmingRun run : variants) {
                for (RunStop flower : run.getStops()) {
                    PatchPrediction seen = flower.patchType() == PatchType.FLOWER && flower.primaryPatch().getRegionId() == patch.getRegionId()
                            ? inputs.patchAt(flower.primaryPatch()) : null;
                    if (seen != null && crop.getGuardedBy().contains(seen.getCrop())
                            && (seen.getState() == CropState.HARVESTABLE || seen.getCrop() == Crop.SCARECROW)
                            && (FixedCrops.stands(flower, seen.getCrop(), inputs.getPreferences())
                                    || PlantingGate.silences(run, flower, inputs.getPreferences()))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /**
     * The run whose box covers a patch type, or null for one no run of Larry's pays for. The
     * herb run's allotments, bushes and cactus go with it.
     */
    static RunId boxFor(PatchType type) {
        if (type == null) {
            return null;
        }
        switch (type) {
            case TREE:
                return RunId.REGULAR_TREE;
            case FRUIT_TREE:
                return RunId.FRUIT_TREE;
            case HARDWOOD_TREE:
                return RunId.HARDWOOD;
            case CALQUAT:
                return RunId.CALQUAT;
            case ALLOTMENT:
            case BUSH:
            case CACTUS:
                return RunId.HERB;
            case SEAWEED:
                return RunId.SEAWEED;
            case CORAL:
                return RunId.CORAL;
            default:
                return null;
        }
    }

    /** Whether a farmer here takes a fee from this player: a run pays for the patch, it has a farmer, and disease can touch it. */
    private static boolean protectable(RunStop stop, PlayerState state) {
        PatchAttributes.Entry patch = PatchAttributes.of(stop.primaryPatch());
        return boxFor(stop.patchType()) != null && (patch == null || !patch.isNoFarmer())
                && !PatchPriority.diseaseFree(stop.primaryPatch(), state);
    }
}
