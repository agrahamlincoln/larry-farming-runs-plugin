package com.larryfarming.farming.detection;

import com.larryfarming.engine.ItemCounts;
import com.larryfarming.engine.farming.PatchType;
import com.larryfarming.farming.catalogue.CarryItems;
import com.larryfarming.farming.catalogue.Teleports;
import com.larryfarming.farming.engine.DailyTeleportLedger;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.PlayerState;
import java.util.*;
import java.util.stream.Collectors;
import lombok.AccessLevel;
import lombok.AllArgsConstructor;
import lombok.Getter;
import lombok.With;

/**
 * Answers what a player can currently do, both for single capabilities and for the
 * boolean expressions travel rungs are written as.
 *
 * <p>The game is the source, and the player is never asked; they may only declare what
 * their house holds before Larry has seen it. What cannot be read yet is either taken to be
 * absent (a house interior neither seen nor declared) or left
 * {@link CapabilityState#UNKNOWN}. An unknown route is still offered, but never preferred
 * over a certain one.
 *
 * <p>The {@code with} copies call the all-arguments constructor, which takes every field in
 * declaration order. They return this resolver only for an identical value, so
 * {@link #declaringHouse} keeps its own {@code equals} check for an equal one.
 */
@AllArgsConstructor(access = AccessLevel.PRIVATE)
public final class CapabilityResolver {

    /**
     * The book this resolver plans for: the one the trip will be walked on. Decides which
     * teleport spells are castable without a swap.
     */
    @Getter
    private final Spellbook book;

    /**
     * Today's spent rationed teleports, or null to skip allowance checks entirely. See
     * {@link #applyDailyLimit}.
     */
    private final DailyTeleportLedger dailyLedger;

    /** The instant {@link #dailyLedger} is read against, so its day rolls over correctly. */
    private final long nowEpochSec;

    /** What is growing in the player's patches, or {@link PatchSight#blind()} with nothing to offer. */
    private final PatchSight sight;

    /** What the house was last seen to hold, or {@link HouseSight#unseen()} with nothing to offer. */
    private final HouseSight house;

    /**
     * Whether the player's own position may answer a question. True for the stop they are
     * travelling to and false for every later stop, which they will have left by then.
     * Governs both {@link #teleport}'s already-there check and {@code STANDING_IN}, which
     * must switch together. See {@link #blindToPosition()}.
     */
    @With(AccessLevel.PRIVATE)
    private final boolean readsPosition;

    /** Travel methods the player has switched off. See {@link #switchingOff}. */
    @With(AccessLevel.PRIVATE)
    private final Set<TravelMethod> switchedOff;

    /** House items the player has declared built. See {@link #declaringHouse}. */
    @With(AccessLevel.PRIVATE)
    private final Set<Capability> houseDeclared;

    /**
     * The teleport already spent on the way to the next stop. Read only with
     * {@link #readsPosition}: it pays for the stop it was cast for, never a later one.
     */
    @With(AccessLevel.PRIVATE)
    private final TravelTaken taken;

    /**
     * The longest walk a route may ask for, in tiles. Its {@code with} copy is the same
     * resolver, offering no route that walks further than this many tiles.
     */
    @With
    @Getter
    private final int longestWalk;

    /**
     * The longest walk a route on a run that grows slowly may ask for. Its {@code with} copy is
     * the same resolver, with this limit kept for the runs that grow slowly. See {@link #limitedFor}.
     */
    @With
    private final int longestTreeWalk;

    /** Tiles a route that spends a consumable must save to rank above one that spends none. */
    @With
    @Getter
    private final int spendMargin;

    /** Cooldown teleports an earlier journey on the trip casts. See {@link #claiming}. */
    @With(AccessLevel.PRIVATE)
    private final Set<Capability> claimed;

    /**
     * {@link #resolveOwnership}'s answers during one plan. Ownership reads only the book, the
     * sight, the house and its declarations, so every copy keeping those four shares them.
     * A copy that changes any of the four takes a fresh one, as {@link #declaringHouse} does.
     */
    @With(AccessLevel.PRIVATE)
    private final Known known;

