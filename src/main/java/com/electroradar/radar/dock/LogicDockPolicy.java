package com.electroradar.radar.dock;

import com.electroradar.radar.network.TargetCategory;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

/** Resolved, immutable policy produced by the cards installed in a Logic Dock. */
public record LogicDockPolicy(
        int displayMask,
        int targetingMask,
        boolean allowlistWhitelist,
        Set<String> playerNames,
        Set<String> structureNames
) {
    public static final int MAX_NAME_LENGTH = 64;

    public static final LogicDockPolicy NONE = new LogicDockPolicy(
            TargetCategoryMask.DISPLAY_MASK, 0, true, Set.of(), Set.of());

    public LogicDockPolicy {
        displayMask = TargetCategoryMask.sanitizeDisplay(displayMask);
        targetingMask = TargetCategoryMask.sanitizeTargeting(targetingMask);
        playerNames = normalizeNames(playerNames);
        structureNames = normalizeNames(structureNames);
    }

    public boolean showsAllCategories() {
        return displayMask == TargetCategoryMask.DISPLAY_MASK;
    }

    /** A target is visible when at least one of its categories passes the Display Card. */
    public boolean displayAllows(Set<TargetCategory> categories) {
        if (showsAllCategories() || categories == null || categories.isEmpty()) return true;
        for (TargetCategory category : categories) {
            if (TargetCategoryMask.enabled(displayMask, category)) return true;
        }
        return false;
    }

    public boolean targetingAllows(Set<TargetCategory> categories) {
        if (categories == null || categories.isEmpty()) return false;
        for (TargetCategory category : categories) {
            if (TargetCategoryMask.enabled(targetingMask, category)) return true;
        }
        return false;
    }

    /** True when an auto-target rule exists: targeting categories or forced blacklist entries. */
    public boolean enablesAutoTarget() {
        return targetingMask != 0
                || !allowlistWhitelist && (!playerNames.isEmpty() || !structureNames.isEmpty());
    }

    /**
     * Allowlist whitelist mode protects listed names from auto-targeting; blacklist mode forces
     * listed names into auto-targeting regardless of the Targeting Card categories.
     */
    public boolean autoTargetAllowed(Set<TargetCategory> categories, String name, boolean structure) {
        String normalized = normalizeName(name);
        boolean listed = !normalized.isEmpty()
                && (structure ? structureNames : playerNames).contains(normalized);
        if (allowlistWhitelist) {
            if (listed) return false;
        } else if (listed) {
            return true;
        }
        return targetingAllows(categories);
    }

    public static String sanitizeName(String raw) {
        if (raw == null) return "";
        String name = raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        return name.length() <= MAX_NAME_LENGTH ? name : name.substring(0, MAX_NAME_LENGTH).trim();
    }

    public static String normalizeName(String raw) {
        return sanitizeName(raw).toLowerCase(Locale.ROOT);
    }

    private static Set<String> normalizeNames(Collection<String> names) {
        if (names == null || names.isEmpty()) return Set.of();
        LinkedHashSet<String> normalized = new LinkedHashSet<>();
        for (String name : names) {
            String value = normalizeName(name);
            if (!value.isEmpty()) normalized.add(value);
        }
        return Set.copyOf(normalized);
    }
}
