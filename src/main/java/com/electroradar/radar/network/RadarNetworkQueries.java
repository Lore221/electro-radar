package com.electroradar.radar.network;

import com.electroradar.radar.RadarDiagnostics;
import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.dock.TargetCategoryMask;
import com.electroradar.radar.network.RadarNetworkState.AccessibleRadar;
import com.electroradar.radar.network.RadarNetworkState.NetworkRuntime;
import com.electroradar.radar.network.RadarNetworkState.RadarState;
import com.electroradar.radar.network.RadarNetworkState.Registration;
import com.electroradar.radar.network.RadarNetworkState.SectorConfirmation;
import com.electroradar.radar.network.RadarNetworkState.SourceLink;
import com.electroradar.radar.network.RadarNetworkState.TargetEntry;
import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.function.Supplier;

/** Раздельные запросы опубликованных идентичностей и разрешённых сведений о целях. */
final class RadarNetworkQueries {
    private RadarNetworkQueries() { }

    static TargetSnapshot<TargetRef> queryTargetRefs(EndpointKey consumer, Registration registration,
                                                      TargetCategory category, long serverTick,
                                                      Map<EndpointKey, Registration> endpointIndex,
                                                      Map<NetworkId, NetworkRuntime> networks) {
        Objects.requireNonNull(category, "category");
        NetworkRuntime network = networks.get(registration.networkId);
        if (network == null) return TargetSnapshot.empty();
        Set<TargetRef> targets = new HashSet<>();
        for (AccessibleRadar radar : accessibleRadars(consumer, registration, network, endpointIndex)) {
            targets.addAll(radar.state().categories.targets(category));
        }
        if (category == TargetCategory.MOVING_STRUCTURE) {
            for (TargetRef target : network.ownStructures.keySet()) {
                if (ownAccess(network, target, endpointIndex)) targets.add(target);
            }
        }
        List<TargetRef> ordered = targets.stream().filter(target -> target.dimension().equals(consumer.dimension()))
                .sorted(RadarNetworkState.TARGET_ORDER).toList();
        return new TargetSnapshot<>(network.contentVersion, ordered);
    }

    static <T> TargetSnapshot<T> queryTargets(EndpointKey consumer, Registration registration,
                                               TargetCategory category, TargetProjection<T> projection, long serverTick,
                                               Map<EndpointKey, Registration> endpointIndex,
                                               Map<NetworkId, NetworkRuntime> networks) {
        var refs = queryTargetRefs(consumer, registration, category, serverTick, endpointIndex, networks);
        return projectDetails(consumer, registration, refs.targets(), category, projection, serverTick, endpointIndex, networks);
    }

    static TargetSnapshot<TargetRef> queryTargetRefs(EndpointKey consumer, Registration registration,
                                                      long serverTick,
                                                      Map<EndpointKey, Registration> endpointIndex,
                                                      Map<NetworkId, NetworkRuntime> networks) {
        NetworkRuntime network = networks.get(registration.networkId);
        if (network == null) return TargetSnapshot.empty();
        List<AccessibleRadar> radars = accessibleRadars(consumer, registration, network, endpointIndex);
        Set<TargetRef> targets = new HashSet<>();
        for (AccessibleRadar radar : radars) targets.addAll(radar.state().detections.keySet());
        for (TargetRef target : network.ownStructures.keySet()) if (ownAccess(network, target, endpointIndex)) targets.add(target);
        LogicDockPolicy policy = network.dockPolicy;
        if (!policy.showsAllCategories()) {
            RequestCategories categories = new RequestCategories(network, radars, endpointIndex);
            targets.removeIf(target -> !target.dimension().equals(consumer.dimension())
                    || !policy.displayAllows(categories.of(target)));
        }
        List<TargetRef> ordered = targets.stream().filter(target -> target.dimension().equals(consumer.dimension()))
                .sorted(RadarNetworkState.TARGET_ORDER).toList();
        logQuery("target_identity_query", registration.networkId, consumer, network.contentVersion, serverTick,
                () -> "targets=" + ordered.size() + " accessibleRadars=" + radars.size());
        return new TargetSnapshot<>(network.contentVersion, ordered);
    }

    /**
     * Рассчитывает доступность радаров один раз на группу. Переданные UUID проверяются заново
     * через текущий обратный индекс; сохранённый потребителем список не даёт постоянных прав.
     */
    static <T> TargetSnapshot<T> queryTargetDetails(EndpointKey consumer, Registration registration,
                                                     Collection<TargetRef> requestedTargets,
                                                     TargetProjection<T> projection, long serverTick,
                                                     Map<EndpointKey, Registration> endpointIndex,
                                                     Map<NetworkId, NetworkRuntime> networks) {
        return projectDetails(consumer, registration, requestedTargets, null, projection, serverTick, endpointIndex, networks);
    }

