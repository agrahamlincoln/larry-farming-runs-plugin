package com.larryfarming.farming.catalogue;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.model.*;
import java.util.*;
import lombok.Builder;
import lombok.Getter;
import lombok.experimental.Accessors;

/**
 * One place a run visits, as the stops table lists it: the family it belongs to, the stop
 * each spellbook works it by, what is true of its patch beyond the route there, and the
 * switch that drops it from its run.
 *
 * <p>A site has one identity whatever the book. Weiss on Arceuus and Weiss on Lunar are one
 * site with two stops, which differ only in their ladder and their terminal. A site outside
 * the herb family is on {@link Spellbook#ANY}.
 *
 * <p>The table's order is the order the sites at one arrival are worked in.
 *
 * <p>{@link PatchAttributes} and {@link FarmingCatalogue} build their tables from
 * {@link #values()}, so nothing loading the sites may reach either of them. Such a cycle reads
 * the sites half-built.
 */
@Getter
@Builder
@Accessors(fluent = true)
final class Site {

    /** The site's key, which never changes. */
    private final String name;
    private final RunId family;
    /** Each book's stop, in enum order. Every one works the same patches from the same arrival. */
    private final Map<Spellbook, RunStop> stops;
    /** What makes this site's patch a better home for a seed, or null when nothing does. */
    private final PatchAttributes.Entry attributes;
    /** The crop this site's patch keeps once it is disease-free, or null. */
    private final Crop claim;
    /** The {@code FarmingKeys} key that holds whether the runs visit it, or null for none. */
    private final String switchKey;
    /** The site named for a player, as its run's settings list it: "Weiss". */
    private final String switchLabel;

    /** Every site, in the table's order. */
    static List<Site> values() {
        return CatalogueLoader.loaded().sites;
    }

    /** The patch this site works, the first where it works several. */
    PatchRef patch() {
        return anyStop().primaryPatch();
    }

    /** Every patch this site works, the same on every book. */
    List<PatchRef> patches() {
        return anyStop().getPatches();
    }

    /** A stop of this site's, for what every book's stop shares: its patches and gates. */
    RunStop anyStop() {
        return stops.values().iterator().next();
    }

    /** The books whose run lists this site, in enum order. */
    Set<Spellbook> books() {
        return stops.keySet();
    }

    Arrival arrival() {
        return anyStop().getArrival();
    }

    /**
     * The stop this book's run works the site by: its ladder and terminal for that book.
     *
     * @throws IllegalArgumentException if no run on this book lists the site
     */
    RunStop stop(Spellbook book) {
        RunStop stop = stops.get(book);
        if (stop == null) {
            throw new IllegalArgumentException(name + " is on no " + book + " run");
        }
        return stop;
    }
}
