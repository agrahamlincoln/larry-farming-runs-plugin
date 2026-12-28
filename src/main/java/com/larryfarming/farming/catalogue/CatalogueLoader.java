package com.larryfarming.farming.catalogue;

import com.larryfarming.data.Tables;
import com.larryfarming.engine.farming.Crop;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.Skill;
import java.util.*;
import java.util.function.UnaryOperator;

/**
 * Reads the stops table: the approaches onto the travel networks, the arrivals in circuit
 * order, and every site with the stop each spellbook works it by.
 *
 * <p>Each line is a verb and its cells. A stop's lines name the {@link RunStop.Builder}
 * method they call ({@code at}, {@code accessGate}, {@code plants}, ...), or the
 * {@link RunStop.TerminalBehavior} they state ({@code skipIfUnreachable},
 * {@code noAlternative}, {@code noFallbackGiven}). A rung line names the
 * {@link TravelOption} it makes ({@code via},
 * {@code to}, {@code swapTo}), and the lines after it until the next rung
 * change that rung ({@code walks}, {@code banks}, {@code fare}, {@code floor}, ...). Rungs
 * under an {@code arrival} line are its combined chain.
 *
 * <p>A requirement is a capability's name, {@code reach:DESTINATION},
 * {@code swap:DESTINATION}, {@code patch:KEY}, {@code zone:ZONE}, an approach's way as
 * {@code @NAME}, or {@code all(...)} and {@code any(...)} over those, comma-separated.
 *
 * <p>Each ladder is listed in rank ({@link RungOrder}), before any account's own figures
 * are added. Every line follows the one it belongs to, so nothing here checks for that.
 */
final class CatalogueLoader {

    /** The approach whose way is some way to stand at a fairy ring. */
    static final String FAIRY_RING_APPROACH = "RING";

    private static final CatalogueLoader LOADED = new CatalogueLoader();

    /** Every approach a rung's walk leaves out, by the name rungs cite it by, in file order. */
    final Map<String, Approach> approaches = new LinkedHashMap<>();
    /** Each arrival's seat on the circuit, in circuit order, counted from 0. */
    final Map<Arrival, Integer> seats = new LinkedHashMap<>();
    /** Each arrival's combined chain, ranked; empty for most. */
    final Map<Arrival, List<TravelOption>> combined = new EnumMap<>(Arrival.class);
    /** Every site, in declaration order. */
    final List<Site> sites = new ArrayList<>();
    /** The guild patches a contract can name. */
    final List<PatchRef> contractPatches = new ArrayList<>();
    /** The patch that settles each capability that is a patch question. */
    final Map<Capability, PatchRef> patchFor = new EnumMap<>(Capability.class);

    // What the lines read so far have left open: each line adds to the approach, site, stop or
    // rung above it.
    private String approach;
    private List<Approach.Leg> legs;
    /** Where rung lines go: an arrival's combined chain or the open stop's ladder. */
    private List<TravelOption> rungs;
    private Site.SiteBuilder site;
    private Map<Spellbook, RunStop> siteStops;
    private List<PatchAttributes.BonusTier> yieldTiers;
    private List<PatchAttributes.BonusTier> xpTiers;
    private boolean picked;
    private RunStop.Builder stop;
    private List<Spellbook> books;

    private CatalogueLoader() {
        Tables.read("/com/larryfarming/stops.tsv").forEach(this::apply);
        finishSite();
        combined.replaceAll((arrival, chain) -> List.copyOf(chain));
    }

    static CatalogueLoader loaded() {
        return LOADED;
    }