    /** Ownership verdicts, kept for the plan that worked them out. */
    private static final class Known {
        PlayerState.Recall during;
        final Map<Capability, CapabilityVerdict> verdicts = new EnumMap<>(Capability.class);
    }

    /**
     * A resolver for this book, weighing daily teleport allowances (a null ledger never finds
     * one exhausted), what is growing in the player's patches, and what their house was last
     * seen to hold. Without a sight, patch capabilities such as a grown spirit tree read as
     * absent; without a house, every house capability does.
     */
    public CapabilityResolver(Spellbook book, DailyTeleportLedger dailyLedger, long nowEpochSec, PatchSight sight, HouseSight house) {
        this(book, dailyLedger, nowEpochSec, sight, house, true, Set.of(), Set.of(), TravelTaken.NONE, Integer.MAX_VALUE, Integer.MAX_VALUE,
                RungOrder.SPEND_MARGIN, Set.of(), new Known());
    }

    /**
     * The same resolver, answering as though it did not know where the player was. Use it
     * for stops further down the trip, where the player's position will have changed.
     * Derived from this resolver so the two cannot drift in anything else they carry.
     */
    public CapabilityResolver blindToPosition() {
        return withReadsPosition(false);
    }

    /**
     * The same resolver, with these travel methods switched off. Feed it
     * {@code FarmingPreferences.travelOff()}.
     *
     * <p>A switched-off method fails every rung that needs it, wherever the rung leads: its
     * capabilities resolve as lacking, with the switch as the reason, and switched-off
     * tablets or Spellbook Swap never answer for a place. Routes, packing and skip reasons
     * all ask here, so all three follow the switch.
     */
    public CapabilityResolver switchingOff(Set<TravelMethod> methods) {
        return withSwitchedOff(methods);
    }

    /**
     * The same resolver, taking the player's word for these house items. Feed it
     * {@code FarmingPreferences.houseDeclared()}.
     *
     * <p>A declaration counts only for an item the house has not been seen to settle:
     * what was seen always wins, and a level or quest the player lacks still rules an item
     * out.
     */
    public CapabilityResolver declaringHouse(Set<Capability> declared) {
        // A declaration changes what is owned, so the copy keeps verdicts of its own.
        return declared.equals(houseDeclared) ? this : withHouseDeclared(declared).withKnown(new Known());
    }

    /**
     * The same resolver, with these cooldown teleports spent by an earlier journey on the trip:
     * a cooldown outlasts any trip, so each is used once.
     */
    public CapabilityResolver claiming(Set<Capability> spent) {
        return withClaimed(Set.copyOf(spent));
    }

    /** The same resolver, limiting walks to the loosest limit among the runs these patches are on. */
    public CapabilityResolver limitedForAny(List<PatchType> types) {
        return withLongestWalk(types.stream().mapToInt(type -> limitedFor(type).longestWalk).max().orElse(0));
    }

    /** The same resolver, limiting walks as the player asks for the run this patch is on. */
    public CapabilityResolver limitedFor(PatchType type) {
        return type != null && type.growsSlowly() ? withLongestWalk(longestTreeWalk) : this;
    }

    /**
     * The same resolver, knowing the teleport the player has spent on the way to the stop
     * they are heading for. That stop reads the teleport as taken: no runes, tablet or ring
     * to bring for it.
     */
    public CapabilityResolver travelling(TravelTaken spent) {
        return withTaken(spent);
    }

    /** Whether a spent teleport may answer for the stop this resolver plans. */
    public boolean hasTravelTaken() {
        return readsPosition && !taken.isNone();
    }

    /**
     * Whether this requirement names a travel item used up, or a place already teleported
     * to, on the way to the stop.
     */
    public boolean leansOnTravelTaken(Requirement requirement) {
        return hasTravelTaken() && (!Collections.disjoint(taken.getItems(), requirement.leafCapabilities())
                || !Collections.disjoint(taken.getPlaces(), requirement.leaves(Requirement.Kind.DESTINATION, Requirement::getDestination)));
    }

