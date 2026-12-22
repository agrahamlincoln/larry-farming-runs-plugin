package com.larryfarming.farming.engine;

import com.larryfarming.farming.model.Arrival;
import com.larryfarming.farming.model.Bank;
import com.larryfarming.snapshot.FarmingCarryItem;
import com.larryfarming.snapshot.FarmingStopAdvice;
import java.util.*;
import java.util.stream.Stream;

/**
 * The bank rows of a walkthrough: a prescribed bank in front of every leg that needs one,
 * the banks the trip passes on offer, the bag to set off with, and a row where the bag
 * overflows with no bank in reach.
 *
 * <p>A bank row stands where the player meets the bank. A prescribed bank, and an offered
 * bank on the route from the landing to the patch, come before the arrival's row: the
 * player banks on the way in.
 *
 * <p>Works on rows {@link FarmingAdviceBuilder} has already drawn, and on the bag
 * {@link InventorySim} simulated over them.
 */
final class BankStopSplicer {

    private BankStopSplicer() {
    }

    /**
     * The walkthrough with a bank stop in front of every leg that needs one.
     *
     * <p>Spliced in after every row exists, because where the bag runs out depends on what
     * every earlier arrival took out of the inventory.
     *
     * <p>The first leg never gets one: the player packs before setting out, so leg zero
     * begins at a bank. A later leg with no bank is the sim reporting that the bag fills
     * with nothing in reach to empty it into; it draws an overflow row and is detailed by
     * {@link InventorySim.Leg#getOverflow()}.
     *
     * @param rowOf where each arrival the bag was planned over sits in {@code stops}. Leg
     *     indices count only arrivals being made, while {@code stops} also holds skipped
     *     rows. A {@code rowOf} too short for the legs throws rather than splicing a bank
     *     into the wrong place.
     * @param withdrawals what each bank row says to take out, empty where the caller has not
     *     worked them out
     * @param underway whether the player is partway round: the starting row is then named
     *     for the bank ahead and stands on a trip with no bank to splice, and an offered bank
     *     with something to hand over becomes a stop
     * @param near the bank the starting row names partway round, or null where none is known
     */
    static List<FarmingStopAdvice> withBankStops(List<FarmingStopAdvice> stops, InventorySim.Plan bag, List<Integer> rowOf,
            WithdrawalPlanner.Withdrawals withdrawals, boolean underway, Bank near) {
        // Asks what the legs say, not how many there are: a single leg can still be an
        // arrival nobody could carry. Partway round, the starting row can be the only bank
        // row there is, so the walk below still runs to place it. Offered banks count: a trip
        // needing no stop still offers the banks it passes.
        if (!underway && bag.getLegs().stream().allMatch(leg -> leg.getBankAt() == null && leg.getOverflow() == null
                && leg.getPassableBanks().isEmpty())) {
            return stops;
        }
        // Keyed by the row of the arrival they sit at. A prescribed bank and an offered bank
        // on the way in go *before* their arrival's row; an offered bank graded only by its
        // arrival goes *after* it. A prescribed bank is spliced at its leg's break, ahead of
        // any bank offered on the way in to that row.
        Map<Integer, FarmingStopAdvice> offeredBefore = new HashMap<>();
        Map<Integer, FarmingStopAdvice> offeredAfter = new HashMap<>();
        for (InventorySim.Leg leg : bag.getLegs()) {
            for (InventorySim.Opportunity passed : leg.getPassableBanks()) {
                // put is safe: rowOf is strictly increasing, legs partition the demand
                // indices contiguously, and passableBanksIn excludes each leg's first
                // arrival, so no two offers share a row.
                //
                // A bank the trip walks past: offered with what the detour costs, and with no
                // slot count, unlike a prescribed bank's row. The bag fits without this
                // stop, so a comfortable number would only make the row look like a weaker
                // prescribed bank. Outcome VISIT because the bank sits at an arrival already on
                // the circuit. Before setting off the kind makes it read as optional: the panel
                // draws it muted and unnumbered.
                String cost = costOfDetour(passed.getCost());
                // Named by the bank, as a prescribed bank's row is. Offered banks carry withdrawals
                // too. Most trips never fill the bag, so every bank row on them is an offered one.
                // A long detour carries none before setting off, nor partway round with a bank
                // ahead of it: WithdrawalPlanner sends its items out with the bank before it.
                //
                // Partway round, a bank with something to hand over is no longer the player's
                // to skip: they set off without it and the stops after the bank want it. It is
                // a stop like a prescribed bank, with tiles to walk to. Before setting off it
                // stays an offer, since everything can still be packed at the start.
                List<FarmingCarryItem> take = withdrawals.offeredAt(passed.getIndex());
                Bank place = passed.getBankPlace();
                boolean needed = underway && !take.isEmpty();
                (passed.isOnTheWayIn() ? offeredBefore : offeredAfter).put(rowOf.get(passed.getIndex()),
                        row(needed ? FarmingStopAdvice.Kind.BANK : FarmingStopAdvice.Kind.BANK_OPTIONAL, bankNamed(place),
                                cost.isEmpty() ? "" : cost + ".").withdraw(take)
                                .targets(needed && place != null ? place.tiles() : List.of()).build());
            }
        }

        List<FarmingStopAdvice> withBanks = new ArrayList<>();
        // The bag to set off with, when the trip passes a bank later and some items can wait
        // there until the stop that wants them. A trip with no bank packs the whole "Take with
        // you" list, so it gets no row until the player is partway round, when the row is the
        // only list measured against the bag they carry now.
        //
        // Not a shorter "Take with you". That grid is a checklist of everything the trip
        // needs; this row lists the withdrawals for the first stretch only. WithdrawalPlanner
        // decides whether it is worth drawing.
        //
        // Headed "Withdraw before you set off" because nothing has been routed yet, so there is
        // no bank to name. Partway round, the row stands for whichever bank the player opens
        // next: while it lists something to fetch the panel draws it ahead of the next stop,
        // named for the bank the caller found near, with its tiles, or "Bank first" where it
        // found none; and "Next time you bank" for deposits alone.
        List<FarmingCarryItem> first = withdrawals.getBeforeSettingOff();
        Bank ahead = underway && !first.isEmpty() ? near : null;
        // Partway round, deposits alone are reason enough for the row.
        if (!first.isEmpty() || !withdrawals.getDeposits().isEmpty()) {
            withBanks.add(row(FarmingStopAdvice.Kind.BANK_START, !underway ? SETTING_OFF_HEADING
                            : first.isEmpty() ? NEXT_BANK_HEADING : ahead == null ? BANK_FIRST_HEADING : ahead.getRowTitle(), "")
                    .withdraw(first).deposit(withdrawals.getDeposits()).depositUrgent(withdrawals.isDepositsUrgent())
                    .targets(ahead == null ? List.of() : ahead.tiles()).build());
        }
        // The bank or overflow row at each leg's break, by the row it stands before. Legs
        // partition the arrivals, so no two break at one row.
        Map<Integer, FarmingStopAdvice> atBreak = new HashMap<>();
        for (int index = 0; index < bag.getLegs().size(); index++) {
            InventorySim.Leg leg = bag.getLegs().get(index);
            int breaksAt = rowOf.get(leg.getFrom());
            if (leg.getBankAt() != null) {
                // Where to break, and how full the inventory was going to get if they did not.
                // The slot count ("26 of 28 slots full") gives the player a claim to check
                // against their own inventory, so the row does not read as mere caution. It
                // goes in the route line under the heading: the panel draws a row's "because" only
                // for skipped stops, and its note only as a hover. The bank sits at an arrival already
                // on the circuit, so there is no journey for that line to describe otherwise.
                //
                // Named by the bank, never by the arrival: Ortus Farm has no bank, and its
                // rungs bank at the Hunter Guild or in Civitas illa Fortis.
                atBreak.put(breaksAt, row(FarmingStopAdvice.Kind.BANK, bankNamed(leg.getBankPlace()),
                        leg.getPeakSlots() + " of " + InventorySim.SLOTS + " slots full." + whyHere(leg)).withdraw(withdrawals.atLeg(index))
                        .targets(leg.getBankPlace() == null ? List.of() : leg.getBankPlace().tiles()).build());
            } else if (leg.getOverflow() != null) {
                // The leg the bag does not survive and no bank can be reached on. Outcome VISIT,
                // so the fold never hides it behind the skipped patches.
                atBreak.put(breaksAt, row(FarmingStopAdvice.Kind.OVERFLOW, leg.isHarvestRoomOnly() ? "No room left for the harvest here"
                                : "Your inventory fills up here", "")
                        // What the sim found, then what the player can do about it.
                        .actions(List.of(leg.getOverflow(), "Drop what you can spare, or leave the rest for another trip.")).build());
            }
        }
        // Each row of the walkthrough, between the bank offered on the way in to it and the
        // bank offered once its patches are worked.
        //
        // A bank before the patches cannot take their harvest. No offered row relies on it:
        // an offered row only withdraws. The bag simulation sheds a harvest only at a prescribed
        // bank, which stands after it, before the next leg's first arrival.
        for (int row = 0; row < stops.size(); row++) {
            Stream.of(atBreak.get(row), offeredBefore.get(row), stops.get(row), offeredAfter.get(row)).filter(Objects::nonNull)
                    .forEach(withBanks::add);
        }
        return withBanks;
    }