    private static <T> TargetSnapshot<T> projectDetails(EndpointKey consumer, Registration registration,
                                                     Collection<TargetRef> requestedTargets, TargetCategory category,
                                                     TargetProjection<T> projection, long serverTick,
                                                     Map<EndpointKey, Registration> endpointIndex,
                                                     Map<NetworkId, NetworkRuntime> networks) {
        Objects.requireNonNull(requestedTargets, "requestedTargets");
        Objects.requireNonNull(projection, "projection");
        NetworkRuntime network = networks.get(registration.networkId);
        if (network == null) return TargetSnapshot.empty();
        long contentVersion = network.contentVersion;
        List<AccessibleRadar> radars = accessibleRadars(consumer, registration, network, endpointIndex);
        Set<EndpointKey> accessible = accessibleEndpoints(radars);
        LogicDockPolicy policy = network.dockPolicy;
        RequestCategories categories = new RequestCategories(network, radars, endpointIndex);
        List<TargetRef> ordered = requestedTargets.stream().filter(Objects::nonNull)
                .filter(target -> target.dimension().equals(consumer.dimension()))
                .distinct().sorted(RadarNetworkState.TARGET_ORDER).toList();
        List<T> results = new ArrayList<>(ordered.size());
        for (TargetRef ref : ordered) {
            TargetEntry entry = network.targets.get(ref);
            LiveResult own = (category == null || category == TargetCategory.MOVING_STRUCTURE)
                    && ownAccess(network, ref, endpointIndex) ? network.ownStructures.get(ref) : null;
            if (own == null && (entry == null || entry.sources.keySet().stream().noneMatch(accessible::contains))) continue;
            Optional<LiveResult> live = own == null ? latestAccessibleMeasurement(entry, accessible, category) : Optional.of(own);
            if (category != null && live.isEmpty()) continue;
            if (category == null && !policy.showsAllCategories() && !policy.displayAllows(categories.of(ref))) continue;
            LiveResult result = live.orElseGet(() -> LiveResult.unavailable(0L, -1L, 0L));
            boolean observing = result.observing();
            TargetView view = new TargetView(ref, observing, result,
                    () -> entry == null ? List.of() : accessibleSources(entry, accessible, category), own != null,
                    () -> categories.of(ref));
            try {
                results.add(Objects.requireNonNull(projection.project(view),
                        "TargetProjection must not return null"));
            } finally {
                view.expire();
            }
        }
        logQuery("target_details_query", registration.networkId, consumer, contentVersion, serverTick,
                () -> "requested=" + ordered.size() + " returned=" + results.size()
                        + " accessibleRadars=" + radars.size());
        return new TargetSnapshot<>(contentVersion, results);
    }

    static <T> TargetSnapshot<T> queryTargets(EndpointKey consumer, Registration registration,
                                               TargetProjection<T> projection, long serverTick,
                                               Map<EndpointKey, Registration> endpointIndex,
                                               Map<NetworkId, NetworkRuntime> networks) {
        TargetSnapshot<TargetRef> refs = queryTargetRefs(consumer, registration, serverTick,
                endpointIndex, networks);
        return queryTargetDetails(consumer, registration, refs.targets(), projection, serverTick,
                endpointIndex, networks);
    }

    static TargetSources sourcesForTarget(EndpointKey consumer, Registration registration, TargetRef target,
                                          long serverTick,
                                          Map<EndpointKey, Registration> endpointIndex,
                                          Map<NetworkId, NetworkRuntime> networks) {
        NetworkRuntime network = networks.get(registration.networkId);
        long contentVersion = network == null ? 0 : network.contentVersion;
        if (network == null || !target.dimension().equals(consumer.dimension())) {
            return new TargetSources(target, contentVersion, List.of(), Optional.empty());
        }
        LiveResult own = ownAccess(network, target, endpointIndex) ? network.ownStructures.get(target) : null;
        if (own != null) return new TargetSources(target, contentVersion, List.of(), Optional.of(own), true);
        TargetEntry entry = network.targets.get(target);
        if (entry == null) return new TargetSources(target, contentVersion, List.of(), Optional.empty());
        List<AccessibleRadar> radars = accessibleRadars(consumer, registration, network, endpointIndex);
        Set<EndpointKey> endpoints = accessibleEndpoints(radars);
        List<RadarSource> sources = accessibleSources(entry, endpoints);
        Optional<LiveResult> live = latestAccessibleMeasurement(entry, endpoints);
        logQuery("target_sources_query", registration.networkId, consumer, contentVersion, serverTick,
                () -> "target=" + target + " sources=" + sources.size() + " observing="
                        + sources.stream().anyMatch(RadarSource::observing));
        return new TargetSources(target, contentVersion, sources, live);
    }