    /** The travel switch that fails this capability, or null while none does. */
    private TravelMethod switchFailing(Capability capability) {
        TravelMethod method = TravelMethod.of(capability);
        return method != null && switchedOff.contains(method) ? method : null;
    }

    /** Whether the player has paid the fare on the way to this arrival. */
    public boolean farePaidFor(Arrival arrival) {
        return arrival.name().equals(taken.getFareFor());
    }

    /** Whether this resolver may answer from where the player is standing. */
    public boolean readsPosition() {
        return readsPosition;
    }

    /**
     * How this player would reach a place today: standing there already, then spell, then
     * a tablet they have not switched off.
     *
     * @param swap whether to go by Spellbook Swap instead, which the player may have switched off
     */
    TeleportPlanner.Choice teleport(Destination destination, PlayerState state, boolean swap) {
        if (swap && switchedOff.contains(TravelMethod.SPELLBOOK_SWAP)) {
            return new TeleportPlanner.Choice(null, CapabilityState.LACK, TravelMethod.SPELLBOOK_SWAP.switchedOffReason());
        }
        // Taken already: no means, so the bag asks for nothing, as for a player standing in the
        // place's zone.
        if (readsPosition && taken.reached(destination)) {
            return new TeleportPlanner.Choice(null, CapabilityState.HAVE, "you have teleported to " + destination.getDisplayName());
        }
        return swap ? TeleportPlanner.bySwap(destination, state, book, readsPosition, runesToFetch())
                : TeleportPlanner.best(destination, state, book, readsPosition, tabletsOff(destination), runesToFetch());
    }

    /**
     * {@link #teleport}, for the place a rung arrives at: by Spellbook Swap where the rung
     * names the swap.
     */
    public TeleportPlanner.Choice teleportFor(Requirement rung, Destination destination, PlayerState state) {
        return teleport(destination, state, rung.contains(Requirement.reachBySwap(destination)));
    }

    /**
     * The switch that refuses this place's tablet, or null while the tablet is allowed. Each
     * tablet's switch draws that tablet, so the item names it. The house's furniture draws
     * the house tab too, so only a tablet switch counts.
     */
    private TravelMethod tabletsOff(Destination destination) {
        for (TeleportMeans means : Teleports.to(destination)) {
            for (TravelMethod method : switchedOff) {
                if (means.isTablet() && method.getGroup() == TravelMethod.Group.TABLETS && method.getIconItemId() == means.getItemId()) {
                    return method;
                }
            }
        }
        return null;
    }

    /** The combination runes the player lets Larry take from the bank. Each one's switch draws that rune. */
    public Set<Rune> runesToFetch() {
        Set<Rune> runes = EnumSet.copyOf(RunePurse.FETCHABLE);
        runes.removeIf(rune -> switchedOff.stream().anyMatch(method -> method.getIconItemId() == rune.getItemId()));
        return runes;
    }

    /**
     * What the player can do about this one capability, and why we think so. A capability
     * whose travel method the player switched off is lacking, whatever they own.
     */
    public CapabilityVerdict resolve(Capability capability, PlayerState state) {
        TravelMethod off = switchFailing(capability);
        if (off != null) {
            return CapabilityVerdict.lack(CapabilityVerdict.Source.DECLARED, off.switchedOffReason());
        }
        if (readsPosition && taken.used(capability)) {
            return CapabilityVerdict.detected(
                    "you have used your " + capability.getDisplayName() + " on the way");
        }
        if (claimed.contains(capability)) {
            return CapabilityVerdict.ruledOut(
                    "an earlier stop on this trip uses your " + capability.getDisplayName());
        }
        if (CapabilitySources.cooldownEndsAt(capability, state) > nowEpochSec) {
            return CapabilityVerdict.ruledOut(capability.getDisplayName() + " is cooling down");
        }
        CapabilityVerdict verdict = resolveOwnership(capability, state);
        if (verdict.getState() != CapabilityState.HAVE) {
            return verdict;
        }
        CapabilityVerdict rationed = applyDailyLimit(capability, state);
        return rationed != null ? rationed : verdict;
    }

