package com.larryfarming.model;

import lombok.AllArgsConstructor;
import lombok.Value;
import lombok.With;

@Value
@AllArgsConstructor
public class ItemStack {
    /** The item as held: a note's own id in the bag the planner reads. */
    int itemId;
    @With
    int quantity;
    String name;
    /** The item this note stands for, which the bank holds, or 0 for a stack that is no note. */
    int noteOf;

    /** A stack that is no note. */
    public ItemStack(int itemId, int quantity, String name) {
        this(itemId, quantity, name, 0);
    }

    /** The item a note stands for; the item itself for any other stack. */
    public int getUnnotedId() {
        return noteOf != 0 ? noteOf : itemId;
    }
}
