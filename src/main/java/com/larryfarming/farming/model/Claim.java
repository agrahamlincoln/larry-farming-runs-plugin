package com.larryfarming.farming.model;

import com.larryfarming.engine.farming.Crop;
import lombok.Value;

/**
 * A crop one patch keeps for itself once disease cannot touch it there. The elite
 * Falador diary makes the Falador tree patch disease-free, so it takes magic saplings
 * while other patches keep yew.
 */
@Value
public class Claim {
    PatchRef patch;
    Crop crop;
}
