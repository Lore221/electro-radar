package com.electroradar.radar.dock;

import com.electroradar.radar.network.TargetCategory;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/** Разрешённая неизменяемая политика карт, установленных в Logic Dock. */
public record LogicDockPolicy(
        int displayMask,
        int targetingMask,
        boolean allowlistWhitelist,
        Set<String> playerNames,
        Set<String> structureNames,
        Set<UUID> structureIds
) {
    public static final int MAX_NAME_LENGTH = 64;

    public static final LogicDockPolicy NONE = new LogicDockPolicy(
            TargetCategoryMask.DISPLAY_MASK, 0, true, Set.of(), Set.of(), Set.of());

    public LogicDockPolicy(int displayMask, int targetingMask, boolean allowlistWhitelist,
                           Set<String> playerNames, Set<String> structureNames) {
        this(displayMask, targetingMask, allowlistWhitelist, playerNames, structureNames,
                extractStructureIds(structureNames));
    }

    public LogicDockPolicy {
        displayMask = TargetCategoryMask.sanitizeDisplay(displayMask);
        targetingMask = TargetCategoryMask.sanitizeTargeting(targetingMask);
        playerNames = normalizeNames(playerNames);
        structureNames = normalizeNames(structureNames);
        structureIds = structureIds == null ? Set.of() : Set.copyOf(structureIds);
    }

    public boolean showsAllCategories() {
        return displayMask == TargetCategoryMask.DISPLAY_MASK;
    }

    /**
     * Цель видима, если хотя бы одна её категория проходит Display Card. Анонимные отметки
     * простого радара без категорий видны только при нефильтрующем Display Card.
     */
    public boolean displayAllows(Set<TargetCategory> categories) {
        if (showsAllCategories()) return true;
        if (categories == null || categories.isEmpty()) return false;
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

    /** Есть ли правило автоцели: категории Targeting Card или принудительные записи чёрного списка. */
    public boolean enablesAutoTarget() {
        return targetingMask != 0
                || !allowlistWhitelist && (!playerNames.isEmpty() || !structureNames.isEmpty() || !structureIds.isEmpty());
    }

    /**
     * Allowlist в режиме белого списка защищает перечисленные имена/UUID от автоцели;
     * в режиме чёрного списка — принудительно допускает их в автоцель в обход категорий.
     */
    public boolean autoTargetAllowed(Set<TargetCategory> categories, String name, boolean structure,
                                     UUID structureId) {
        // Анонимная отметка без категорий (простой радар) не участвует в автоцели и не
        // сопоставляется по имени/UUID, чтобы не раскрывать личность цели.
        if (categories == null || categories.isEmpty()) return false;
        String normalized = normalizeName(name);
        boolean listed = structure
                ? structureId != null && structureIds.contains(structureId)
                        || !normalized.isEmpty() && structureNames.contains(normalized)
                : !normalized.isEmpty() && playerNames.contains(normalized);
        if (allowlistWhitelist) {
            if (listed) return false;
        } else if (listed) {
            return true;
        }
        return targetingAllows(categories);
    }

    public boolean autoTargetAllowed(Set<TargetCategory> categories, String name, boolean structure) {
        return autoTargetAllowed(categories, name, structure, null);
    }

    public static String sanitizeName(String raw) {
        if (raw == null) return "";
        String name = raw.replace('\n', ' ').replace('\r', ' ').replace('\t', ' ').trim();
        return name.length() <= MAX_NAME_LENGTH ? name : name.substring(0, MAX_NAME_LENGTH).trim();
    }

    public static String normalizeName(String raw) {
        return sanitizeName(raw).toLowerCase(Locale.ROOT);
    }

    public static UUID parseStructureId(String raw) {
        String name = sanitizeName(raw);
        if (name.isEmpty()) return null;
        try {
            return UUID.fromString(name);
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Set<UUID> extractStructureIds(Collection<String> names) {
        if (names == null || names.isEmpty()) return Set.of();
        LinkedHashSet<UUID> ids = new LinkedHashSet<>();
        for (String name : names) {
            UUID id = parseStructureId(name);
            if (id != null) ids.add(id);
        }
        return Set.copyOf(ids);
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
