package com.larryfarming.farming.catalogue;

import com.larryfarming.farming.model.Preset;
import com.larryfarming.farming.model.SeedPolicy;
import java.util.List;
import java.util.stream.Collectors;

/**
 * The herb seed rotation, read from the preset's choices, and the diary claims the sites
 * carry.
 */
final class Seeds {

    private Seeds() {
    }

    static SeedPolicy policy() {
        Preset preset = Preset.DEFAULT;
        // The one claim is Falador's magic, which the preset can switch off.
        return new SeedPolicy(preset.getHerbRanking(), preset.isMagicAtFaladorWithEliteDiary() ? Site.values().stream()
                .filter(site -> site.claim() != null).map(site -> new SeedPolicy.Claim(site.patch(), site.claim()))
                .collect(Collectors.toUnmodifiableList()) : List.of(),
                preset.getGoodSeedsPerRun());
    }
}