    /** {@link #resolve}, before today's teleport allowance gets a say. */
    private CapabilityVerdict resolveOwnership(Capability capability, PlayerState state) {
        // Every rung of every route asks this, so a plan answers each capability once.
        PlayerState.Recall recall = state != null ? state.getRecall() : null;
        if (recall == null) {
            return ownership(capability, state);
        }
        if (known.during != recall) {
            known.during = recall;
            known.verdicts.clear();
        }
        CapabilityVerdict verdict = known.verdicts.get(capability);
        if (verdict == null) {
            verdict = ownership(capability, state);
            known.verdicts.put(capability, verdict);
        }
        return verdict;
    }

    private CapabilityVerdict ownership(Capability capability, PlayerState state) {
        // A spell on another book is a LACK for this plan, whatever the account has
        // unlocked. ANY means no book is settled, so it falls through to the rules.
        Spellbook needs = CapabilitySources.spellbookFor(capability);
        if (needs != null && book != Spellbook.ANY && needs != book) {
            return CapabilityVerdict.ruledOut(
                    capability.getDisplayName() + " is on the " + needs.getDisplayName()
                            + " spellbook. You are on the " + book.getDisplayName() + " spellbook");
        }
        CapabilityVerdict detected = CapabilitySources.resolve(capability, state, sight, house, houseDeclared);
        // A rule can still answer UNKNOWN, e.g. a varbit the login scan has not read, and so
        // does a capability with no rule.
        if (detected.getState() != CapabilityState.UNKNOWN) {
            return detected;
        }
        return CapabilityVerdict.unknown("not sure whether you have " + capability.getDisplayName());
    }

    /**
     * Downgrades an owned capability to {@code LACK} when today's allowance for it is
     * spent, or returns null to leave the ownership verdict standing.
     *
     * <p>The allowance belongs to the tier the player holds, not the tier a chain names: a
     * chain asking for Explorer's ring 2 from a player holding ring 3 has no daily limit.
     * Every tier of the family is re-resolved through {@link #resolveOwnership} (not
     * {@link #resolve}, which would recurse) and {@link Capability#bestHeldTier} picks the
     * one to ask the ledger about.
     */
    private CapabilityVerdict applyDailyLimit(Capability capability, PlayerState state) {
        if (dailyLedger == null) {
            return null;
        }
        Capability held = capability;
        // Substituting the held tier may only relax a ration, never impose one. An
        // Ardougne cloak 1's Monastery teleport is unlimited, and must not inherit cloak 2's
        // farm-teleport limit.
        if (capability.isRationedDaily() && capability.getTierFamily() != Capability.TierFamily.NONE) {
            held = Capability.bestHeldTier(capability.getTierFamily(), Arrays.stream(Capability.values())
                    .filter(tier -> tier.getTierFamily() == capability.getTierFamily()
                            && resolveOwnership(tier, state).getState() == CapabilityState.HAVE).collect(Collectors.toList()));
        }
        return held != null && held.isRationedDaily() && dailyLedger.isExhausted(held, nowEpochSec)
                ? CapabilityVerdict.ruledOut("you have used today's " + held.getDisplayName() + " teleports")
                : null;
    }

    /**
     * Whether a travel rung's requirement holds.
     *
     * <p>{@code reachedPatches} maps the stops already planned for this run to how sure each
     * one is, so a rung like "run north from the Falador tree patch" is free for a player
     * going there anyway. A rung standing on an uncertain stop inherits its uncertainty.
     */
    public CapabilityState evaluate(Requirement requirement, PlayerState state, Map<PatchRef, CapabilityState> reachedPatches) {
        return evaluateGranting(requirement, null, state, reachedPatches);
    }

