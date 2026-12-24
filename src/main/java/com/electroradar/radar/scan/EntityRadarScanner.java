package com.electroradar.radar.scan;

import com.electroradar.radar.network.RadarDetection;
import com.electroradar.radar.network.TargetRef;
import com.electroradar.radar.spatial.RadarSpatial;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Predicate;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.neoforged.neoforge.entity.PartEntity;

/**
 * Stateless-сервис одного полного прохода по загруженным сущностям мира.
 *
 * <p>Область, фильтр и расписание принадлежат вызывающему прибору. Сканер не знает о сети,
 * endpoint или длительности окна и не сохраняет ссылок на Entity после возврата. Поиск
 * выполняется через {@code ServerLevel.getEntities}; он не загружает чанки и не делает
 * дополнительный UUID lookup. Результат содержит только идентичности целей, пригодные
 * для передачи сетевому менеджеру.</p>
 *
 * <p><b>Составные сущности.</b> В NeoForge hitbox такой сущности (например, дракона) состоит из
 * собственного bounding box родителя и отдельных {@link PartEntity}. {@code Level.getEntities}
 * возвращает родителя, только если область пересекает его собственный box, а части добавляет
 * отдельным проходом по {@code getPartEntities()} со своей проверкой пересечения. Поэтому
 * части нельзя отбрасывать: если область задевает только хвост или голову дракона, в выборке
 * будет лишь часть, и без неё родитель потерялся бы. Инварианты прохода:</p>
 * <ul>
 *   <li>геометрия проверяется по тому фрагменту hitbox, который вернул мир (родитель или часть):
 *       цель найдена, если область пересекает хотя бы один её фрагмент;</li>
 *   <li>идентичность, допуск и «живость» всегда берутся у корневого родителя: UUID части
 *       {@code ServerLevel.getEntity(UUID)} не разрешает, и цель с таким UUID навсегда осталась бы
 *       UNAVAILABLE;</li>
 *   <li>дедупликация идёт по {@link TargetRef} родителя, поэтому несколько попавших в область
 *       частей и сам родитель дают ровно одно обнаружение.</li>
 * </ul>
 */
public final class EntityRadarScanner {
    /**
     * Предел глубины цепочки «часть → родитель». В NeoForge части не вкладываются друг в друга,
     * но чужой мод может это сделать; предел защищает от зацикленной цепочки.
     */
    private static final int MAX_PART_DEPTH = 8;

    /**
     * Выполняет полный поиск: грубая выборка мира, фильтр допуска, точная область и дедупликация.
     * Predicate применяется внутри запроса мира к корневой цели вместе с проверкой {@code isAlive};
     * это уменьшает последующую работу, а {@link RadarScanArea#contains(Entity)} остаётся
     * обязательной точной проверкой фрагмента hitbox.
     *
     * @param level серверное измерение, в котором выполняется поиск
     * @param area контракт грубой и точной пространственной проверки
     * @param eligibility дополнительное правило допуска конкретного радара; получает корневую цель, а не часть
     * @return неизменяемый полный результат; пустой список также означает завершённый проход
     */
    public ScanResult scan(
            ServerLevel level,
            RadarScanArea area,
            Predicate<? super Entity> eligibility
    ) {
        EntitySearchResult entities = scanEntities(level, area, eligibility);
        List<RadarDetection> detections = entities.entities().keySet().stream()
                .map(RadarDetection::of).toList();
        return new ScanResult(entities.candidateCount(), entities.acceptedHitboxCount(), detections);
    }

