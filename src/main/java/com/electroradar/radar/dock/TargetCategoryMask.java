package com.electroradar.radar.dock;

import com.electroradar.radar.network.TargetCategory;
import java.util.List;
import java.util.Locale;

/** Bit mask over the native {@link TargetCategory} values used by Logic Dock cards. */
public final class TargetCategoryMask {
    public static final int DISPLAY_MASK = allBits();
    /** Projectiles and cannon shells are interception business, not Target Controller targets. */
    public static final int TARGETING_MASK = DISPLAY_MASK
            & ~bit(TargetCategory.PROJECTILE)
            & ~bit(TargetCategory.SHELL);

    public static final List<TargetCategory> DISPLAY_CATEGORIES = List.of(TargetCategory.values());
    public static final List<TargetCategory> TARGETING_CATEGORIES = List.of(
            TargetCategory.PLAYER,
            TargetCategory.HOSTILE_MOB,
            TargetCategory.PASSIVE_MOB,
            TargetCategory.MOVING_STRUCTURE,
            TargetCategory.OTHER);

    private TargetCategoryMask() {
    }

    public static int bit(TargetCategory category) {
        return 1 << category.ordinal();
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

    private static int allBits() {
        int mask = 0;
        for (TargetCategory category : TargetCategory.values()) {
            mask |= bit(category);
        }
        return mask;
    }
}