    /**
     * {@link #evaluate}, reading one sub-expression as held. Asks whether a rung would hold
     * but for that part, such as a fairy ring rung but for a way to stand at a ring.
     *
     * @param granted the part read as held, or null for none
     */
    public CapabilityState evaluateGranting(Requirement requirement, Requirement granted,
            PlayerState state, Map<PatchRef, CapabilityState> reachedPatches) {
        if (granted != null && requirement.equals(granted)) {
            return CapabilityState.HAVE;
        }
        switch (requirement.getKind()) {
            case CAPABILITY:
                return resolve(requirement.getCapability(), state).getState();
            case DESTINATION:
                return teleport(requirement.getDestination(), state, requirement.isBySwap()).getState();
            case REACHED_PATCH:
                return reachedPatches == null ? CapabilityState.LACK : reachedPatches.getOrDefault(requirement.getPatch(),
                                CapabilityState.LACK);
            // Never UNKNOWN: a wrongly assumed position costs the teleport the player did
            // not pack, so an unread region is a no.
            case STANDING_IN:
                return readsPosition && state != null && requirement.getZone().covers(state.getRegionId()) ? CapabilityState.HAVE
                        : CapabilityState.LACK;
            case ALL:
            case ANY: {
                List<CapabilityState> states = new ArrayList<>(requirement.getParts().size());
                for (Requirement part : requirement.getParts()) {
                    states.add(evaluateGranting(part, granted, state, reachedPatches));
                }
                return requirement.getKind() == Requirement.Kind.ALL ? CapabilityState.all(states) : CapabilityState.any(states);
            }
            default:
                throw new IllegalArgumentException("unknown requirement kind " + requirement.getKind());
        }
    }

    /**
     * The capabilities this rung leans on for this player, which can be fewer than it
     * mentions. Under an "or" only the taken branch counts (see {@link #takenBranch}).
     * When no branch is settled, every capability the "or" mentions stands.
     */
    public Set<Capability> reliedOn(Requirement requirement, PlayerState state, Map<PatchRef, CapabilityState> reachedPatches) {
        switch (requirement.getKind()) {
            // A travel item already used up on the way has nothing left to pack.
            case CAPABILITY:
                return readsPosition && taken.used(requirement.getCapability()) ? Collections.emptySet()
                        : Collections.singleton(requirement.getCapability());
            case ALL: {
                Set<Capability> needed = new LinkedHashSet<>();
                for (Requirement part : requirement.getParts()) {
                    needed.addAll(reliedOn(part, state, reachedPatches));
                }
                return needed;
            }
            case ANY: {
                Requirement taken = takenBranch(requirement, state, reachedPatches);
                return taken != null ? reliedOn(taken, state, reachedPatches) : requirement.leafCapabilities();
            }
            // A destination is packed for from the teleport the planner chooses (see
            // reliedOnDestination). A reached patch and a position name ground, not anything
            // to bring.
            default:
                return Collections.emptySet();
        }
    }

    /**
     * The place this rung actually travels to for this player, or null when it names none.
     *
     * <p>The counterpart of {@link #reliedOn} for rungs that are an "or" of items and a place,
     * such as the fairy ring approaches with a Salve graveyard teleport among them. The bag
     * packs the teleport chosen to reach the place.
     *
     * <p>Only the taken branch counts. An "or" nothing settles contributes no destination,
     * unlike {@code reliedOn}'s widest-answer fallback, because a teleport named in error is a
     * consumable withdrawn and spent.
     */
    public Destination reliedOnDestination(Requirement requirement, PlayerState state, Map<PatchRef, CapabilityState> reachedPatches) {
        switch (requirement.getKind()) {
            case DESTINATION:
                return requirement.getDestination();
            case ALL:
                return requirement.getParts().stream().map(part -> reliedOnDestination(part, state, reachedPatches))
                        .filter(Objects::nonNull).findFirst().orElse(null);
            case ANY: {
                Requirement taken = takenBranch(requirement, state, reachedPatches);
                return taken == null ? null : reliedOnDestination(taken, state, reachedPatches);
            }
            default:
                return null;
        }
    }