    /** The starting row's heading before the trip begins. */
    static final String SETTING_OFF_HEADING = "Withdraw before you set off";

    /** The starting row's heading once the player is partway round, with only deposits. */
    static final String NEXT_BANK_HEADING = "Next time you bank";

    /**
     * The starting row's heading partway round when it lists withdrawals and no bank is known
     * for them. They are for the stretch the player is on, which no bank row splits, so they
     * are fetched before going on.
     */
    static final String BANK_FIRST_HEADING = "Bank first";

    /** A row of this kind under this heading, with nothing planted or set aside. */
    private static FarmingStopAdvice.FarmingStopAdviceBuilder row(FarmingStopAdvice.Kind kind, String heading, String instruction) {
        return FarmingStopAdvice.builder().kind(kind).patchName(heading)
                .outcome(FarmingStopAdvice.Outcome.VISIT).instruction(instruction).because("")
                .plants(Collections.emptyList()).setAside(Collections.emptyList());
    }

    /**
     * The head of a bank row: the bank by name where one is known, and a bare "Bank" where
     * none is.
     *
     * <p>A bank is known only where the catalogue carries a measured figure. "Bank" alone
     * cannot send the player to the wrong one of Falador's two. The arrival's name never
     * stands in for a bank's.
     *
     * <p>A named bank can be shared: every rung at a stop may carry the stop's one figure and
     * bank.
     */
    private static String bankNamed(Bank bank) {
        return bank == null ? "Bank" : bank.getRowTitle();
    }

