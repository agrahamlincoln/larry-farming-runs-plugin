package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.catalogue.FarmingCatalogue;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import java.util.*;
import java.util.stream.Collectors;

/**
 * The {@linkplain Claim claims} in force: one patch that takes a crop every other patch of
 * its family gives up once disease cannot touch it.
 *
 * <p>The elite Falador diary makes the Falador Park tree patch disease-free, so magic
 * saplings go there and nowhere else. Before the diary a ticked magic is an ordinary rung
 * of the tree run's ladder.
 *
 * <p>A claim never plants an unticked crop, and an unknown diary reads as not done, as in
 * {@link PatchPriority}.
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
        for (Claim claim : inForce(state, prefs)) {
            if (claim.getPatch().equals(patch) && SeedSelector.knownToHold(claim.getCrop(), state, 1, prefs)) {
                return claim.getCrop();
            }
        }
        return null;
    }

    /** The crops kept for a claim's patch, which every other patch goes without. */
    static Set<Crop> withheld(PlayerState state, FarmingPreferences prefs) {
        return inForce(state, prefs).stream().map(Claim::getCrop).collect(Collectors.toSet());
    }

    /**
     * What this stop could be filled from: the run's ladder less the withheld crops, with
     * the stop's own claimed crop put back.
     */
    static List<Crop> ladderAt(List<Crop> ladder, RunStop stop, PlayerState state, FarmingPreferences prefs) {
        List<Claim> claims = inForce(state, prefs);
        // A crop is withheld when some claim keeps it and none of those is for a patch here.
        return ladder.stream().filter(crop -> claims.stream().noneMatch(claim -> claim.getCrop() == crop)
                || claims.stream().anyMatch(claim -> claim.getCrop() == crop && stop.getPatches().contains(claim.getPatch())))
                .collect(Collectors.toList());
    }

    private static List<Claim> inForce(PlayerState state, FarmingPreferences prefs) {
        return FarmingCatalogue.claims().stream().filter(claim -> prefs.allows(claim.getCrop())
                && PatchPriority.diseaseFree(claim.getPatch(), state)).collect(Collectors.toList());
    }
}