    /**
     * The branch of an "or" the player would take: the first {@code HAVE}, else the first
     * {@code UNKNOWN}, or null when every branch is a {@code LACK}.
     *
     * <p>That is the branch the route took: the planner weighs every unknown alike except an
     * unsettled {@code REACHED_PATCH}, and the catalogue never puts one under an "or".
     *
     * <p>Public so the planner can rank a rung by the walk of the way in it takes, from the
     * same answer the bag packs for.
     */
    public Requirement takenBranch(Requirement requirement, PlayerState state, Map<PatchRef, CapabilityState> reachedPatches) {
        Requirement taken = firstMatching(requirement, state, reachedPatches, CapabilityState.HAVE);
        return taken != null ? taken : firstMatching(requirement, state, reachedPatches, CapabilityState.UNKNOWN);
    }

    /** The first part of an "or" in the state asked for. */
    private Requirement firstMatching(Requirement requirement, PlayerState state,
            Map<PatchRef, CapabilityState> reachedPatches, CapabilityState wanted) {
        return requirement.getParts().stream().filter(part -> evaluate(part, state, reachedPatches) == wanted).findFirst().orElse(null);
    }

    /**
     * How far a rung is from holding, nearest first after {@link #NONE}. A skip names the
     * best-ranked rung with the nearest gap.
     */
    public enum Gap {
        /** Nothing to name: the rung holds, or it wants only ground the run does not cover. */
        NONE,
        /**
         * Only a restock of what the player already has: runes for a spell on the open book
         * whose level and quest are met, or charges for an item they own.
         */
        RESTOCK,
        /**
         * Only a teleport to a place: a spell short of its Magic level, or a tablet to buy.
         */
        TELEPORT,
        /** Items the player has none of, and could buy, make or win today. */
        ITEM,
        /**
         * A quest, diary, level or other flag, or a switch the player turned off. Also an
         * item or a place behind one the player lacks: a skill cape below 99, a quest's
         * reward, a tablet whose quest is unfinished.
         */
        UNLOCK
    }

    /**
     * The gap between a rung and this player. An "all" is as far as its farthest part, an
     * "or" as near as its nearest, and an "or" with a branch held has no gap. Reached patches
     * and positions count as no gap, as in {@link #explainShortfall}.
     */
    public Gap gapTo(Requirement requirement, PlayerState state) {
        if (evaluate(requirement, state, null) == CapabilityState.HAVE) {
            return Gap.NONE;
        }
        switch (requirement.getKind()) {
            case CAPABILITY:
                return gapToCapability(requirement.getCapability(), state);
            case DESTINATION:
                return gapToPlace(requirement, state);
            case ALL:
                return requirement.getParts().stream().map(part -> gapTo(part, state)).max(Comparator.naturalOrder()).orElse(Gap.NONE);
            case ANY:
                return requirement.getParts().stream().map(part -> gapTo(part, state)).filter(gap -> gap != Gap.NONE)
                        .min(Comparator.naturalOrder()).orElse(Gap.NONE);
            // A reached patch or a position.
            default:
                return Gap.NONE;
        }
    }

    /**
     * The gap to a capability the player lacks.
     *
     * <p>A carried item the player owns yet cannot use is a restock: an empty Book of the Dead,
     * or an Explorer's ring with today's teleports spent. An item whose source asks for
     * something the player lacks, such as a cape behind every diary, is an unlock, and so is
     * an item the player switched off. Any other item read from the bank is one to get, and
     * anything read from a flag is an unlock.
     */
    private Gap gapToCapability(Capability capability, PlayerState state) {
        if (switchFailing(capability) != null) {
            return Gap.UNLOCK;
        }
        CarryItems.Carry carry = CarryItems.forCapability(capability);
        if (carry != null && Arrays.stream(carry.getItemIds()).anyMatch(itemId -> ItemCounts.ownsAny(state, itemId))) {
            return Gap.RESTOCK;
        }
        return capability.getDetectability() == Capability.Detectability.ITEM && !CapabilitySources.isBarredFromGetting(capability, state)
                ? Gap.ITEM : Gap.UNLOCK;
    }

