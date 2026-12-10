package com.larryfarming.farming.catalogue;

import com.larryfarming.farming.model.FarmingRun;
import java.util.*;
import java.util.stream.Collectors;

/**
 * Builds every run from the registry: a family's data from {@link Families}, and the sites
 * of that family on that book from {@link Site}, each worked by that book's stop.
 *
 * <p>A run lists its sites in the circuit's seat order, by the seat of each site's arrival,
 * and at one arrival in the order {@link Site} declares them.
 */
final class RunAssembler {

    private RunAssembler() {
    }

    /** Every run, in the order {@link Families#ALL} lists the families. */
    static List<FarmingRun> assemble() {
        return Families.ALL.stream().map(RunAssembler::assemble).collect(Collectors.toUnmodifiableList());
    }

    /** The family's run with its stops added; the family itself holds none. */
    private static FarmingRun assemble(FarmingRun family) {
        FarmingRun.FarmingRunBuilder run = family.toBuilder();
        // The sort is stable, so sites at one arrival keep their declared order.
        Site.values().stream().filter(site -> site.family() == family.getId() && site.books().contains(family.getSpellbook()))
                .sorted(Comparator.comparingInt(site -> Arrivals.seat(site.arrival())))
                .forEachOrdered(site -> run.stop(site.stop(family.getSpellbook())));
        return run.build();
    }
}