    static Optional<TargetRef> selectedTarget(EndpointKey consumer, Registration registration,
                                               long serverTick, Map<NetworkId, NetworkRuntime> networks) {
        NetworkRuntime network = networks.get(registration.networkId);
        TargetRef current = network == null ? null : network.selectedTarget;
        Optional<TargetRef> selected = current != null && current.dimension().equals(consumer.dimension())
                ? Optional.of(current) : Optional.empty();
        logQuery("selected_target_query", registration.networkId, consumer,
                network == null ? 0 : network.contentVersion, serverTick,
                () -> "accepted=true selected=" + selected.map(Object::toString).orElse("none"));
        return selected;
    }

    /** Проверка видимости цели по Display Card для одного запроса; Shell Alarm её не использует. */
    static boolean isTargetVisible(EndpointKey consumer, Registration registration, TargetRef target,
                                   Map<EndpointKey, Registration> endpointIndex,
                                   Map<NetworkId, NetworkRuntime> networks) {
        NetworkRuntime network = networks.get(registration.networkId);
        if (network == null || !target.dimension().equals(consumer.dimension())) return false;
        LogicDockPolicy policy = network.dockPolicy;
        if (policy.showsAllCategories()) return true;
        List<AccessibleRadar> radars = accessibleRadars(consumer, registration, network, endpointIndex);
        RequestCategories categories = new RequestCategories(network, radars, endpointIndex);
        return policy.displayAllows(categories.of(target));
    }

    /**
     * Ленивый обратный индекс категорий в пределах одного запроса: строится один раз, только
     * если проекция или фильтр реально запросили категории.
     */
    private static final class RequestCategories {
        private final NetworkRuntime network;
        private final List<AccessibleRadar> radars;
        private final Map<EndpointKey, Registration> endpointIndex;
        private Map<TargetRef, Set<TargetCategory>> index;

        private RequestCategories(NetworkRuntime network, List<AccessibleRadar> radars,
                                  Map<EndpointKey, Registration> endpointIndex) {
            this.network = network;
            this.radars = radars;
            this.endpointIndex = endpointIndex;
        }

        private Set<TargetCategory> of(TargetRef target) {
            if (this.index == null) this.index = build();
            Set<TargetCategory> categories = this.index.get(target);
            return categories == null ? Set.of() : categories;
        }

        private Map<TargetRef, Set<TargetCategory>> build() {
            Map<TargetRef, EnumSet<TargetCategory>> collected = new HashMap<>();
            for (AccessibleRadar radar : this.radars) {
                for (TargetCategory category : TargetCategoryMask.DISPLAY_CATEGORIES) {
                    for (TargetRef target : radar.state().categories.targets(category)) {
                        collected.computeIfAbsent(target, ignored -> EnumSet.noneOf(TargetCategory.class)).add(category);
                    }
                }
            }
            for (TargetRef structure : this.network.ownStructures.keySet()) {
                if (ownAccess(this.network, structure, this.endpointIndex)) {
                    collected.computeIfAbsent(structure, ignored -> EnumSet.noneOf(TargetCategory.class))
                            .add(TargetCategory.MOVING_STRUCTURE);
                }
            }
            Map<TargetRef, Set<TargetCategory>> result = new HashMap<>(collected.size());
            collected.forEach((target, categories) -> result.put(target, Set.copyOf(categories)));
            return result;
        }
    }

    static List<AccessibleRadar> accessibleRadars(EndpointKey consumer, Registration consumerRegistration,
                                                   NetworkRuntime network,
                                                   Map<EndpointKey, Registration> endpointIndex) {
        List<AccessibleRadar> available = new ArrayList<>();
        for (Map.Entry<EndpointKey, RadarState> entry : network.radars.entrySet()) {
            Registration registration = endpointIndex.get(entry.getKey());
            RadarState state = entry.getValue();
            if (registration != null && registration.role == EndpointRole.RADAR
                    && registration.networkId.equals(consumerRegistration.networkId)
                    && registration.token.equals(state.token)
                    && entry.getKey().dimension().equals(consumer.dimension())) {
                available.add(new AccessibleRadar(entry.getKey(), state));
            }
        }
        return available;
    }

    /** Проверяет то же измерение, которое попадёт в снимок монитора, включая его затухание. */
    static boolean hasVisibleAccessibleMeasurement(List<AccessibleRadar> radars, TargetEntry entry,
                                                   long serverTick) {
        if (entry == null) return false;
        return latestAccessibleMeasurement(entry, accessibleEndpoints(radars))
                .filter(result -> result.availability() == TargetAvailability.AVAILABLE)
                .filter(result -> result.observing() || result.freezeTick() >= 0
                        && serverTick - result.freezeTick() < result.fadeDurationTicks())
                .isPresent();
    }

