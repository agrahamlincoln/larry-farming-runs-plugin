package com.larryfarming.farming.engine;

import com.larryfarming.engine.farming.Crop;
import com.larryfarming.engine.farming.PatchType;
import com.larryfarming.farming.model.*;
import com.larryfarming.model.*;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import java.util.stream.IntStream;

/**
 * Whether the player treats their patches with the Lunar Fertile Soil spell instead of
 * carrying ultracompost, and what that costs.
 *
 * <p>The spell alone gives supercompost, worse than the ultracompost the bucket holds. A
 * player who has read the Ash covered tome casts it with two volcanic ash in the bag to get
 * ultracompost instead. Nothing in the game state says whether the tome has been read, so
 * the player says so with the setting, and Larry plans the spell only then. It is cast on
 * the underwater seaweed patches too.
 *
 * <p>Not modelled: the spell's rune stacks taking bag slots for a player without a rune
 * pouch, as for Cure Plant.
 */
final class FertileSoil {

    /** The trees a paid farmer's protection leaves nothing for compost to do. */
    private static final Set<PatchType> PAID_TREES = EnumSet.of(PatchType.TREE, PatchType.FRUIT_TREE, PatchType.HARDWOOD_TREE,
            PatchType.CALQUAT);

    /** The Magic level Fertile Soil needs. */
    static final int MAGIC_LEVEL = 83;

    /** Volcanic ash each cast consumes to give ultracompost. */
    static final int ASH_PER_CAST = 2;

    private FertileSoil() {
    }

    /**
     * Whether the trip casts the spell rather than carrying compost: the player has asked
     * for it, has the real Magic level, and walks the trip on the Lunar book. A trip planned
     * for no particular book reads the book the player has open.
     *
     * @param tripBook the book the trip is planned for
     */
    static boolean inUse(FarmingPreferences prefs, PlayerState state, Spellbook tripBook) {
        if (prefs == null || !prefs.compostsWithFertileSoil() || state == null || state.getSkillLevel(Skill.MAGIC) < MAGIC_LEVEL) {
            return false;
        }
        if (tripBook != Spellbook.ANY) {
            return tripBook == Spellbook.LUNAR;
        }
        return FarmingAdviceBuilder.openBookOf(state) == Spellbook.LUNAR;
    }

    /**
     * Whether the player could cast the spell after switching to the Lunar book: 83 Magic
     * and Lunar Diplomacy done. The setting shows only then, since it does nothing otherwise.
     */
    static boolean couldCast(PlayerState state) {
        return state != null && state.getSkillLevel(Skill.MAGIC) >= MAGIC_LEVEL
                && state.getQuests().get("Lunar Diplomacy") == QuestStatus.COMPLETED;
    }

    /**
     * One cast for every patch planted at a stop that composts. So the limpwurt patch, which
     * takes no compost, costs nothing, and nor does a tree whose farmer is paid.
     *
     * @param cropFor what each stop is planting, index-aligned with {@code plans}
     * @param fees    each stop's payments, from {@link Protection#over}
     */
    static int castsFor(List<StopPlan> plans, List<List<Crop>> cropFor, List<Protection.AtStop> fees) {
        int casts = 0;
        for (int i = 0; i < plans.size() && i < cropFor.size(); i++) {
            casts += casts(plans.get(i), cropFor.get(i), fees.get(i));
        }
        return casts;
    }

    /** Whether the spell would treat a patch at any of these stops, so ash is carried. */
    static boolean treatsAny(List<StopPlan> plans, List<Protection.AtStop> fees) {
        return IntStream.range(0, plans.size()).anyMatch(i -> composts(plans.get(i), fees.get(i)) && plans.get(i).getStop().isPlanting());
    }

    /**
     * Whether this stop is visited and composts its patch. A skipped or unreachable stop
     * does nothing there, so it takes neither compost nor a cast. Nor does a stop whose every
     * tree's farmer is paid, where compost would only lower the chance of disease; a crop whose
     * compost adds to the harvest keeps it, paid or not.
     *
     * @param at the stop's payments, null when it is not visited
     */
    static boolean composts(StopPlan plan, Protection.AtStop at) {
        return plan.isVisit() && plan.getStop().getActions().contains(RunStop.StopAction.COMPOST)
                && (paidTrees(at) == 0 || !at.getUnpaid().isEmpty());
    }

    /** The Fertile Soil casts this stop's planting takes: one a patch, less the trees paid for. */
    static int casts(StopPlan plan, List<Crop> planting, Protection.AtStop at) {
        return composts(plan, at) ? Math.max(0, planting.size() - paidTrees(at)) : 0;
    }

    /** How many tree patches here a paid fee protects: each fee item's total over one patch's fee. */
    private static int paidTrees(Protection.AtStop at) {
        return at.getPaid().stream().filter(fee -> PAID_TREES.contains(fee.getCrop().getPatchType()))
                .mapToInt(fee -> fee.getAmount() / fee.getCrop().getFeeAmount()).sum();
    }
}