    /**
     * What reaching this bank costs, on one scale for every bank row: "On the way", "Short
     * detour", "Long detour". Empty for an unmeasured rung; the row is still drawn.
     */
    private static String costOfDetour(Arrival.BankProximity cost) {
        if (cost == null) {
            return "";
        }
        switch (cost) {
            case AT_ARRIVAL:
                return "On the way";
            case SHORT_WALK:
                return "Short detour";
            case FAR:
                return "Long detour";
            default:
                return "";
        }
    }

    /**
     * Why this bank and not a later one, in the player's terms, as sentences that follow
     * the slot count.
     *
     * <p>The slot count says the stop is necessary; this says whether it is cheap, which
     * decides whether the player follows the row. A brought-forward bank says so, because
     * stopping with the inventory half empty otherwise looks like a mistake.
     *
     * <p>Empty unless the rung the player is taking carries a measured figure. Unmeasured
     * rungs grade from the arrival's constant, which plans the split but is not shown;
     * {@code getBankCost} is null for them, which {@link #costOfDetour} answers with "".
     */
    private static String whyHere(InventorySim.Leg leg) {
        // Never brought forward at FAR: the cut only moves for a strictly better grade, so a
        // leg that still grades FAR is one the inventory picked rather than the route.
        String early = leg.isBankBroughtForward() && leg.getBankCost() != Arrival.BankProximity.FAR
                ? " Bank here early. This bank is closer." : "";
        String cost = costOfDetour(leg.getBankCost());
        return cost.isEmpty() ? "" : " " + cost + "." + early;
    }
}