    /** Только радар раскрывает структуру своего размещения; монитор не является источником наблюдений. */
    static boolean ownAccess(NetworkRuntime network, TargetRef target, Map<EndpointKey, Registration> endpointIndex) {
        if (network.kind == NetworkKind.SIMPLE_RADAR || target.sourceKind() != TargetRef.SourceKind.MOVING_STRUCTURE) return false;
        for (var entry : endpointIndex.entrySet()) {
            if (entry.getKey() instanceof EndpointKey.Moving moving && moving.structureId().equals(target.id())
                    && moving.dimension().equals(target.dimension()) && entry.getValue().networkId.equals(network.id)
                    && entry.getValue().role == EndpointRole.RADAR) return true;
        }
        return false;
    }

    private static Set<EndpointKey> accessibleEndpoints(List<AccessibleRadar> radars) {
        Set<EndpointKey> endpoints = new HashSet<>();
        for (AccessibleRadar radar : radars) endpoints.add(radar.endpoint());
        return endpoints;
    }

    private static Optional<LiveResult> latestAccessibleMeasurement(TargetEntry entry, Set<EndpointKey> endpoints) {
        return latestAccessibleMeasurement(entry, endpoints, null);
    }

    private static Optional<LiveResult> latestAccessibleMeasurement(TargetEntry entry, Set<EndpointKey> endpoints,
                                                                   TargetCategory category) {
        LiveResult selected = null;
        for (Map.Entry<EndpointKey, SourceLink> source : entry.sources.entrySet()) {
            if (!endpoints.contains(source.getKey())) continue;
            LiveResult candidate = bestMeasurement(source.getValue(), category).orElse(null);
            if (candidate != null && (selected == null
                    || candidate.observing() && !selected.observing()
                    || candidate.observing() == selected.observing()
                    && candidate.sampledTick() > selected.sampledTick())) {
                selected = candidate;
            }
        }
        return Optional.ofNullable(selected);
    }

    private static Optional<LiveResult> bestMeasurement(SourceLink link, TargetCategory category) {
        LiveResult selected = null;
        for (SectorConfirmation confirmation : link.sectors.values()) {
            if (category != null && !confirmation.categories.contains(category)) continue;
            LiveResult candidate = confirmation.measurement;
            if (candidate != null && (selected == null
                    || candidate.observing() && !selected.observing()
                    || candidate.observing() == selected.observing()
                    && candidate.sampledTick() > selected.sampledTick())) selected = candidate;
        }
        return Optional.ofNullable(selected);
    }

    private static List<RadarSource> accessibleSources(TargetEntry target, Set<EndpointKey> endpoints) {
        return accessibleSources(target, endpoints, null);
    }

    private static List<RadarSource> accessibleSources(TargetEntry target, Set<EndpointKey> endpoints,
                                                      TargetCategory category) {
        List<RadarSource> sources = new ArrayList<>();
        for (Map.Entry<EndpointKey, SourceLink> source : target.sources.entrySet()) {
            if (endpoints.contains(source.getKey())) {
                bestConfirmation(source.getValue(), category).ifPresent(value -> sources.add(new RadarSource(
                        source.getKey(), value.getKey(), value.getValue().missedVisits,
                        value.getValue().measurement != null && value.getValue().measurement.observing(),
                        value.getValue().lastSuccessfulVisitTick,
                        value.getValue().classification)));
            }
        }
        return List.copyOf(sources);
    }

    private static Optional<Map.Entry<Integer, SectorConfirmation>> bestConfirmation(SourceLink link,
                                                                                    TargetCategory category) {
        Map.Entry<Integer, SectorConfirmation> selected = null;
        for (Map.Entry<Integer, SectorConfirmation> entry : link.sectors.entrySet()) {
            if (category != null && !entry.getValue().categories.contains(category)) continue;
            LiveResult candidate = entry.getValue().measurement;
            LiveResult current = selected == null ? null : selected.getValue().measurement;
            if (selected == null || candidate != null && (current == null
                    || candidate.observing() && !current.observing()
                    || candidate.observing() == current.observing()
                    && candidate.sampledTick() > current.sampledTick())) selected = entry;
        }
        return Optional.ofNullable(selected);
    }

    private static void logQuery(String event, NetworkId networkId, EndpointKey consumer,
                                 long contentVersion, long serverTick,
                                 Supplier<String> details) {
        if (RadarDiagnostics.queryDiagnosticsEnabled()) {
            RadarDiagnostics.log(event, networkId, consumer, contentVersion, serverTick, details.get());
        }
    }
}
