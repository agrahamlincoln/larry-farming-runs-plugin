package com.larryfarming.farming.engine;

import com.google.common.primitives.Ints;
import com.larryfarming.engine.ItemCounts;
import com.larryfarming.engine.SeedBox;
import com.larryfarming.farming.catalogue.CarryItems;
import com.larryfarming.farming.catalogue.CropData;
import com.larryfarming.model.ItemStack;
import com.larryfarming.model.PlayerState;
import com.larryfarming.snapshot.*;
import com.larryfarming.snapshot.FarmingCarryItem.Availability;
import java.awt.Color;
import java.util.*;
import java.util.stream.Collectors;
import lombok.*;

/**
 * What the bank shows while the player looks at Larry's items: the panel's packing list before
 * setting off, and what to take from the next bank partway round.
 */
public final class BankList {

    /** The bank's items per row. */
    private static final int COLUMNS = 8;

    private BankList() {
    }

    /** What a slot's text says about its item. */
    @Getter
    @RequiredArgsConstructor
    public enum Mark {
        /** Take this many from the bank. */
        TAKE(Color.WHITE),
        /** The player owns fewer than the trip wants. */
        SHORT(Color.RED),
        /** In the bag or with the leprechaun: nothing to take. */
        SETTLED(Color.GREEN),
        /** Owned, but not loose in the bank: in the seed box, a pouch or the seed vault. */
        ELSEWHERE(Color.ORANGE),
        /** Drawn as a gap: the advice dropped it while the view was open. */
        GONE(Color.BLACK);

        private final Color color;
    }

    /** One item in the view. */
    @Value
    public static class Slot {
        FarmingCarryItem.Kind kind;
        /** The form to show: the one in the bank where the bank holds any. */
        int itemId;
        /** Drawn over the item; empty when the player takes one. */
        String text;
        Mark mark;
        /** Whether the bank holds some for the player to take. */
        boolean inBank;
    }

    /**
     * The slots to show, the items of each kind together.
     *
     * @param shown the slots already on screen, or empty when the view is shut. Each keeps its
     *              place: one the advice has stopped listing reads "Bag" while the player
     *              carries the item, then gives way to another form of the same item, else
     *              leaves a gap
     * @return the slots in order, or empty when there is nothing to show
     */
    public static List<Slot> of(FarmingAdvice advice, PlayerState state, List<Slot> shown) {
        Map<Integer, Integer> bank = new HashMap<>();
        for (ItemStack stack : state.getBank()) {
            bank.merge(stack.getItemId(), stack.getQuantity(), Integer::sum);
        }
        Map<Integer, Slot> listed = new LinkedHashMap<>();
        for (FarmingCarryItem line : linesOf(advice)) {
            for (Slot slot : slotsFor(line, advice.isUnderway(), state, bank)) {
                // Two lines share an item when empty buckets run low: what the bank holds, then
                // what to buy. The view says what to take, so the first stands.
                listed.putIfAbsent(slot.getItemId(), slot);
            }
        }
        Set<Integer> added = new LinkedHashSet<>(listed.keySet());
        shown.forEach(slot -> added.remove(slot.getItemId()));

        List<Slot> slots = new ArrayList<>();
        for (Slot old : shown) {
            int id = old.getItemId();
            Slot slot = listed.remove(id);
            if (slot == null) {
                Set<Integer> family = familyOf(id);
                Integer other = added.stream().filter(family::contains).findFirst().orElse(null);
                if (other != null) {
                    added.remove(other);
                    slot = listed.remove(other);
                } else if (ItemCounts.countCarried(state, id) > 0) {
                    slot = new Slot(old.getKind(), id, "Bag", Mark.SETTLED, false);
                } else {
                    slot = new Slot(old.getKind(), id, "", Mark.GONE, false);
                }
            }
            slots.add(slot);
        }
        slots.addAll(listed.values());
        if (slots.stream().allMatch(slot -> slot.getMark() == Mark.GONE)) {
            return List.of();
        }
        slots.sort(Comparator.comparing(Slot::getKind));
        return slots;
    }

    /** The item id at each bank position, -1 for none, each kind starting a row. */
    public static int[] layout(List<Slot> slots) {
        List<Integer> ids = new ArrayList<>();
        FarmingCarryItem.Kind row = null;
        for (Slot slot : slots) {
            while (slot.getKind() != row && ids.size() % COLUMNS != 0) {
                ids.add(-1);
            }
            row = slot.getKind();
            ids.add(slot.getMark() == Mark.GONE ? -1 : slot.getItemId());
        }
        return ids.stream().mapToInt(Integer::intValue).toArray();
    }