    /**
     * The gap to a place the player cannot reach.
     *
     * <p>A spell on the open book short only of runes is a restock, and any other way in that
     * no unfinished quest bars is a teleport to get. A place whose every way in waits on a
     * quest, or on tablets or a swap the player switched off, is an unlock.
     */
    private Gap gapToPlace(Requirement place, PlayerState state) {
        Destination destination = place.getDestination();
        if (place.isBySwap()) {
            return !switchedOff.contains(TravelMethod.SPELLBOOK_SWAP) && TeleportPlanner.isOpenBySwap(destination, state, book)
                    ? Gap.TELEPORT : Gap.UNLOCK;
        }
        if (TeleportPlanner.wantsOnlyRunes(destination, state, book, runesToFetch())) {
            return Gap.RESTOCK;
        }
        return TeleportPlanner.isOpenToGet(destination, state, book, tabletsOff(destination) == null) ? Gap.TELEPORT : Gap.UNLOCK;
    }

    /**
     * What stands between a rung and the player, to explain a skip: the reasons for the
     * first two unmet destinations and capabilities, or "" when nothing is missing.
     *
     * <p>Ignores reached patches. A rung that fell through because the run skips its
     * neighbouring patch has no item to name.
     */
    public String explainShortfall(Requirement requirement, PlayerState state) {
        Set<Destination> places = new LinkedHashSet<>();
        Set<Capability> capabilities = new LinkedHashSet<>();
        collectExplained(requirement, state, places, capabilities);
        List<String> missing = new ArrayList<>();
        for (Destination destination : places) {
            TeleportPlanner.Choice choice = teleportFor(requirement, destination, state);
            // Varrock and the Grand Exchange share a spell and a tablet, so both can give
            // the same reason; it reads once.
            if (choice.getState() != CapabilityState.HAVE && !missing.contains(choice.getBecause())) {
                missing.add(choice.getBecause());
            }
        }
        for (Capability capability : capabilities) {
            CapabilityVerdict verdict = resolve(capability, state);
            if (verdict.getState() != CapabilityState.HAVE) {
                missing.add(verdict.getBecause());
            }
        }
        // Empty for nothing missing, the one reason alone, or the first two joined.
        return String.join(", and ", missing.subList(0, Math.min(2, missing.size())));
    }

    /**
     * The places and capabilities a shortfall names, in the order the requirement lists
     * them. Under an "or", a way in that also asks for a capability the player lacks is left
     * out while another way stays open. Without the medium Varrock diary the Grand Exchange
     * landing is no way in, and naming it would point the player at a landing they cannot
     * choose, or spend one of the two reasons on it.
     */
    private void collectExplained(Requirement requirement, PlayerState state, Set<Destination> places, Set<Capability> capabilities) {
        switch (requirement.getKind()) {
            case DESTINATION:
                places.add(requirement.getDestination());
                return;
            case CAPABILITY:
                capabilities.add(requirement.getCapability());
                return;
            case ALL:
                for (Requirement part : requirement.getParts()) {
                    collectExplained(part, state, places, capabilities);
                }
                return;
            case ANY: {
                // Open unless the way is an "and" that asks, directly, for a capability the player lacks.
                List<Requirement> open = requirement.getParts().stream().filter(way -> way.getKind() != Requirement.Kind.ALL
                        || way.getParts().stream().noneMatch(part -> part.getKind() == Requirement.Kind.CAPABILITY
                                && resolve(part.getCapability(), state).getState() == CapabilityState.LACK)).collect(Collectors.toList());
                for (Requirement way : open.isEmpty() ? requirement.getParts() : open) {
                    collectExplained(way, state, places, capabilities);
                }
                return;
            }
            default:
                return;
        }
    }
}
