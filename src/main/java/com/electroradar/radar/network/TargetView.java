package com.electroradar.radar.network;

import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.Supplier;

/**
 * Read-only данные одной цели, передаваемые {@link TargetProjection} во время запроса.
 *
 * <p>Статус наблюдения вычисляется только по радарам, доступным текущему потребителю.
 * {@link #liveResult()} содержит последнее разрешённое измерение и явно отличает его от
 * текущего наблюдения и замороженной серверной памяти. Источники и категории материализуются
 * лениво: монитору и запросам Shell Alarm категории не нужны. После возврата из проекции
 * представление закрывается.</p>
 */
public final class TargetView {
    private final TargetRef target;
    private final boolean observingNow;
    private final LiveResult liveResult;
    private final boolean registeredStructure;
    private Supplier<Set<TargetCategory>> categoriesFactory;
    private Set<TargetCategory> categories;
    private Supplier<List<RadarSource>> sourcesFactory;
    private List<RadarSource> sources;
    private boolean active = true;

    TargetView(
            TargetRef target,
            boolean observingNow,
            LiveResult liveResult,
            Supplier<List<RadarSource>> sourcesFactory,
            boolean registeredStructure,
            Supplier<Set<TargetCategory>> categoriesFactory
    ) {
        this.target = Objects.requireNonNull(target, "target");
        this.observingNow = observingNow;
        this.liveResult = Objects.requireNonNull(liveResult, "liveResult");
        this.registeredStructure = registeredStructure;
        this.categoriesFactory = Objects.requireNonNull(categoriesFactory, "categoriesFactory");
        this.sourcesFactory = Objects.requireNonNull(sourcesFactory, "sourcesFactory");
    }

    /** Возвращает полную идентичность цели: измерение, вид источника и UUID. */
    public TargetRef target() {
        ensureActive();
        return target;
    }

    /** Собственная структура сети доступна без радарного наблюдения. */
    public boolean registeredStructure() {
        ensureActive();
        return registeredStructure;
    }

    /** Совместимое имя для текущего, уже опубликованного результата проверки доступных радаров. */
    @Deprecated
    public boolean detectedThisWindow() {
        ensureActive();
        return observingNow;
    }

    /** Возвращает факт наблюдения по последнему измерению доступного источника. */
    public boolean observingNow() {
        ensureActive();
        return observingNow;
    }

    /** Возвращает true, если доступные радары только помнят цель после пропущенных сканов. */
    public boolean remembering() {
        ensureActive();
        return liveResult.availability() == TargetAvailability.AVAILABLE && !observingNow;
    }

    /**
     * Возвращает уже опубликованный общий результат получения живых данных.
     * {@code UNAVAILABLE} не удаляет обнаружения и не доказывает, что цель уничтожена.
     */
    public LiveResult liveResult() {
        ensureActive();
        return liveResult;
    }

    /** Категории цели вычисляются только при первом обращении (например, автоцелью). */
    public Set<TargetCategory> categories() {
        ensureActive();
        if (categories == null) {
            categories = Set.copyOf(categoriesFactory.get());
        }
        return categories;
    }

    /**
     * Возвращает подробные сведения только об источниках, доступных этой регистрации.
     * Список создаётся при первом обращении и неизменяем; если проекция не вызывает этот
     * метод, ни одного объекта {@link RadarSource} для полного запроса не создаётся.
     */
    public List<RadarSource> sources() {
        ensureActive();
        if (sources == null) {
            sources = List.copyOf(sourcesFactory.get());
        }
        return sources;
    }

    /** Закрывает короткоживущее представление сразу после завершения проекции. */
    void expire() {
        active = false;
        categories = null;
        categoriesFactory = null;
        sources = null;
        sourcesFactory = null;
    }

    private void ensureActive() {
        if (!active) {
            throw new IllegalStateException("TargetView is valid only while its projection is running");
        }
    }
}
