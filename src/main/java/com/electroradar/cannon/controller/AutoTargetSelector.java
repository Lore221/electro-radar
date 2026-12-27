package com.electroradar.cannon.controller;

import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.network.TargetRef;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * Состояние автопоиска цели: удержание уже выбранной цели, бюджет проверок за один поиск,
 * временное исключение заблокированных целей и ограничение частоты полного поиска.
 *
 * <p>Класс не зависит от Minecraft и проверяется отдельными тестами. Поставщик кандидатов и
 * правила их допустимости передаются снаружи.</p>
 */
public final class AutoTargetSelector<C> {
    public static final int SEARCH_INTERVAL_TICKS = 5;
    public static final int BLOCKED_RETRY_TICKS = 20;
    public static final int MAX_PROBES_PER_SEARCH = 8;

    /** Источник кандидатов: точечная проверка удерживаемой цели и полный поиск. */
    public interface Source<C> {
        Optional<C> current(TargetRef target);

        List<C> search();
    }

    /** Правила кандидата и проверка его достижимости. */
    public interface Rule<C> {
        TargetRef target(C candidate);

        boolean available(C candidate);

        /** Допустим ли кандидат для первичного захвата (например, требует свежего наблюдения). */
        boolean capturable(C candidate);

        boolean ownStructure(C candidate);

        boolean allowed(C candidate, LogicDockPolicy policy);

        double distanceSq(C candidate);

        boolean feasible(C candidate, LogicDockPolicy policy);
    }

    private final int searchIntervalTicks;
    private final int maxProbesPerSearch;
    private final Map<TargetRef, Long> deferredUntil = new HashMap<>();
    private TargetRef held;
    private long lastSearchTick = Long.MIN_VALUE;

    public AutoTargetSelector() {
        this(SEARCH_INTERVAL_TICKS, MAX_PROBES_PER_SEARCH);
    }

    AutoTargetSelector(int searchIntervalTicks, int maxProbesPerSearch) {
        this.searchIntervalTicks = Math.max(1, searchIntervalTicks);
        this.maxProbesPerSearch = Math.max(1, maxProbesPerSearch);
    }

    /** Текущая удерживаемая автоцель; {@code null}, если её нет. */
    public TargetRef held() {
        return held;
    }

    /** Быстрый путь: проверяет только удерживаемую цель, не выполняя полную выдачу сети. */
    public TargetRef select(long now, LogicDockPolicy policy, Source<C> source, Rule<C> rule) {
        if (!policy.enablesAutoTarget()) {
            held = null;
            return null;
        }
        pruneDeferred(now);
        if (held != null && !isDeferred(held, now)) {
            Optional<C> current = source.current(held);
            if (current.isPresent()) {
                C candidate = current.get();
                if (eligible(candidate, policy, rule)) return held;
            }
            held = null;
        }
        if (lastSearchTick != Long.MIN_VALUE && now - lastSearchTick < searchIntervalTicks) {
            return null;
        }
        lastSearchTick = now;
        List<C> candidates = new ArrayList<>();
        for (C candidate : source.search()) {
            if (candidate == null) continue;
            TargetRef target = rule.target(candidate);
            if (target == null || isDeferred(target, now)) continue;
            if (!rule.capturable(candidate)) continue;
            if (eligible(candidate, policy, rule)) candidates.add(candidate);
        }
        candidates.sort(Comparator.comparingDouble(rule::distanceSq)
                .thenComparing(candidate -> rule.target(candidate), TargetRef.ORDER));
        int probes = 0;
        for (C candidate : candidates) {
            if (probes >= maxProbesPerSearch) break;
            probes++;
            if (!rule.feasible(candidate, policy)) continue;
            held = rule.target(candidate);
            return held;
        }
        held = null;
        return null;
    }

    /** Временно исключает цель из автопоиска (например, после TRAJECTORY_BLOCKED). */
    public void defer(TargetRef target, long now, int retryTicks) {
        if (target == null) return;
        deferredUntil.put(target, now + Math.max(1, retryTicks));
        if (target.equals(held)) held = null;
        lastSearchTick = Long.MIN_VALUE;
    }

    /** Сбрасывает всё состояние при смене сети или недоступности контроллера. */
    public void reset() {
        held = null;
        deferredUntil.clear();
        lastSearchTick = Long.MIN_VALUE;
    }

    private static <C> boolean eligible(C candidate, LogicDockPolicy policy, Rule<C> rule) {
        return rule.available(candidate)
                && !rule.ownStructure(candidate)
                && rule.allowed(candidate, policy);
    }

    private boolean isDeferred(TargetRef target, long now) {
        Long until = deferredUntil.get(target);
        return until != null && until > now;
    }

    private void pruneDeferred(long now) {
        if (deferredUntil.isEmpty()) return;
        deferredUntil.entrySet().removeIf(entry -> entry.getValue() <= now);
    }
}
