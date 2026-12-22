package com.larryfarming.snapshot;

import java.util.List;
import lombok.Builder;
import lombok.Value;
import net.runelite.api.coords.WorldPoint;

/**
 * One line of a farming walkthrough: where to go, and how to get there or why not to.
 *
 * <p>Built by name rather than by position, like {@link FarmingAdvice}: with this many
 * {@code String} fields, a transposed pair would compile and put one patch's sentence under
 * another's heading.
 */
@Value
@Builder(toBuilder = true)
public class FarmingStopAdvice {

    /** What to do about this stop. */
    public enum Outcome {
        VISIT,
        /** A patch whose only route is too slow to be worth the trip. */
        SKIP,
        /** Nothing reaches it, and the route table says so. */
        UNREACHABLE,
        /**
         * Every route the table holds has failed and it names no fallback. Not a dead end:
         * the patch may still be reachable on foot.
         */
        UNROUTED
    }

    /**
     * What kind of row this is.
     *
     * <p>A bank has no {@link com.larryfarming.farming.model.PatchRef}, crop or timer, so it is not
     * a {@code RunStop}. A bank row reuses the destination, route and action fields and is
     * told apart by this discriminator.
     *
     * <p>Defaults to {@code PATCH} rather than being nullable, so no reader has to fold a
     * null into the common case.
     */
    public enum Kind {
        /** A place with patches at it. */
        PATCH,
        /**
         * A bank the trip stops at: the one {@code InventorySim} places where the bag gets
         * tightest for this player's load, or, partway round, a bank the trip passes that
         * holds something the stops after it want.
         *
         * <p>The first is recommended, not required: the tool leprechaun at every patch notes
         * produce, so a farm run's bag never truly fills. It and {@link #BANK_OPTIONAL} sit on
         * one scale of recommendation, so neither is worded as an order.
         */
        BANK,
        /**
         * A bank the trip walks past that the planner graded but did not pick, with nothing
         * the player set off without. Shown so the player can choose to unload early. Drawn
         * quieter than a {@link #BANK} so the recommended stop stays findable.
         */
        BANK_OPTIONAL,
        /**
         * The bank the player is already standing at, and what to take out of it. Partway
         * round a trip, the next bank they open: while it lists something to take out it is
         * named, with its tiles, where a bank is known for it.
         *
         * <p>It takes no number in the sequence and does not count toward the header's stop
         * tally, even where it is named. Otherwise drawn like a {@link #BANK}: the same margin mark,
         * the same white heading, and never hidden by the offered-banks switch.
         */
        BANK_START,
        /**
         * The bag fills here and there is no bank in reach to empty it into. The player
         * must shed something or come back another day, so the walkthrough says so rather
         * than stranding them at a patch they cannot work.
         */
        OVERFLOW
    }

    @Builder.Default
    Kind kind = Kind.PATCH;

    /**
     * The patch as the game names it, or the place when the row covers several patches.
     *
     * <p>Display text only. Nothing keys off it: patches persist on region and varbit.
     */
    String patchName;

    /**
     * The arrival a patch row stands for, by its constant name; null on other rows. Unique
     * within a plan where the name is not: the Falador farm's herb patch and the Falador
     * park tree both read "Falador".
     */
    String arrival;

    Outcome outcome;

    /** What to do, imperative: "Icy basalt to Weiss". Empty when not visiting. */
    String instruction;

    /**
     * The work already waiting here — "Check maple", "Harvest ×3", "Cure toadflax" — one
     * entry per thing the player does, in the order they do it. Empty when there is none,
     * or none we have seen.
     *
     * <p>Distinct from {@link #plants}, which says what to put in the ground. Without this, a
     * stop with grown crops and no seeds would show only a route.
     *
     * <p><b>Order is part of the instruction.</b> A bush is checked before it is dug up.
     *
     * <p>An act and its replanting fold into one entry: "Harvest, replant irit".
     */
    @Builder.Default
    List<String> actions = List.of();

    /** One clause of reasoning, shown when the answer needs explaining. */
    String because;

    /** What kind of skip this is, shown on the row heading; null for a visited stop. */
    FarmingSkipReason skipReason;

    /**
     * What the skip is waiting on ("toadflax"), for the heading to qualify
     * {@link #skipReason} with, or empty when there is no one thing to name.
     *
     * <p>Set only where "{@code <subject> <label>}" reads as a heading: the skips about
     * something in the ground. A seed shortfall names its seed in a clause instead.
     */
    String subject;