    /** Выполняет ровно один тесный spatial query и возвращает корневые сущности только вызывающему Pre. */
    public EntitySearchResult scanEntities(
            ServerLevel level,
            RadarScanArea area,
            Predicate<? super Entity> eligibility
    ) {
        Objects.requireNonNull(level, "level");
        Objects.requireNonNull(area, "area");
        Objects.requireNonNull(eligibility, "eligibility");

        if (area.isEmpty()) return new EntitySearchResult(0, 0, Map.of());

        // Каждый элемент выборки — фрагмент hitbox: обычная сущность, родитель составной сущности
        // или одна из его частей. Фильтр смотрит на цель, которую фрагмент представляет.
        List<Entity> candidates = new ArrayList<>(level.getEntities((Entity) null, area.queryBounds(), hitbox -> {
            Entity target = rootTarget(hitbox);
            return target != null && target.isAlive() && eligibility.test(target);
        }));
        // NeoForge adds multipart hitboxes outside Sable's inclusive entity getter.
        for (Entity part : level.getPartEntities()) {
            Entity root = rootTarget(part);
            if (root != null && root.isAlive() && eligibility.test(root)
                    && !candidates.contains(part) && RadarSpatial.hitboxInside(area, part)) {
                candidates.add(part);
            }
        }
        Map<TargetRef, Entity> found = new LinkedHashMap<>();
        int acceptedHitboxes = 0;
        for (Entity hitbox : candidates) {
            // Точная форма проверяется по собственному box фрагмента: именно он пересёкся с грубым AABB.
            if (!RadarSpatial.hitboxInside(area, hitbox)) {
                continue;
            }
            Entity target = rootTarget(hitbox);
            if (target == null) {
                continue;
            }
            acceptedHitboxes++;
            // Полный TargetRef отделяет одинаковые UUID из разных измерений и видов источника.
            // Для части здесь UUID родителя, поэтому putIfAbsent схлопывает все её фрагменты в одну цель.
            TargetRef ref = new TargetRef(level.dimension(), TargetRef.SourceKind.ENTITY, target.getUUID());
            found.putIfAbsent(ref, target);
        }
        return new EntitySearchResult(candidates.size(), acceptedHitboxes,
                Collections.unmodifiableMap(new LinkedHashMap<>(found)));
    }

    /** Проверяет уже разрешённую цель по текущим box родителя и актуальных частей. */
    public static boolean anyHitboxInside(Entity root, RadarScanArea area) {
        if (root == null || area == null || !root.isAlive()) return false;
        if (RadarSpatial.hitboxInside(area, root)) return true;
        Entity[] parts = root.getParts();
        if (parts == null) return false;
        for (Entity part : parts) {
            if (part != null && rootTarget(part) == root && RadarSpatial.hitboxInside(area, part)) return true;
        }
        return false;
    }

    /**
     * Возвращает сущность, которую представляет фрагмент hitbox: себя для обычной сущности или
     * корневого родителя для {@link PartEntity}. Возвращает {@code null}, если цепочка слишком
     * глубокая или родитель оказался в другом мире: такую цель нельзя честно отнести к этому проходу.
     */
    private static Entity rootTarget(Entity hitbox) {
        Entity current = hitbox;
        for (int depth = 0; current instanceof PartEntity<?> part; depth++) {
            if (depth >= MAX_PART_DEPTH) {
                return null;
            }
            current = part.getParent();
            if (current == null) {
                return null;
            }
        }
        return current.level() == hitbox.level() ? current : null;
    }

    /** Результат поиска краткоживущ; Entity не сохраняется в сетевой таблице. */
    public record EntitySearchResult(int candidateCount, int acceptedHitboxCount,
                                     Map<TargetRef, Entity> entities) {
        public EntitySearchResult {
            if (candidateCount < 0 || acceptedHitboxCount < 0 || acceptedHitboxCount > candidateCount) {
                throw new IllegalArgumentException("Search counts are invalid");
            }
            entities = Collections.unmodifiableMap(new LinkedHashMap<>(entities));
        }
    }

    /**
     * Полный неизменяемый результат одного прохода.
     * {@code candidateCount} считает фрагменты hitbox (сущности и части), прошедшие грубый
     * AABB-запрос и допуск их цели; {@code acceptedHitboxCount} считает фрагменты, прошедшие ещё
     * и точную форму, до дедупликации по цели; {@code detections} содержит уникальные цели
     * для сетевого API. Поэтому у дракона, задетого тремя частями, accepted=3, а обнаружение одно.
     */
    public record ScanResult(int candidateCount, int acceptedHitboxCount, List<RadarDetection> detections) {
        public ScanResult {
            if (candidateCount < 0 || acceptedHitboxCount < 0 || acceptedHitboxCount > candidateCount) {
                throw new IllegalArgumentException("Scan counts are invalid");
            }
            detections = List.copyOf(detections);
        }
    }
}
