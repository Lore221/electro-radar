package com.electroradar.radar.dock;

import com.electroradar.radar.network.TargetCategory;
import java.util.List;
import java.util.Locale;

/** Битовая маска нативных {@link TargetCategory} для карт Logic Dock. */
public final class TargetCategoryMask {
    // Биты заданы явно и не зависят от порядка констант enum: сохранённые настройки карт
    // остаются совместимыми при перестановке значений TargetCategory.
    public static final int PROJECTILE = 1;
    public static final int SHELL = 1 << 1;
    public static final int PLAYER = 1 << 2;
    public static final int HOSTILE_MOB = 1 << 3;
    public static final int PASSIVE_MOB = 1 << 4;
    public static final int MOVING_STRUCTURE = 1 << 5;
    public static final int OTHER = 1 << 6;

    public static final int DISPLAY_MASK = PROJECTILE | SHELL | PLAYER | HOSTILE_MOB
            | PASSIVE_MOB | MOVING_STRUCTURE | OTHER;
    /** Снаряды и снаряды пушек — задача перехвата, а не Target Controller. */
    public static final int TARGETING_MASK = DISPLAY_MASK & ~PROJECTILE & ~SHELL;

    public static final List<TargetCategory> DISPLAY_CATEGORIES = List.of(
            TargetCategory.PROJECTILE,
            TargetCategory.SHELL,
            TargetCategory.PLAYER,
            TargetCategory.HOSTILE_MOB,
            TargetCategory.PASSIVE_MOB,
            TargetCategory.MOVING_STRUCTURE,
            TargetCategory.OTHER);
    public static final List<TargetCategory> TARGETING_CATEGORIES = List.of(
            TargetCategory.PLAYER,
            TargetCategory.HOSTILE_MOB,
            TargetCategory.PASSIVE_MOB,
            TargetCategory.MOVING_STRUCTURE,
            TargetCategory.OTHER);

    private TargetCategoryMask() {
    }

    public static int bit(TargetCategory category) {
        return switch (category) {
            case PROJECTILE -> PROJECTILE;
            case SHELL -> SHELL;
            case PLAYER -> PLAYER;
            case HOSTILE_MOB -> HOSTILE_MOB;
            case PASSIVE_MOB -> PASSIVE_MOB;
            case MOVING_STRUCTURE -> MOVING_STRUCTURE;
            case OTHER -> OTHER;
        };
    }

    public static boolean enabled(int mask, TargetCategory category) {
        return (mask & bit(category)) != 0;
    }

    public static int sanitizeDisplay(int mask) {
        return mask & DISPLAY_MASK;
    }

    public static int sanitizeTargeting(int mask) {
        return mask & TARGETING_MASK;
    }

    public static String translationKey(TargetCategory category) {
        return "screen.electroradar.card.category." + category.name().toLowerCase(Locale.ROOT);
    }
}