    /**
     * When whatever is growing here finishes, as an epoch second, or 0 when there is
     * nothing to count down to. Unworded for the same reason as
     * {@link FarmingRunStatus#getReadyAtEpochSec()}.
     */
    long readyAtEpochSec;

    /**
     * True when the route rests on something unverifiable, such as a house portal or a
     * grown spirit tree. Shown as a suggestion rather than an instruction.
     */
    boolean uncertain;

    /**
     * What to plant at this stop, one entry per crop (see {@link FarmingPlantAdvice}). Empty
     * when nothing goes in the ground here.
     */
    List<FarmingPlantAdvice> plants;

    /**
     * The patches at this arrival being left alone, one entry each. Empty when every patch
     * here is being worked. With {@link #plants}, accounts for every patch at the stop.
     */
    List<FarmingPatchNote> setAside;

    /**
     * The item this route is taken on (a tablet, a cloak, a basalt), or 0 when it is not
     * taken on an item. At most one of this and {@link #getTravelSpriteId()} is set.
     */
    int travelItemId;

    /** The spell icon this route is cast from, or 0 when the route is not a spell. */
    int travelSpriteId;

    /**
     * The name of the {@code Destination} this route's teleport lands at, or null for a
     * route taken on an item. Not drawn: a teleport spent on the way stays paid while the
     * next stop lands where it did.
     */
    String landing;

    /**
     * The produce that pictures this arrival in the row's margin: the first crop planted
     * here, or failing that the crop being harvested or checked. 0 when no single crop
     * covers the work, such as a contract errand alone.
     *
     * <p>Not read off {@link #getPlants()}: a check leaves the plantings without that crop.
     */
    int iconItemId;

    /**
     * A quiet aside about this stop, or empty. Two things feed it, joined with " — " when
     * both apply: the catalogue's caveat on a stop whose route has a condition, and a
     * pacing note for a woven-in extra whose patch has not been observed yet.
     *
     * <p>Kept out of {@link #getBecause()}, which holds the route or the skip reason. Unlike
     * {@link #uncertain}, which describes the route, a note describes the stop.
     */
    String note;

    /**
     * What the row guesses, or empty: "Unseen, assumed empty" when a patch the
     * row plants has never been observed. Unlike {@link #note}, drawn on the row, since the
     * guess may be the reason the player is sent here.
     */
    String assumption;

    /**
     * What to take out of the bank here, for the next leg only. Empty on every other row,
     * and on a bank row the player is already carrying everything for.
     *
     * <p>Scoped to the leg, unlike the run-wide packing list, so an axe stays banked until
     * the bank before the tree patch.
     *
     * <p>Quantities are shortfalls, not requirements: two snape grass seeds on a leg that
     * plants three means one is already in the bag.
     */
    @Builder.Default
    List<FarmingCarryItem> withdraw = List.of();

    /**
     * What to put back at this bank before withdrawing: the trip's own things the rest of
     * the trip no longer needs. Only the next bank has any, worked out from the bag the
     * player holds now. Quantities are what is in the bag.
     */
    @Builder.Default
    List<FarmingCarryItem> deposit = List.of();

    /**
     * Whether the bag lacks room for this bank's withdrawals and the harvest, so the
     * deposits matter rather than tidy up.
     */
    boolean depositUrgent;

    /**
     * Partway round, what this stop needs that the bag lacks, as one sentence: "No axe in
     * your bag. Bank at Catherby first." Empty when the bag has everything.
     */
    @Builder.Default
    String warning = "";

    /**
     * The farming tools to leave with the tool leprechaun once this stop is done, since no
     * later stop uses them: "Leave your spade and seed dibber with the leprechaun." Empty
     * elsewhere.
     */
    @Builder.Default
    String leprechaun = "";

    /**
     * The fees to pay the gardeners here once the planting is in: "Pay Heskel: coconut ×25",
     * with "; " between two gardeners. Empty when nothing is paid here.
     */
    @Builder.Default
    String payment = "";

    /**
     * The patches here left unprotected for want of the farmer's fee, though the run pays its
     * farmers: "Not protected: needs coconut ×25". Drawn on the row, so the player sees it
     * before setting off. Empty when every fee is paid.
     */
    @Builder.Default
    String unprotected = "";

    /**
     * The tiles for Shortest Path to walk to: beside the patches worked here, or in front of
     * the bank on a row that sends the player to a known bank: a {@link Kind#BANK}, or the
     * starting row partway round while it lists something to take out. Empty on any other row.
     */
    @Builder.Default
    List<WorldPoint> targets = List.of();
}
