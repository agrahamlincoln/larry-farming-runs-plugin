package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.detection.CapabilityState;
import com.larryfarming.farming.detection.DiaryTiers;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The seed policy's diary overrides in force: one patch that takes a crop every other patch
 * of its family gives up once a diary is done.
 *
 * <p>The elite Falador diary makes the Falador Park tree patch disease-free, so magic
 * saplings go there and nowhere else. Before the diary a ticked magic is an ordinary rung
 * of the tree run's ladder.
 *
 * <p>An override never plants an unticked crop, and an unknown diary reads as not done, as
 * in {@link PatchPriority}.
 */
final class DiaryPlantings {

    private DiaryPlantings() {
    }

    /**
     * The crop this patch takes ahead of its run's ladder, or null.
     *
     * <p>Only while the player holds one, so a player out of magic saplings plants the
     * ladder's next crop at Falador rather than leaving it bare.
     */
    static Crop claimedBy(PatchRef patch, PlayerState state, FarmingPreferences prefs) {
        for (SeedPolicy.DiaryOverride override : inForce(state, prefs)) {
            if (override.getPatch().equals(patch) && SeedSelector.knownToHold(override.getCrop(), state, 1)) {
                return override.getCrop();
            }
        }
        return null;
    }

    /** The crops kept for an override's patch, which every other patch goes without. */
    static Set<Crop> withheld(PlayerState state, FarmingPreferences prefs) {
        Set<Crop> withheld = EnumSet.noneOf(Crop.class);
        for (SeedPolicy.DiaryOverride override : inForce(state, prefs)) {
            withheld.add(override.getCrop());
        }
        return withheld;
    }

    /**
     * What this stop could be filled from: the run's ladder less the withheld crops, with
     * the stop's own claimed crop put back.
     */
    static List<Crop> ladderAt(List<Crop> ladder, RunStop stop, PlayerState state, FarmingPreferences prefs) {
        List<SeedPolicy.DiaryOverride> overrides = inForce(state, prefs);
        if (overrides.isEmpty()) {
            return ladder;
        }
        // A crop is withheld when some override keeps it and none of those is for a patch here.
        return ladder.stream().filter(crop -> overrides.stream().noneMatch(override -> override.getCrop() == crop)
                || overrides.stream().anyMatch(override -> override.getCrop() == crop && stop.getPatches().contains(override.getPatch())))
                .collect(Collectors.toList());
    }

    private static List<SeedPolicy.DiaryOverride> inForce(PlayerState state, FarmingPreferences prefs) {
        return FarmingCatalogue.seedPolicy().getDiaryOverrides().stream().filter(override -> prefs.allows(override.getCrop())
                && DiaryTiers.completed(override.getDiaryArea(), override.getDiaryTier(), state) == CapabilityState.HAVE)
                .collect(Collectors.toList());
    }
}