    /** The lines the panel lists for the bank the player opens next. */
    private static List<FarmingCarryItem> linesOf(FarmingAdvice advice) {
        List<FarmingStopAdvice> stops = advice.getStops();
        if (stops.stream().noneMatch(stop -> stop.getKind() == FarmingStopAdvice.Kind.PATCH
                && stop.getOutcome() == FarmingStopAdvice.Outcome.VISIT)) {
            return List.of();
        }
        if (advice.isUnderway()) {
            return stops.stream().filter(stop -> stop.getKind() == FarmingStopAdvice.Kind.BANK_START)
                    .flatMap(stop -> stop.getWithdraw().stream()).collect(Collectors.toList());
        }
        return advice.getCarryNow().isEmpty() ? advice.getCarry() : advice.getCarryNow();
    }

    /**
     * A line's slots: one for each form the player takes from the bank, the best first, or a
     * single one when the bank has nothing for it.
     *
     * @param shortfall whether the line's quantity already leaves out what the bag holds. Its
     *                  availability then describes the bag at departure
     */
    private static List<Slot> slotsFor(FarmingCarryItem line, boolean shortfall, PlayerState state, Map<Integer, Integer> bank) {
        List<Integer> forms = formsFor(line.getItemId());
        Availability availability = line.getAvailability();
        if (!shortfall && availability == Availability.CARRIED) {
            int held = forms.stream().filter(form -> ItemCounts.countCarried(state, form) > 0).findFirst().orElse(line.getItemId());
            return List.of(new Slot(line.getKind(), held, "Bag", Mark.SETTLED, false));
        }
        if (!shortfall && availability == Availability.AT_LEPRECHAUN) {
            return List.of(new Slot(line.getKind(), line.getItemId(), "Stored", Mark.SETTLED, false));
        }
        if (availability == Availability.IN_SEED_BOX) {
            return List.of(new Slot(line.getKind(), line.getItemId(), "Box", Mark.ELSEWHERE, false));
        }
        boolean missing = availability == Availability.MISSING;
        int need = Math.max(1, line.getQuantity() - (shortfall ? 0 : line.getCarriedCount()));
        forms.removeIf(form -> bank.getOrDefault(form, 0) == 0);
        if (forms.isEmpty()) {
            return List.of(new Slot(line.getKind(), line.getItemId(), missing ? "0/" + itemsFor(need, line.getItemId()) : "Stored",
                    missing ? Mark.SHORT : Mark.ELSEWHERE, false));
        }
        List<Slot> slots = new ArrayList<>();
        for (int i = 0; i < forms.size() && need > 0; i++) {
            int form = forms.get(i);
            int want = itemsFor(need, form);
            int has = bank.get(form);
            // The bank can hold too few of a line the player owns enough of: the rest is with
            // the leprechaun, in a pouch or in the vault. Of a line they don't, every form but
            // the last is made up by the next.
            boolean tooFew = missing && has < want && i == forms.size() - 1;
            int take = Math.min(has, want);
            slots.add(new Slot(line.getKind(), form, tooFew ? has + "/" + want : take > 1 ? String.valueOf(take) : "",
                    tooFew ? Mark.SHORT : Mark.TAKE, true));
            need -= take * dosesIn(form);
        }
        return slots;
    }

    /** Every id that can fill a packing line naming this item, best first, this one among them. */
    private static List<Integer> formsFor(int itemId) {
        int[] travel = CarryItems.formsOf(itemId);
        if (travel != null) {
            // Most charges first. An item before this one either doesn't serve the line, as the
            // first Ardougne cloak doesn't serve the second's, or isn't owned.
            return Arrays.stream(travel).dropWhile(id -> id != itemId).boxed().collect(Collectors.toCollection(ArrayList::new));
        }
        List<Integer> forms = new ArrayList<>(familyOf(itemId));
        List<Integer> grown = CropData.values().stream().map(CropData::getPlantingForms)
                .filter(planting -> planting.contains(itemId)).findFirst().orElse(List.of());
        // The line names the best form the player owns, and a crop's come earliest first.
        forms.sort(Comparator.<Integer, Boolean>comparing(form -> form != itemId)
                .thenComparing(form -> -grown.indexOf(form)).thenComparing(Comparator.naturalOrder()));
        return forms;
    }

    /** Every form of this item, in no order. */
    private static Set<Integer> familyOf(int itemId) {
        return SeedBox.BOX_ITEM_IDS.contains(itemId) ? SeedBox.BOX_ITEM_IDS : CarryPlanner.formsOf(itemId);
    }

    /** How many of this form cover the count, which a compost potion line gives in doses. */
    private static int itemsFor(int count, int form) {
        int each = dosesIn(form);
        return (count + each - 1) / each;
    }

    /** The doses in a compost potion, and 1 for any other item. */
    private static int dosesIn(int itemId) {
        return Math.max(1, Ints.indexOf(CompostBins.POTIONS, itemId) + 1);
    }
}