    private void apply(Tables.Row row) {
        String verb = row.text(0);
        switch (verb) {
            case "approach":
                approach = row.text(1);
                legs = new ArrayList<>();
                break;
            case "leg":
                legs.add(Approach.leg(requirement(row, 1), row.integer(2), row.constant(TravelOption.Cost.class, 3), row.integer(4)));
                approaches.put(approach, Approach.of(legs.toArray(new Approach.Leg[0])));
                break;
            case "arrival":
                Arrival arrival = row.constant(Arrival.class, 1);
                seats.put(arrival, seats.size());
                rungs = new ArrayList<>();
                combined.put(arrival, rungs);
                break;
            case "contract":
                contractPatches.add(PatchRef.named(row.text(1)));
                break;
            case "patchFor":
                patchFor.put(row.constant(Capability.class, 1), PatchRef.named(row.text(2)));
                break;

            // --- A site and what is true of its patch ---------------------------
            case "site":
                finishSite();
                siteStops = new EnumMap<>(Spellbook.class);
                site = Site.builder().name(row.text(1)).family(row.constant(RunId.class, 2)).stops(siteStops);
                picked = false;
                break;
            case "switch":
                site.switchKey(row.text(1)).switchLabel(row.text(2));
                break;
            // FarmingKeys reads the pick's keys; here it marks the site's stops picked.
            case "pick":
                picked = true;
                break;
            case "attributes":
                // The tier lines below this one fill the lists.
                yieldTiers = new ArrayList<>();
                xpTiers = new ArrayList<>();
                site.attributes(new PatchAttributes.Entry(row.flag(1, "immune"), row.optionalText(2), row.optionalText(3),
                        row.optionalText(4), yieldTiers, xpTiers, row.flag(5, "easy"), row.flag(6, "reserved")));
                break;
            case "yieldTier":
            case "xpTier":
                (verb.equals("yieldTier") ? yieldTiers : xpTiers).add(
                        new PatchAttributes.BonusTier(row.text(1), row.text(2), row.integer(3)));
                break;
            case "claim":
                site.claim(row.constant(Crop.class, 1));
                break;

            // --- A stop, one RunStop.Builder call a line ------------------------
            case "stop":
                finishStop();
                books = row.constants(Spellbook.class, 1);
                stop = RunStop.builder(Arrays.stream(row.text(2).split(",")).map(PatchRef::named).toArray(PatchRef[]::new))
                        .picked(picked);
                rungs = new ArrayList<>();
                break;
            case "at":
                stop.at(row.constant(Arrival.class, 1));
                break;
            case "accessGate":
                stop.accessGate(row.constant(Capability.class, 1));
                break;
            case "gate":
                stop.gate(UnlockGate.builder().skill(row.optionalConstant(Skill.class, 1)).level(row.integer(2))
                        .boostedFromLevel(row.integer(3)).recommendedFromLevel(row.integer(4)).diaryArea(row.optionalText(5))
                        .diaryTier(row.optionalText(6)).build());
                break;
            case "actions":
                stop.actions(row.constants(RunStop.StopAction.class, 1));
                break;
            case "plants":
                stop.plants(row.constant(Crop.class, 1));
                break;
            case "optional":
                stop.optional(row.text(1));
                break;
            case "errand":
                stop.errand(row.text(1));
                break;
            case "everyNthRun":
                stop.everyNthRun(row.integer(1));
                break;
            case "skipIfUnreachable":
                stop.terminal(RunStop.TerminalBehavior.SKIP_PATCH);
                break;
            case "noAlternative":
                stop.terminal(RunStop.TerminalBehavior.NO_ALTERNATIVE);
                break;
            case "noFallbackGiven":
                stop.terminal(RunStop.TerminalBehavior.UNSTATED);
                break;

            // --- A rung, and the lines that change the rung above them ----------
            case "via":
                rungs.add(TravelOption.via(requirement(row, 1), row.text(2)));
                break;
            case "to":
                Destination to = row.constant(Destination.class, 1);
                rungs.add(row.width() == 4 ? TravelOption.to(to, requirement(row, 2), row.text(3))
                        : TravelOption.to(to, row.text(2)));
                break;
            case "swapTo":
                rungs.add(TravelOption.swapTo(row.constant(Destination.class, 1), row.text(2)));
                break;
            case "walks":
                change(rung -> rung.withWalk(row.integer(1), row.constant(TravelOption.Cost.class, 2)).withTicks(row.integer(3)));
                break;
            case "banks":
            case "banksUpstairs":
                change(rung -> rung.withBank(row.integer(1), verb.equals("banksUpstairs"),
                        row.constant(Bank.class, 2)));
                break;
            case "fare":
                change(rung -> rung.withFare(row.integer(1)));
                break;
            case "floor":
                change(TravelOption::asFloor);
                break;
            case "onlyWhenCertain":
                change(TravelOption::onlyWhenCertain);
                break;
            case "onlyFromAstart":
                change(TravelOption::onlyFromAstart);
                break;
            default:
                throw row.error("no verb " + verb);
        }
    }

    private void change(UnaryOperator<TravelOption> edit) {
        int last = rungs.size() - 1;
        rungs.set(last, edit.apply(rungs.get(last)));
    }

    private void finishStop() {
        if (stop != null) {
            RunStop built = stop.chain(rungs).build();
            books.forEach(book -> siteStops.put(book, built));
            stop = null;
        }
    }

    private void finishSite() {
        finishStop();
        if (site != null) {
            sites.add(site.build());
        }
    }

    private Requirement requirement(Tables.Row row, int column) {
        String text = row.text(column);
        int[] at = {0};
        Requirement parsed = requirement(row, text, at);
        if (at[0] != text.length()) {
            throw row.error("trailing text in requirement " + text);
        }
        return parsed;
    }

    /** The requirement starting at {@code at[0]}, leaving {@code at[0]} just past it. */
    private Requirement requirement(Tables.Row row, String text, int[] at) {
        int start = at[0];
        while (at[0] < text.length() && "(),".indexOf(text.charAt(at[0])) < 0) {
            at[0]++;
        }
        String word = text.substring(start, at[0]);
        if (at[0] < text.length() && text.charAt(at[0]) == '(') {
            List<Requirement> parts = new ArrayList<>();
            do {
                at[0]++;
                parts.add(requirement(row, text, at));
            } while (at[0] < text.length() && text.charAt(at[0]) == ',');
            if (at[0] >= text.length() || text.charAt(at[0]) != ')') {
                throw row.error("unclosed " + word + "( in " + text);
            }
            at[0]++;
            Requirement[] array = parts.toArray(new Requirement[0]);
            if (word.equals("all")) {
                return Requirement.all(array);
            }
            if (word.equals("any")) {
                return Requirement.any(array);
            }
            throw row.error("no requirement group " + word);
        }
        if (word.startsWith("@")) {
            Approach named = approaches.get(word.substring(1));
            if (named == null) {
                throw row.error("no approach " + word + " above this line");
            }
            return named.getWay();
        }
        int colon = word.indexOf(':');
        String value = word.substring(colon + 1);
        try {
            switch (colon < 0 ? "" : word.substring(0, colon)) {
                case "":
                    return Requirement.cap(Capability.valueOf(word));
                case "reach":
                    return Requirement.reach(Destination.valueOf(value));
                case "swap":
                    return Requirement.reachBySwap(Destination.valueOf(value));
                case "patch":
                    return Requirement.reachedPatch(PatchRef.named(value));
                case "zone":
                    return Requirement.standingIn(Zone.valueOf(value));
                default:
                    throw row.error("no requirement kind in " + word);
            }
        } catch (IllegalArgumentException e) {
            throw row.error("no requirement " + word);
        }
    }
}
