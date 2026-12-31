package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.CropData;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import java.util.List;
import java.util.stream.Collectors;

/**
 * What goes in a stop with one default crop: that crop or another crop of the same
 * patch, whichever of them the player has switched on.
 *
 * <p>Every reader of a fixed-crop stop's crop asks here, so the walkthrough, the bag, the
 * runs list and the switches agree on one answer.
 */
final class FixedCrops {

    private FixedCrops() {
    }

    /**
     * The stop's crops the player has ticked, best first, or a picked stop's pick. Empty
     * silences the stop.
     */
    static List<Crop> ticked(RunStop stop, FarmingPreferences prefs) {
        PatchPick pick = FarmingCatalogue.pickOf(stop);
        if (pick != null) {
            Crop crop = prefs.pickAt(pick.getSite());
            return crop == null ? List.of() : List.of(crop);
        }
        return FarmingCatalogue.cropChoices(stop).stream().filter(prefs::allows).collect(Collectors.toList());
    }

    /**
     * The crop this stop plants: the highest-level ticked crop the player can grow and is not
     * known to be out of, falling to the next ticked crop as each runs out.
     *
     * <p>With every growable crop out, the best growable one, so the walkthrough's seed skip
     * names the seed to fetch. With none growable, the lowest-level ticked crop, so its level
     * skip names the level to reach (see {@link #belowLevel}). Null only for a stop with
     * nothing ticked, which the planting gate silences.
     */
    static Crop cropFor(RunStop stop, FarmingPreferences prefs, PlayerState state) {
        List<Crop> ticked = ticked(stop, prefs);
        if (ticked.isEmpty()) {
            return null;
        }
        Crop growable = null;
        for (Crop crop : ticked) {
            CropData data = CropData.forCrop(crop);
            // An unread Farming level grows anything, so it never moves the choice.
            if (data == null || belowLevel(state, data, prefs)) {
                continue;
            }
            if (!SeedSelector.definitelyOutOf(crop, state, data.getSeedsPerPatch(), prefs)) {
                return crop;
            }
            if (growable == null) {
                growable = crop;
            }
        }
        return growable != null ? growable : ticked.get(ticked.size() - 1);
    }

    /**
     * Whether this crop is one the stop may grow, ticked or not. A crop the player has
     * since unticked is still theirs while it stands in the patch.
     */
    static boolean grows(RunStop stop, Crop crop) {
        return crop != null && FarmingCatalogue.cropChoices(stop).contains(crop);
    }

    /**
     * Whether this crop stands in the stop's patch once grown, wanting nothing while it
     * lives: the stop's own standing crop, or a white lily picked for its patch, which guards
     * the allotments beside it. A lily left from an earlier pick is harvested for the new one.
     */
    static boolean stands(RunStop stop, Crop crop, FarmingPreferences prefs) {
        return stop.isPicked() ? crop == Crop.WHITE_LILY && ticked(stop, prefs).contains(crop) : stop.isStandingCrop();
    }

    /**
     * Whether the player's Farming level is known and short of this crop's, with the garden
     * pie's boost while they plant on one. An unread level is never short, so it never skips
     * a stop.
     */
    static boolean belowLevel(PlayerState state, CropData data, FarmingPreferences prefs) {
        return RunSettings.farmingLevel(state) + prefs.plantingBoost() < data.getFarmingLevel();
    }

    /** Whether the player plants this crop only on a garden pie's boost, one bite a patch. */
    static boolean needsPie(Crop crop, PlayerState state, FarmingPreferences prefs) {
        CropData data = CropData.forCrop(crop);
        return RunSettings.farmingLevel(state) < data.getFarmingLevel() && !belowLevel(state, data, prefs);
    }
}
