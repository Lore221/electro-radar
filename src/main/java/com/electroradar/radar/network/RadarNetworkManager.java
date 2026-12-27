package com.electroradar.radar.network;

import com.electroradar.config.RadarServerConfig;
import com.electroradar.radar.RadarDiagnostics;
import com.electroradar.radar.dock.LogicDockBindings;
import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.network.RadarNetworkState.AccessibleRadar;
import com.electroradar.radar.network.RadarNetworkState.NetworkRuntime;
import com.electroradar.radar.network.RadarNetworkState.RadarState;
import com.electroradar.radar.network.RadarNetworkState.Registration;
import com.electroradar.radar.network.RadarNetworkState.SectorConfirmation;
import com.electroradar.radar.network.RadarNetworkState.SourceLink;
import com.electroradar.radar.network.RadarNetworkState.TargetEntry;
import com.electroradar.radar.network.RadarNetworkState.VisitPhase;
import com.electroradar.radar.network.RadarNetworkState.VisitWindow;
import com.electroradar.radar.network.RadarNetworkState.ZoneVisit;
import com.electroradar.radar.scan.EntityRadarScanner;
import com.electroradar.radar.scan.EntityTargetCategories;
import com.electroradar.radar.spatial.RadarSpatial;
import com.electroradar.radar.spatial.ScanAnchor;
import com.electroradar.radar.spatial.StructureBody;
import com.electroradar.radar.spatial.StructureContact;
import com.electroradar.radar.visual.RadarVisualGeometry;
import com.electroradar.radar.visual.RadarVisualProfile;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.event.server.ServerStartingEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Серверный координатор секторного наблюдения и владелец регистраций, обнаружений и памяти.
 *
 * <p>Всё выполняется на серверном потоке в ServerTickEvent.Pre, до тиков BlockEntity, поэтому
 * потребители в том же тике читают уже завершённый результат.</p>
 *
 * <p><b>Окна.</b> У каждой сети своё окно длиной D тиков. Внутри сети все радары меняют
 * сектор и ищут цели синхронно. Первое окно сети начинается в тик, где
 * {@code (tick - offset) mod D == 0}, где {@code offset} выводится из NetworkId. Поэтому разные
 * сети, даже загруженные одновременно, ищут цели в разные тики, а не одним пиком.</p>
 *
 * <p><b>Посещение.</b> Для источника каждое окно — это одно посещение сектора с явной фазой
 * {@link VisitPhase}: IDLE → (окно началось) → OBSERVING или SKIPPED → (следующее окно) → ...
 * В начале OBSERVING выполняется ровно один пространственный поиск, затем до конца окна
 * найденный набор UUID проверяется в четырёхтиковой фазе своей сети. Готовность источника
 * и границы посещения проверяются каждый тик; первое измерение после поиска выполняется сразу.</p>
 *
 * <p><b>Версия.</b> У сети один счётчик {@code contentVersion} — версия видимого содержимого
 * (гарантии и их границы описаны в {@link TargetSnapshot}). Он берётся из общей для менеджера
 * монотонной последовательности, поэтому номер никогда не повторяется, даже если runtime сети
 * удалили и создали заново.</p>
 */
public final class RadarNetworkManager {
    private static final EntityRadarScanner SCANNER = new EntityRadarScanner();
    /** Все обращения к карте идут под {@code synchronized (MANAGERS)}. */
    private static final Map<MinecraftServer, RadarNetworkManager> MANAGERS = new IdentityHashMap<>();
    /** Длительность окна простого радара не зависит от серверной конфигурации. */
    private static final long SIMPLE_RADAR_WINDOW_TICKS = 10L;
    private final MinecraftServer server;
    private final Map<EndpointKey, Registration> endpointIndex = new HashMap<>();
    private final Map<NetworkId, Set<EndpointKey>> endpointsByNetwork = new HashMap<>();
    private final Map<NetworkId, NetworkRuntime> networks = new HashMap<>();
    private long serverTick;
    private long versionSequence;
    private boolean closed;

    private RadarNetworkManager(MinecraftServer server) {
        this.server = Objects.requireNonNull(server, "server");
    }

    public static RadarNetworkManager forServer(MinecraftServer server) {
        Objects.requireNonNull(server, "server");
        if (!server.isSameThread()) throw new IllegalStateException("Radar network access must run on server thread");
        synchronized (MANAGERS) {
            RadarNetworkManager manager = MANAGERS.get(server);
            if (manager == null || manager.closed) {
                throw new IllegalStateException("Radar network manager is not active for this server");
            }
            return manager;
        }
    }

    public static void onServerStarting(ServerStartingEvent event) {
        MinecraftServer server = event.getServer();
        RadarNetworkManager previous;
        synchronized (MANAGERS) { previous = MANAGERS.put(server, new RadarNetworkManager(server)); }
        if (previous != null && !previous.closed) previous.close();
        RadarDiagnostics.log("network_manager_started", null, null, null, 0L, "phase=per_network_pre_tick");
    }

    public static void onServerTick(ServerTickEvent.Pre event) {
        RadarNetworkManager manager;
        synchronized (MANAGERS) { manager = MANAGERS.get(event.getServer()); }
        if (manager != null) {
            RadarSpatial.backend().beginPhase(event.getServer());
            try { manager.beginServerTick(); }
            finally { RadarSpatial.backend().completePhase(); }
        }
    }

    public static void onServerStopped(ServerStoppedEvent event) {
        RadarSpatial.backend().clear();
        RadarNetworkManager manager;
        synchronized (MANAGERS) { manager = MANAGERS.remove(event.getServer()); }
        if (manager != null && !manager.closed) {
            RadarDiagnostics.log("network_manager_stopping", null, null, null, manager.serverTick,
                    "networks=" + manager.networks.size());
            manager.close();
        }
    }

    public long currentServerTick() {
        checkActive();
        return serverTick;
    }

    /** Регистрирует источник; он начинает участвовать со следующего окна своей сети. */
    public RegistrationToken registerRadar(EndpointKey endpoint, NetworkId networkId, NetworkPolicy policy,
                                           RadarObservationSource source) {
        checkActive();
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(networkId, "networkId");
        Objects.requireNonNull(policy, "policy");
        Objects.requireNonNull(source, "source");
        ensureCompatiblePolicy(endpoint, networkId, policy);
        kinds().claim(networkId, source.networkKind());
        NetworkRuntime existing = networks.get(networkId);
        if (source.networkKind() == NetworkKind.INTERCEPTION
                || existing != null && existing.kind != null && existing.kind != source.networkKind())
            throw new IllegalArgumentException("Cannot mix ordinary and simple radar sources");
        Set<NetworkId> changed = new HashSet<>();
        removePreviousRegistration(endpoint, changed);
        NetworkRuntime network = networks.computeIfAbsent(networkId, NetworkRuntime::new);
        network.policy = policy;
        network.dockPolicy = LogicDockBindings.forServer(server).policy(networkId);
        network.bindKind(source.networkKind());
        RegistrationToken token = RegistrationToken.create();
        long participatesFromSlot = network.windowStarted() ? network.slotSerial + 1 : 0;
        endpointIndex.put(endpoint, new Registration(networkId, EndpointRole.RADAR, token));
        addNetworkEndpoint(networkId, endpoint);
        network.radars.put(endpoint, new RadarState(token, participatesFromSlot, source));
        changed.add(networkId);
        markChanged(changed);
        RadarDiagnostics.log("radar_registered", networkId, endpoint, null, serverTick,
                () -> "token=" + token.value() + " participatesFromSlot=" + participatesFromSlot
                        + " nextBoundary=" + (network.windowStarted() ? network.windowEndTick : "aligned_start"));
        return token;
    }

    public RegistrationToken register(EndpointKey endpoint, NetworkId networkId, EndpointRole role) {
        checkActive();
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(networkId, "networkId");
        Objects.requireNonNull(role, "role");
        if (role == EndpointRole.RADAR) throw new IllegalArgumentException("Use registerRadar for radar endpoints");
        if (role == EndpointRole.DOCK) throw new IllegalArgumentException("Use registerDock for dock endpoints");
        Set<NetworkId> changed = new HashSet<>();
        removePreviousRegistration(endpoint, changed);
        RegistrationToken token = RegistrationToken.create();
        endpointIndex.put(endpoint, new Registration(networkId, role, token));
        addNetworkEndpoint(networkId, endpoint);
        markChanged(changed);
        RadarDiagnostics.log("consumer_registered", networkId, null, null, serverTick,
                () -> "endpoint=" + endpoint + " role=" + role + " token=" + token.value());
        return token;
    }

    /** Registers the single Logic Dock policy provider of a radar network. */
    public RegistrationToken registerDock(EndpointKey endpoint, NetworkId networkId, LogicDockPolicy policy) {
        checkActive();
        Objects.requireNonNull(endpoint, "endpoint");
        Objects.requireNonNull(networkId, "networkId");
        Objects.requireNonNull(policy, "policy");
        if (networkKind(networkId).filter(kind -> kind == NetworkKind.INTERCEPTION).isPresent()) {
            throw new IllegalArgumentException("Logic Dock requires a radar network: " + networkId);
        }
        NetworkRuntime existing = networks.get(networkId);
        if (existing != null && existing.kind == NetworkKind.INTERCEPTION) {
            throw new IllegalArgumentException("Logic Dock requires a radar network: " + networkId);
        }
        if (existing != null && existing.dockEndpoint != null && !existing.dockEndpoint.equals(endpoint)) {
            throw new IllegalStateException("Radar network already has a Logic Dock: " + networkId);
        }
        Set<NetworkId> changed = new HashSet<>();
        removePreviousRegistration(endpoint, changed);
        NetworkRuntime network = networks.computeIfAbsent(networkId, NetworkRuntime::new);
        RegistrationToken token = RegistrationToken.create();
        endpointIndex.put(endpoint, new Registration(networkId, EndpointRole.DOCK, token));
        addNetworkEndpoint(networkId, endpoint);
        network.dockPolicy = policy;
        network.dockEndpoint = endpoint;
        LogicDockBindings.forServer(server).updatePolicy(networkId, policy);
        changed.add(networkId);
        markChanged(changed);
        RadarDiagnostics.log("logic_dock_registered", networkId, endpoint, null, serverTick,
                () -> "token=" + token.value() + " policy=" + policy);
        return token;
    }

    /** Replaces the resolved policy of the registered Logic Dock and invalidates cached views. */
    public boolean updateDockPolicy(EndpointKey endpoint, NetworkId networkId, RegistrationToken token,
                                    LogicDockPolicy policy) {
        checkActive();
        Objects.requireNonNull(policy, "policy");
        Registration registration = matchingRegistration(endpoint, networkId, token, EndpointRole.DOCK);
        if (registration == null) return false;
        NetworkRuntime network = networks.get(networkId);
        if (network == null) return false;
        if (!network.dockPolicy.equals(policy)) {
            network.dockPolicy = policy;
            markChanged(Set.of(networkId));
        }
        LogicDockBindings.forServer(server).updatePolicy(networkId, policy);
        return true;
    }

    /** Current Logic Dock policy of a consumer's network, or {@link LogicDockPolicy#NONE}. */
    public LogicDockPolicy logicDockPolicy(EndpointKey consumer, NetworkId networkId, RegistrationToken token) {
        checkActive();
        Registration registration = queryRegistration(consumer, networkId, token, "logic_dock_policy");
        if (registration == null) return LogicDockPolicy.NONE;
        NetworkRuntime network = networks.get(networkId);
        if (network == null) return LogicDockBindings.forServer(server).policy(networkId);
        return network.dockPolicy;
    }

    public boolean isCurrentRegistration(EndpointKey endpoint, NetworkId networkId, RegistrationToken token) {
        checkActive();
        Registration registration = endpointIndex.get(endpoint);
        return registration != null && registration.networkId.equals(networkId) && registration.token.equals(token);
    }

    public boolean isTargetVisible(EndpointKey consumer, NetworkId networkId, RegistrationToken token,
                                   TargetRef target) {
        checkActive();
        Objects.requireNonNull(target, "target");
        Registration registration = queryRegistration(consumer, networkId, token, "is_target_visible");
        if (registration == null) return false;
        return RadarNetworkQueries.isTargetVisible(consumer, registration, target, endpointIndex, networks);
    }

    private RadarNetworkKinds kinds() {
        return server.overworld().getDataStorage().computeIfAbsent(RadarNetworkKinds.FACTORY,"electroradar_network_kinds");
    }

    /** Фиксирует тип при создании/копировании ID до первой регистрации прибора. */
    public void declareNetworkKind(NetworkId id, NetworkKind kind) {
        checkActive();
        kinds().claim(Objects.requireNonNull(id), Objects.requireNonNull(kind));
    }

    public Optional<NetworkKind> networkKind(NetworkId id) {
        checkActive();
        NetworkRuntime network = networks.get(id);
        return network == null || network.kind == null ? kinds().kind(id) : Optional.of(network.kind);
    }

    public List<EndpointKey> registeredEndpoints(NetworkId networkId) {
        checkActive();
        Set<EndpointKey> endpoints = endpointsByNetwork.get(Objects.requireNonNull(networkId, "networkId"));
        return endpoints == null ? List.of() : endpoints.stream().sorted(RadarNetworkState.ENDPOINT_ORDER).toList();
    }

    /** Текущее посещение источника для отображения; пусто, если источник сейчас не наблюдает. */
    public Optional<RadarVisualWindow> visualWindowForRadar(EndpointKey radar) {
        checkActive();
        Registration registration = endpointIndex.get(radar);
        NetworkRuntime network = registration == null ? null : networks.get(registration.networkId);
        RadarState state = network == null ? null : network.radars.get(radar);
        if (registration == null || registration.role != EndpointRole.RADAR || state == null
                || !state.token.equals(registration.token) || state.plan == null
                || !state.observing() || state.visitWindow == null) {
            return Optional.empty();
        }
        VisitWindow window = state.visitWindow;
        List<Integer> active = window.activeSectorIndices().stream()
                .filter(index -> {
                    ZoneVisit zone = state.zoneVisits.get(index);
                    return zone != null && zone.observing();
                }).toList();
        if (active.isEmpty()) return Optional.empty();
        return Optional.of(new RadarVisualWindow(state.plan.profile(), active,
                window.startTick(), window.endTick()));
    }

    public boolean unregister(EndpointKey endpoint, NetworkId networkId, RegistrationToken token) {
        checkActive();
        Registration registration = matchingRegistration(endpoint, networkId, token, null);
        if (registration == null) {
            RadarDiagnostics.log("registration_removal_rejected", networkId, endpoint, null, serverTick,
                    "reason=registration_token_mismatch");
            return false;
        }
        endpointIndex.remove(endpoint);
        removeNetworkEndpoint(registration.networkId, endpoint);
        Set<NetworkId> changed = new HashSet<>();
        removeRegistrationData(endpoint, registration, changed);
        markChanged(changed);
        RadarDiagnostics.log(registration.role == EndpointRole.RADAR ? "radar_unregistered" : "consumer_unregistered",
                networkId, registration.role == EndpointRole.RADAR ? endpoint : null, null, serverTick,
                () -> "endpoint=" + endpoint + " token=" + token.value());
        return true;
    }

    /**
     * Версия видимого состояния сети для этой регистрации; {@code -1}, если регистрация
     * неактуальна. Дешёвая проверка: потребитель перечитывает цели, только когда она изменилась.
     */
    public long contentVersion(EndpointKey consumer, NetworkId networkId, RegistrationToken token) {
        checkActive();
        Registration registration = matchingRegistration(consumer, networkId, token, null);
        if (registration == null || !registration.role.canQueryNetwork()) return -1L;
        NetworkRuntime network = networks.get(networkId);
        return network == null ? 0L : network.contentVersion;
    }

    public <T> TargetSnapshot<T> queryTargets(EndpointKey consumer, NetworkId networkId,
                                              RegistrationToken token, TargetProjection<T> projection) {
        checkActive();
        Objects.requireNonNull(projection, "projection");
        Registration registration = queryRegistration(consumer, networkId, token, "query_targets");
        if (registration == null) return TargetSnapshot.empty();
        return RadarNetworkQueries.queryTargets(consumer, registration, projection, serverTick,
                endpointIndex, networks);
    }

    public TargetSnapshot<TargetRef> queryTargetRefs(EndpointKey consumer, NetworkId networkId,
                                                      RegistrationToken token) {
        checkActive();
        Registration registration = queryRegistration(consumer, networkId, token, "query_target_refs");
        if (registration == null) return TargetSnapshot.empty();
        return RadarNetworkQueries.queryTargetRefs(consumer, registration, serverTick,
                endpointIndex, networks);
    }

    public <T> TargetSnapshot<T> queryTargets(EndpointKey consumer, NetworkId networkId,
                                             RegistrationToken token, TargetCategory category,
                                             TargetProjection<T> projection) {
        checkActive();
        Objects.requireNonNull(category, "category");
        Objects.requireNonNull(projection, "projection");
        Registration registration = queryRegistration(consumer, networkId, token, "query_category_targets");
        if (registration == null) return TargetSnapshot.empty();
        return RadarNetworkQueries.queryTargets(consumer, registration, category, projection, serverTick,
                endpointIndex, networks);
    }

    public TargetSnapshot<TargetRef> queryTargetRefs(EndpointKey consumer, NetworkId networkId,
                                                    RegistrationToken token, TargetCategory category) {
        checkActive();
        Objects.requireNonNull(category, "category");
        Registration registration = queryRegistration(consumer, networkId, token, "query_category_target_refs");
        if (registration == null) return TargetSnapshot.empty();
        return RadarNetworkQueries.queryTargetRefs(consumer, registration, category, serverTick, endpointIndex, networks);
    }

    public <T> TargetSnapshot<T> queryTargetDetails(EndpointKey consumer, NetworkId networkId,
                                                    RegistrationToken token, Collection<TargetRef> targets,
                                                    TargetProjection<T> projection) {
        checkActive();
        Objects.requireNonNull(targets, "targets");
        Objects.requireNonNull(projection, "projection");
        Registration registration = queryRegistration(consumer, networkId, token, "query_target_details");
        if (registration == null) return TargetSnapshot.empty();
        return RadarNetworkQueries.queryTargetDetails(consumer, registration, targets, projection, serverTick,
                endpointIndex, networks);
    }

    public TargetSources sourcesForTarget(EndpointKey consumer, NetworkId networkId,
                                         RegistrationToken token, TargetRef target) {
        checkActive();
        Registration registration = queryRegistration(consumer, networkId, token, "sources_for_target");
        if (registration == null) return new TargetSources(target, 0, List.of(), Optional.empty());
        return RadarNetworkQueries.sourcesForTarget(consumer, registration, target, serverTick,
                endpointIndex, networks);
    }

    public Optional<TargetRef> selectedTarget(EndpointKey consumer, NetworkId networkId,
                                               RegistrationToken token) {
        checkActive();
        Registration registration = queryRegistration(consumer, networkId, token, "selected_target");
        if (registration == null) return Optional.empty();
        return RadarNetworkQueries.selectedTarget(consumer, registration, serverTick, networks);
    }

    public boolean selectTarget(EndpointKey monitor, NetworkId networkId,
                                RegistrationToken token, TargetRef target) {
        checkActive();
        Registration registration = matchingRegistration(monitor, networkId, token, EndpointRole.MONITOR);
        if (registration == null) return false;
        NetworkRuntime network = networks.get(networkId);
        if (target != null) {
            if (!target.dimension().equals(monitor.dimension()) || network == null) return false;
            List<AccessibleRadar> radars = RadarNetworkQueries.accessibleRadars(monitor, registration, network, endpointIndex);
            if (!(network.ownStructures.containsKey(target) && RadarNetworkQueries.ownAccess(network, target, endpointIndex))
                    && !RadarNetworkQueries.hasVisibleAccessibleMeasurement(radars, network.targets.get(target), serverTick)) return false;
            if (!RadarNetworkQueries.isTargetVisible(monitor, registration, target, endpointIndex, networks)) return false;
        }
        if (network == null) return target == null;
        if (Objects.equals(network.selectedTarget, target)) return true;
        network.selectedTarget = target;
        markChanged(Set.of(networkId));
        return true;
    }

    public boolean isCurrentConsumerRegistration(EndpointKey consumer, NetworkId networkId,
                                                 RegistrationToken token) {
        checkActive();
        Registration registration = endpointIndex.get(consumer);
        return registration != null && registration.role.canQueryNetwork()
                && registration.networkId.equals(networkId) && registration.token.equals(token);
    }

    boolean isClosed() { return closed; }

    // ---------------------------------------------------------------------------------------
    // Тик: окна сетей и посещения источников
    // ---------------------------------------------------------------------------------------

    private void beginServerTick() {
        checkActive();
        serverTick = Math.incrementExact(serverTick);
        RadarServerConfig.Snapshot parameters = RadarServerConfig.snapshot();
        Set<NetworkId> changed = new HashSet<>();
        PhaseEntityCache entityCache = new PhaseEntityCache();
        StructureGeometryPhase geometry = new StructureGeometryPhase(this::loadStructureGeometry);
        try {
            for (NetworkRuntime network : networks.values()) {
                if (network.kind != NetworkKind.SIMPLE_RADAR) refreshOwnStructures(network, changed, geometry);
                // Прогреваем живую геометрию каждый тик для наведения после завершения Pre.
                // Это не публикует новое радарное измерение между четырёхтиковыми шагами.
                if (network.kind != NetworkKind.SIMPLE_RADAR) {
                    for (TargetRef known : network.movingStructures) geometry.get(known);
                }
                if (network.radars.isEmpty()) {
                    resetWindow(network);
                    continue;
                }
                long windowTicks = network.kind == NetworkKind.SIMPLE_RADAR
                        ? SIMPLE_RADAR_WINDOW_TICKS : parameters.sectorTicks();
                boolean boundary = advanceWindow(network, windowTicks);
                if (!network.windowStarted()) continue;
                if (boundary) {
                    // Общая граница задаёт публикацию; посещение источника может длиться несколько окон.
                    changed.add(network.id);
                    logBoundary(network, parameters);
                }
                ObservationWindowSchedule.NetworkWindow window = new ObservationWindowSchedule.NetworkWindow(
                        network.slotSerial, network.windowStartTick, network.windowEndTick);
                for (Map.Entry<EndpointKey, RadarState> radarEntry : network.radars.entrySet()) {
                    EndpointKey endpoint = radarEntry.getKey();
                    RadarState state = radarEntry.getValue();
                    try {
                        processRadar(network, endpoint, state, parameters, boundary, window, entityCache, changed);
                    } catch (RuntimeException exception) {
                        endVisit(network, endpoint, state, changed);
                        becomeIdle(state);
                        RadarDiagnostics.logException("observation_source_failed", network.id, endpoint,
                                network.slotSerial, serverTick, "active_rights=revoked other_sources=continue",
                                exception);
                    }
                }
            }
        } finally {
            entityCache.clear();
        }
        markChanged(changed);
    }

    private void refreshOwnStructures(NetworkRuntime network, Set<NetworkId> changed, StructureGeometryPhase geometry) {
        if (OwnStructureUpdater.refresh(network, endpointIndex, serverTick, geometry::get)) changed.add(network.id);
    }

    private Optional<StructureBody> loadStructureGeometry(TargetRef target) {
        ServerLevel level = server.getLevel(target.dimension());
        return level == null ? Optional.empty() : RadarSpatial.backend().structure(level, target.id());
    }

    /**
     * Продвигает окно сети. Первое окно выравнивается по сдвигу из NetworkId, следующие
     * начинаются ровно на границе предыдущего. Новый D ждёт общей границы групп источников,
     * чтобы reload не менял длительность посреди многоконного посещения.
     *
     * @return true, если в этот тик началось новое окно
     */
    private boolean advanceWindow(NetworkRuntime network, long durationTicks) {
        if (!network.windowStarted()) {
            long offset = Math.floorMod(network.id.hashCode(), durationTicks);
            if (Math.floorMod(serverTick - offset, durationTicks) != 0) return false;
            network.slotSerial = 0;
        } else if (serverTick < network.windowEndTick) {
            return false;
        } else {
            network.slotSerial = Math.incrementExact(network.slotSerial);
            long previousDuration = network.windowEndTick - network.windowStartTick;
            if (durationTicks != previousDuration) {
                for (RadarState state : network.radars.values()) {
                    if (state.plan != null && network.slotSerial % state.networkWindowMultiple != 0) {
                        durationTicks = previousDuration;
                        break;
                    }
                }
            }
        }
        network.windowStartTick = serverTick;
        network.windowEndTick = Math.addExact(serverTick, durationTicks);
        return true;
    }

    /** Сеть без радаров теряет окно; следующий радар начнёт его с выравнивания заново. */
    private static void resetWindow(NetworkRuntime network) {
        network.slotSerial = -1;
        network.windowStartTick = -1;
        network.windowEndTick = -1;
    }

    /**
     * Один тик одного источника. Готовность общая для физического источника, а поиск, начальный
     * набор UUID, фаза и ошибки изолированы по каждой активной геометрической зоне.
     */
    private void processRadar(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                              RadarServerConfig.Snapshot parameters, boolean boundary,
                              ObservationWindowSchedule.NetworkWindow networkWindow,
                              PhaseEntityCache cache, Set<NetworkId> changed) {
        if (state.participatesFromSlot > network.slotSerial) return;
        // Параметры и геометрия закреплены на всю группу, даже когда внутри неё проходит
        // ещё одна базовая граница сети. У нового/неготового источника план проверяется заново.
        boolean planBoundary = boundary && (state.plan == null
                || network.slotSerial % state.networkWindowMultiple == 0);
        if (planBoundary && !refreshPlan(network, endpoint, state, parameters, changed)) return;
        if (state.plan == null) return;
        if (!planBoundary && endpoint instanceof EndpointKey.Moving) {
            RadarObservationPlan previous = state.plan;
            Optional<RadarObservationPlan> positioned = state.source.refreshPlacement(previous);
            if (positioned.isEmpty()) {
                endVisit(network, endpoint, state, changed);
                return;
            }
            state.plan = positioned.orElseThrow();
            if (!state.plan.profile().equals(previous.profile())) changed.add(network.id);
        }

        ObservationWindowSchedule.ObservationWindow window = scheduledWindow(network, endpoint, state,
                networkWindow, changed);
        if (window == null) return;

        boolean newVisit = state.visitWindow == null
                || !state.visitWindow.sameWindow(window, state.plan.geometryRevision());
        if (newVisit) {
            endVisit(network, endpoint, state, changed);
            state.visitWindow = new VisitWindow(window.activeSectorIndices(), window.startTick(),
                    window.endTick(), window.fadeDurationTicks(), state.plan.geometryRevision());
            for (int sectorIndex : window.activeSectorIndices()) {
                ZoneVisit zone = new ZoneVisit(sectorIndex, state.visitWindow);
                zone.phase = VisitPhase.SKIPPED;
                state.zoneVisits.put(sectorIndex, zone);
            }
            if (window.startTick() != serverTick) {
                // Поиск разрешён только в первый тик посещения; опоздавший источник ждёт.
                for (ZoneVisit zone : state.zoneVisits.values()) zone.metrics.outcome = "window_start_missed";
                RadarDiagnostics.log("observation_window_skipped", network.id, endpoint, network.slotSerial,
                        serverTick, () -> "reason=window_start_missed startTick=" + window.startTick()
                                + " sectors=" + window.activeSectorIndices());
                return;
            }
        } else if (!state.observing()) {
            // Посещение уже пропущено: повторный поиск в том же окне запрещён.
            return;
        }

        if (!isReady(network, endpoint, state)) {
            if (state.observing()) {
                RadarDiagnostics.log("observation_revoked", network.id, endpoint, network.slotSerial,
                        serverTick, "reason=source_not_ready");
            }
            for (ZoneVisit zone : state.zoneVisits.values()) zone.metrics.outcome = "source_not_ready";
            endVisit(network, endpoint, state, changed);
            return;
        }

        if (newVisit) {
            for (int sectorIndex : window.activeSectorIndices()) {
                ZoneVisit zone = state.zoneVisits.get(sectorIndex);
                zone.phase = VisitPhase.OBSERVING;
                changed.add(network.id);
                try {
                    searchSector(network, endpoint, state, zone, cache, changed);
                } catch (RuntimeException exception) {
                    zone.metrics.outcome = "search_exception";
                    endZoneVisit(network, endpoint, state, zone, changed);
                    RadarDiagnostics.logException("observation_search_failed", network.id, endpoint,
                            network.slotSerial, serverTick, "sector=" + sectorIndex
                                    + " retry=next_visit active_rights=revoked other_zones=continue", exception);
                }
            }
        }
        // Этот пропуск ограничивает только чтение известных целей. Расписание, готовность
        // и отзыв прав выше проверяются каждый тик; поиск в начале посещения не задерживается.
        if (!RadarRefreshSchedule.knownTargetsDue(serverTick, network.id, newVisit)) return;
        for (int sectorIndex : window.activeSectorIndices()) {
            ZoneVisit zone = state.zoneVisits.get(sectorIndex);
            if (zone == null || !zone.observing()) continue;
            try {
                trackKnownTargets(network, endpoint, state, zone, cache, changed);
            } catch (RuntimeException exception) {
                zone.metrics.outcome = "known_target_check_failed";
                endZoneVisit(network, endpoint, state, zone, changed);
                RadarDiagnostics.logException("known_zone_check_failed", network.id, endpoint,
                        network.slotSerial, serverTick, "sector=" + sectorIndex
                                + " active_rights=revoked other_zones=continue", exception);
            }
        }
    }

    /**
     * На границе окна пересобирает план источника.
     *
     * <p><b>Память без плана.</b> Пустой план означает любую неготовность: апертуру разобрали,
     * контроллер повернули или блок временно не готов. Различать эти причины ядро не берётся,
     * поэтому политика одна: источник перестаёт наблюдать, текущие цели замораживаются, а
     * память живёт до конца своего затухания и снимается на первой границе после него.
     * Так временная неготовность не стирает картину мгновенно, затухание не обрывается раньше
     * срока, и бессрочной памяти у выключенного радара тоже нет. Исключение при сборке плана
     * памяти не трогает: это сбой, а не выключение.</p>
     *
     * @return true, если план есть и обработку тика нужно продолжить
     */
    private boolean refreshPlan(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                RadarServerConfig.Snapshot parameters, Set<NetworkId> changed) {
        Optional<RadarObservationPlan> prepared;
        int networkWindowMultiple = 1;
        try {
            prepared = state.source.createObservationPlan(parameters);
            if (prepared.isPresent()) {
                networkWindowMultiple = prepared.orElseThrow().schedule().networkWindowMultiple();
                if (networkWindowMultiple <= 0) {
                    throw new IllegalArgumentException("Source network window multiple must be positive");
                }
            }
        } catch (RuntimeException exception) {
            endVisit(network, endpoint, state, changed);
            becomeIdle(state);
            RadarDiagnostics.logException("observation_plan_failed", network.id, endpoint,
                    network.slotSerial, serverTick, "retry=next_network_boundary", exception);
            return false;
        }
        if (prepared.isEmpty()) {
            boolean hadPlan = state.plan != null;
            endVisit(network, endpoint, state, changed);
            becomeIdle(state);
            int forgotten = forgetFadedConfirmations(network, endpoint, state, changed);
            if (hadPlan || forgotten > 0) {
                RadarDiagnostics.log("observation_plan_unavailable", network.id, endpoint, network.slotSerial,
                        serverTick, () -> "action=keep_until_faded forgotten=" + forgotten
                                + " remaining=" + state.detections.size());
            }
            return false;
        }
        state.plan = prepared.orElseThrow();
        state.networkWindowMultiple = networkWindowMultiple;
        return true;
    }

    /** Окно источника на этот тик; {@code null} — пауза или ошибка расписания (посещение закрыто). */
    private ObservationWindowSchedule.ObservationWindow scheduledWindow(
            NetworkRuntime network, EndpointKey endpoint, RadarState state,
            ObservationWindowSchedule.NetworkWindow networkWindow, Set<NetworkId> changed) {
        try {
            Optional<ObservationWindowSchedule.ObservationWindow> next =
                    state.plan.schedule().windowAt(serverTick, networkWindow);
            if (next.isEmpty()) {
                endVisit(network, endpoint, state, changed);
                state.visitWindow = null;
                return null;
            }
            ObservationWindowSchedule.ObservationWindow window = next.orElseThrow();
            if (!state.plan.dimension().equals(endpoint.dimension().location())
                    || window.activeSectorIndices().stream()
                            .anyMatch(index -> index >= state.plan.sectors().size())
                    || window.startTick() > serverTick || window.endTick() <= serverTick) {
                throw new IllegalStateException("Source schedule returned a window invalid for this tick");
            }
            return window;
        } catch (RuntimeException exception) {
            endVisit(network, endpoint, state, changed);
            state.visitWindow = null;
            RadarDiagnostics.logException("observation_schedule_failed", network.id, endpoint,
                    network.slotSerial, serverTick, "active_rights=revoked retry=next_schedule_window", exception);
            return null;
        }
    }

    private boolean isReady(NetworkRuntime network, EndpointKey endpoint, RadarState state) {
        try {
            return state.source.isReadyForObservation(state.plan);
        } catch (RuntimeException exception) {
            RadarDiagnostics.logException("observation_readiness_failed", network.id, endpoint,
                    network.slotSerial, serverTick, "active_rights=revoked", exception);
            return false;
        }
    }

    /** Один запрос на входе в зону; ошибка не становится отрицательным результатом поиска. */
    private void searchSector(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                              ZoneVisit zone,
                              PhaseEntityCache cache, Set<NetworkId> changed) {
        RadarObservationPlan.Sector sector = state.plan.sectors().get(zone.sectorIndex);
        if (sector.area().isEmpty()) {
            zone.metrics.outcome = "empty_geometry";
            applySuccessfulSearch(network, endpoint, state, zone, Set.of(), changed);
            return;
        }
        ServerLevel level = server.getLevel(endpoint.dimension());
        if (level == null) {
            // Посещение остаётся OBSERVING с пустым набором: это не отрицательный поиск.
            zone.metrics.outcome = "dimension_unloaded";
            RadarDiagnostics.log("observation_search_unavailable", network.id, endpoint, network.slotSerial,
                    serverTick, "reason=dimension_unloaded sector=" + zone.sectorIndex);
            return;
        }
        long searchStarted = System.nanoTime();
        zone.metrics.spatialQueries++;
        EntityRadarScanner.EntitySearchResult result = SCANNER.scanEntities(
                level, sector.area(), state.plan.eligibility());
        zone.metrics.searchDurationNanos += System.nanoTime() - searchStarted;
        zone.metrics.outcome = "search_succeeded";
        zone.metrics.candidates += result.candidateCount();
        zone.metrics.acceptedHitboxes += result.acceptedHitboxCount();
        zone.metrics.foundTargets += result.entities().size();
        for (Map.Entry<TargetRef, Entity> found : result.entities().entrySet()) {
            cache.remember(found.getKey(), found.getValue());
        }
        Set<TargetRef> found = new HashSet<>(result.entities().keySet());
        if (network.kind == NetworkKind.SIMPLE_RADAR) {
            for (var contact : RadarSpatial.backend().structureContacts(level)) {
                if (!(endpoint instanceof EndpointKey.Moving moving && moving.structureId().equals(contact.target().id()))
                        && contact.intersects(sector.area())) found.add(contact.target());
            }
        } else {
            for (var body : RadarSpatial.backend().structures(level)) {
                if (body.intersects(sector.area())) found.add(body.target());
            }
        }
        applySuccessfulSearch(network, endpoint, state, zone, found, changed);
    }

    /**
     * Записывает найденные цели в начальный набор и считает промахи. Промах получает только
     * подтверждение того же геометрического сектора. Источник может ограничить темп учёта
     * промахов независимо от частоты поиска; на {@code forgetAfterMisses}-м оно снимается.
     */
    private void applySuccessfulSearch(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                       ZoneVisit zone,
                                       Set<TargetRef> found, Set<NetworkId> changed) {
        int sectorIndex = zone.sectorIndex;
        long missInterval = state.plan.schedule().confirmationMissIntervalTicks(
                new ObservationWindowSchedule.ObservationWindow(zone.window.activeSectorIndices(),
                        zone.window.startTick(), zone.window.endTick(), zone.window.fadeDurationTicks()));
        if (missInterval < 0) throw new IllegalArgumentException("Confirmation miss interval must be non-negative");
        zone.targets.clear();
        for (TargetRef target : found) {
            if (!target.dimension().equals(endpoint.dimension())) continue;
            SourceLink link = state.detections.computeIfAbsent(target, ignored -> {
                TargetEntry entry = network.getOrCreateTarget(target);
                SourceLink created = new SourceLink();
                entry.sources.put(endpoint, created);
                changed.add(network.id);
                return created;
            });
            SectorConfirmation confirmation = link.sectors.computeIfAbsent(sectorIndex, ignored -> {
                changed.add(network.id);
                return new SectorConfirmation();
            });
            confirmation.missedVisits = 0;
            confirmation.nextMissTick = Math.addExact(serverTick, missInterval);
            confirmation.lastSuccessfulVisitTick = serverTick;
            zone.targets.add(target);
        }
        List<TargetRef> forgotten = new ArrayList<>();
        for (Map.Entry<TargetRef, SourceLink> detection : state.detections.entrySet()) {
            SectorConfirmation confirmation = detection.getValue().sectors.get(sectorIndex);
            if (confirmation == null || found.contains(detection.getKey())) continue;
            if (serverTick < confirmation.nextMissTick) continue;
            confirmation.nextMissTick = Math.addExact(serverTick, missInterval);
            confirmation.missedVisits++;
            if (confirmation.missedVisits >= network.policy.forgetAfterMisses()) {
                forgotten.add(detection.getKey());
            }
        }
        for (TargetRef target : forgotten) {
            removeSectorConfirmation(network, endpoint, state, target, sectorIndex, changed);
            RadarDiagnostics.log("sector_confirmation_forgotten", network.id, endpoint, network.slotSerial,
                    serverTick, () -> "target=" + target + " sector=" + sectorIndex + " reason=miss_limit");
        }
    }

    /**
     * Обновляет измерения начального набора на шаге сети (либо сразу после поиска). Цель вне
     * сектора замораживается на этом шаге, вернувшаяся до конца окна снова наблюдается без
     * нового поиска. Версия сети меняется только при видимом
     * изменении (положение, тип, переход наблюдение/память), а не каждый тик неподвижной цели.
     */
    private void trackKnownTargets(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                   ZoneVisit zone,
                                   PhaseEntityCache cache, Set<NetworkId> changed) {
        int sectorIndex = zone.sectorIndex;
        RadarObservationPlan.Sector sector = state.plan.sectors().get(sectorIndex);
        if (sector.area().isEmpty()) return;
        long startedAt = System.nanoTime();
        long lookupsBefore = cache.uuidLookups;
        long hitsBefore = cache.cacheHits;
        for (TargetRef target : zone.targets) {
            zone.metrics.knownChecks++;
            SourceLink link = state.detections.get(target);
            SectorConfirmation confirmation = link == null ? null : link.sectors.get(sectorIndex);
            if (confirmation == null) continue;
            try {
                trackKnownTarget(network, endpoint, state, target, confirmation, sector, zone, cache, changed);
            } catch (RuntimeException exception) {
                freezeConfirmation(confirmation, zone.window.fadeDurationTicks(), changed, network.id);
                RadarDiagnostics.logException("known_target_check_failed", network.id, endpoint,
                        network.slotSerial, serverTick, "target=" + target + " sector=" + sectorIndex, exception);
            }
        }
        zone.metrics.uuidLookups += cache.uuidLookups - lookupsBefore;
        zone.metrics.cacheHits += cache.cacheHits - hitsBefore;
        zone.metrics.checkDurationNanos += System.nanoTime() - startedAt;
    }

    /** Один известный таргет на шаге сети; ошибка обрабатывается вызывающим циклом. */
    private void trackKnownTarget(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                  TargetRef target, SectorConfirmation confirmation,
                                  RadarObservationPlan.Sector sector, ZoneVisit zone,
                                  PhaseEntityCache cache, Set<NetworkId> changed) {
        if (target.sourceKind() == TargetRef.SourceKind.MOVING_STRUCTURE) {
            trackMovingStructure(network, endpoint, state, target, confirmation, sector, zone, changed);
            return;
        }
        Entity entity = cache.resolve(target);
        if (entity == null || !EntityRadarScanner.anyHitboxInside(entity, sector.area())) {
            freezeConfirmation(confirmation, zone.window.fadeDurationTicks(), changed, network.id);
            return;
        }
        boolean anonymous = network.kind == NetworkKind.SIMPLE_RADAR;
        Vec3 position = RadarSpatial.worldPosition(entity);
        LiveResult next = anonymous
                ? LiveResult.observedPoint(serverTick, position)
                : LiveResult.observed(serverTick, position, entity.getType());
        Set<TargetCategory> categories = anonymous
                ? Set.of()
                : EntityTargetCategories.classify(entity.getClass(), entity.getType().getCategory());
        if (state.publishMeasurement(target, confirmation, next, categories)) changed.add(network.id);
        confirmation.lastSuccessfulVisitTick = serverTick;
    }

    /** Движущаяся структура Sable: контакт для простого радара или тело с точкой сканирования. */
    private void trackMovingStructure(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                      TargetRef target, SectorConfirmation confirmation,
                                      RadarObservationPlan.Sector sector, ZoneVisit zone,
                                      Set<NetworkId> changed) {
        ServerLevel level = server.getLevel(target.dimension());
        if (network.kind == NetworkKind.SIMPLE_RADAR) {
            trackSimpleRadarContact(network, endpoint, state, target, confirmation, sector, zone, level, changed);
            return;
        }
        Optional<StructureBody> body = level == null
                ? Optional.empty()
                : RadarSpatial.backend().structure(level, target.id());
        Optional<Vec3> scanPoint = body.flatMap(value -> value.scanPoint(sector.area()));
        if (scanPoint.isEmpty()) {
            freezeConfirmation(confirmation, zone.window.fadeDurationTicks(), changed, network.id);
            return;
        }
        Vec3 point = scanPoint.get();
        ScanAnchor anchor = new ScanAnchor(endpoint, new RadarVisualGeometry.Point(point.x, point.z));
        LiveResult next = LiveResult.observedStructure(serverTick, body.orElseThrow(), anchor);
        if (state.publishMeasurement(target, confirmation, next, Set.of(TargetCategory.MOVING_STRUCTURE))) {
            changed.add(network.id);
        }
        confirmation.lastSuccessfulVisitTick = serverTick;
    }

    private void trackSimpleRadarContact(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                         TargetRef target, SectorConfirmation confirmation,
                                         RadarObservationPlan.Sector sector, ZoneVisit zone,
                                         ServerLevel level, Set<NetworkId> changed) {
        Optional<StructureContact> maybeContact = level == null
                ? Optional.empty()
                : RadarSpatial.backend().structureContact(level, target.id());
        if (maybeContact.isEmpty()) {
            freezeConfirmation(confirmation, zone.window.fadeDurationTicks(), changed, network.id);
            return;
        }
        StructureContact contact = maybeContact.get();
        boolean ownContact = endpoint instanceof EndpointKey.Moving moving
                && moving.structureId().equals(target.id());
        if (!contact.intersects(sector.area()) || ownContact) {
            freezeConfirmation(confirmation, zone.window.fadeDurationTicks(), changed, network.id);
            return;
        }
        LiveResult next = LiveResult.observedPoint(serverTick, contact.bounds().getCenter(),
                contact.anchor(endpoint, sector.area()));
        if (state.publishMeasurement(target, confirmation, next, Set.of())) changed.add(network.id);
        confirmation.lastSuccessfulVisitTick = serverTick;
    }

    /** Закрывает все активные зоны источника независимо друг от друга. */
    private void endVisit(NetworkRuntime network, EndpointKey endpoint, RadarState state, Set<NetworkId> changed) {
        for (ZoneVisit zone : state.zoneVisits.values()) {
            endZoneVisit(network, endpoint, state, zone, changed);
        }
        state.zoneVisits.clear();
    }

    /** Ошибка или конец окна отзывает только эту зону и сохраняет её собственное затухание. */
    private void endZoneVisit(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                              ZoneVisit zone, Set<NetworkId> changed) {
        if (!zone.observing()) return;
        logVisitSummary(network, endpoint, zone, state.plan);
        for (TargetRef target : zone.targets) {
            SourceLink link = state.detections.get(target);
            SectorConfirmation confirmation = link == null ? null : link.sectors.get(zone.sectorIndex);
            if (confirmation != null) {
                freezeConfirmation(confirmation, zone.window.fadeDurationTicks(), changed, network.id);
            }
        }
        zone.targets.clear();
        zone.phase = VisitPhase.SKIPPED;
        // Эта зона пропадает с монитора; остальные зоны источника могут продолжить работу.
        changed.add(network.id);
    }

    private static void becomeIdle(RadarState state) {
        state.plan = null;
        state.networkWindowMultiple = 1;
        state.visitWindow = null;
        state.zoneVisits.clear();
    }

    private void freezeConfirmation(SectorConfirmation confirmation, long fadeTicks,
                                    Set<NetworkId> changed, NetworkId networkId) {
        LiveResult current = confirmation.measurement;
        if (current == null || !current.observing()) return;
        confirmation.measurement = current.frozen(serverTick, fadeTicks);
        changed.add(networkId);
    }

    private void removeSectorConfirmation(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                          TargetRef target, int sectorIndex, Set<NetworkId> changed) {
        SourceLink link = state.detections.get(target);
        if (!state.removeConfirmation(target, sectorIndex)) return;
        changed.add(network.id);
        if (!link.sectors.isEmpty()) return;
        state.detections.remove(target);
        network.removeTargetSource(endpoint, target, link);
    }

    /**
     * Снимает подтверждения, у которых закончилось затухание (или которые так и не получили
     * измерения). Наблюдаемых здесь нет: источник без плана уже заморозил свой набор.
     */
    private int forgetFadedConfirmations(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                         Set<NetworkId> changed) {
        int forgotten = 0;
        Iterator<Map.Entry<TargetRef, SourceLink>> detections = state.detections.entrySet().iterator();
        while (detections.hasNext()) {
            Map.Entry<TargetRef, SourceLink> detection = detections.next();
            SourceLink link = detection.getValue();
            forgotten += state.forgetFadedConfirmations(detection.getKey(), serverTick);
            if (link.sectors.isEmpty()) {
                detections.remove();
                network.removeTargetSource(endpoint, detection.getKey(), link);
            }
        }
        if (forgotten > 0) changed.add(network.id);
        return forgotten;
    }

    /** Снимает все подтверждения источника с обеих сторон индекса. */
    private int forgetAllConfirmations(NetworkRuntime network, EndpointKey endpoint, RadarState state,
                                       Set<NetworkId> changed) {
        int count = state.detections.size();
        for (Map.Entry<TargetRef, SourceLink> detection : state.detections.entrySet()) {
            network.removeTargetSource(endpoint, detection.getKey(), detection.getValue());
        }
        state.detections.clear();
        state.categories.clear();
        if (count > 0) changed.add(network.id);
        return count;
    }

    // ---------------------------------------------------------------------------------------
    // Регистрации и версии
    // ---------------------------------------------------------------------------------------

    private void ensureCompatiblePolicy(EndpointKey endpoint, NetworkId networkId, NetworkPolicy policy) {
        NetworkRuntime network = networks.get(networkId);
        if (network != null && network.policy != null && !network.policy.equals(policy)) {
            throw new IllegalArgumentException("Radar policy conflict for network " + networkId
                    + ": active=" + network.policy + " requested=" + policy + " endpoint=" + endpoint);
        }
    }

    private void removePreviousRegistration(EndpointKey endpoint, Set<NetworkId> changedNetworks) {
        Registration previous = endpointIndex.remove(endpoint);
        if (previous == null) return;
        removeNetworkEndpoint(previous.networkId, endpoint);
        removeRegistrationData(endpoint, previous, changedNetworks);
    }

    private void removeRegistrationData(EndpointKey endpoint, Registration registration,
                                        Set<NetworkId> changedNetworks) {
        NetworkRuntime network = networks.get(registration.networkId);
        if (network != null && registration.role == EndpointRole.RADAR) {
            RadarState state = network.radars.remove(endpoint);
            if (state != null) {
                for (ZoneVisit zone : state.zoneVisits.values()) {
                    if (zone.observing()) logVisitSummary(network, endpoint, zone, state.plan);
                }
                forgetAllConfirmations(network, endpoint, state, changedNetworks);
                changedNetworks.add(network.id);
            }
        }
        if (network != null && registration.role == EndpointRole.DOCK) {
            if (endpoint.equals(network.dockEndpoint)) network.dockEndpoint = null;
            network.dockPolicy = LogicDockBindings.forServer(server).policy(registration.networkId);
        }
        // Потребители тоже меняют доступность, поэтому сеть получает новую версию в любом случае.
        changedNetworks.add(registration.networkId);
        removeNetworkIfUnused(registration.networkId, network);
    }

    private void addNetworkEndpoint(NetworkId networkId, EndpointKey endpoint) {
        endpointsByNetwork.computeIfAbsent(networkId, ignored -> new HashSet<>()).add(endpoint);
    }

    private void removeNetworkEndpoint(NetworkId networkId, EndpointKey endpoint) {
        Set<EndpointKey> endpoints = endpointsByNetwork.get(networkId);
        if (endpoints == null) return;
        endpoints.remove(endpoint);
        if (endpoints.isEmpty()) endpointsByNetwork.remove(networkId);
    }

    private void removeNetworkIfUnused(NetworkId id, NetworkRuntime network) {
        if (network != null && !endpointsByNetwork.containsKey(id)) networks.remove(id, network);
    }

    /** Назначает изменённым сетям новый номер из общей монотонной последовательности. */
    private void markChanged(Set<NetworkId> changedNetworks) {
        for (NetworkId id : changedNetworks) {
            NetworkRuntime network = networks.get(id);
            if (network != null) network.contentVersion = ++versionSequence;
        }
    }

    private Registration matchingRegistration(EndpointKey endpoint, NetworkId networkId,
                                               RegistrationToken token, EndpointRole role) {
        Registration registration = endpointIndex.get(endpoint);
        if (registration == null || !registration.networkId.equals(networkId) || !registration.token.equals(token)
                || role != null && registration.role != role) return null;
        return registration;
    }

    private Registration queryRegistration(EndpointKey endpoint, NetworkId networkId,
                                            RegistrationToken token, String operation) {
        Registration registration = matchingRegistration(endpoint, networkId, token, null);
        if (registration == null || !registration.role.canQueryNetwork()) {
            if (RadarDiagnostics.queryDiagnosticsEnabled()) {
                RadarDiagnostics.log("consumer_access_rejected", networkId, endpoint, null, serverTick,
                        "operation=" + operation + " reason=registration_token_mismatch");
            }
            return null;
        }
        return registration;
    }

    // ---------------------------------------------------------------------------------------
    // Диагностика и жизненный цикл
    // ---------------------------------------------------------------------------------------

    private void logBoundary(NetworkRuntime network, RadarServerConfig.Snapshot parameters) {
        RadarDiagnostics.log("observation_network_boundary", network.id, null, network.slotSerial, serverTick,
                () -> "window=[" + network.windowStartTick + "," + network.windowEndTick + ")"
                        + " requestedTicks=" + parameters.sectorTicks()
                        + " effectiveTicks=" + (network.windowEndTick - network.windowStartTick)
                        + " configRevision=" + parameters.revision() + " sources=" + network.radars.size());
    }

    private void logVisitSummary(NetworkRuntime network, EndpointKey endpoint, ZoneVisit zone,
                                RadarObservationPlan plan) {
        RadarDiagnostics.log("observation_visit_summary", network.id, endpoint, network.slotSerial, serverTick, () -> {
            RadarNetworkState.VisitMetrics m = zone.metrics;
            return "sector=" + zone.sectorIndex
                    + " variant=" + (plan == null ? 0 : plan.sectorOrderVariant())
                    + " geometryRevision=" + (zone.window == null ? -1 : zone.window.geometryRevision())
                    + " outcome=" + m.outcome + " spatialQueries=" + m.spatialQueries
                    + " candidates=" + m.candidates + " acceptedHitboxes=" + m.acceptedHitboxes
                    + " found=" + m.foundTargets + " knownChecks=" + m.knownChecks
                    + " observing=" + zone.targets.size() + " uuidLookups=" + m.uuidLookups
                    + " cacheHits=" + m.cacheHits + " searchNanos=" + m.searchDurationNanos
                    + " checkNanos=" + m.checkDurationNanos;
        });
    }

    private void checkActive() {
        if (closed) throw new IllegalStateException("Radar network manager is closed");
        if (!server.isSameThread()) throw new IllegalStateException("Radar network access must run on server thread");
    }

    private void close() {
        if (closed) return;
        closed = true;
        endpointIndex.clear();
        endpointsByNetwork.clear();
        networks.clear();
    }

    /** Положительные и отрицательные UUID-разрешения действуют только внутри одного ServerTickEvent.Pre. */
    private final class PhaseEntityCache {
        private final Map<TargetRef, Optional<Entity>> entities = new HashMap<>();
        private long uuidLookups;
        private long cacheHits;

        void remember(TargetRef target, Entity entity) {
            entities.putIfAbsent(target, Optional.of(entity));
        }

        Entity resolve(TargetRef target) {
            Optional<Entity> cached = entities.get(target);
            if (cached != null) {
                cacheHits++;
                return cached.orElse(null);
            }
            uuidLookups++;
            Entity entity = null;
            if (target.sourceKind() == TargetRef.SourceKind.ENTITY) {
                ServerLevel level = server.getLevel(target.dimension());
                if (level != null) entity = level.getEntity(target.id());
            }
            entities.put(target, Optional.ofNullable(entity));
            return entity;
        }

        void clear() { entities.clear(); }
    }

    /** Текущее окно радара и успешные активные зоны для одного визуального профиля. */
    public record RadarVisualWindow(RadarVisualProfile profile,
                                    List<Integer> activeSectorIndices, long startTick, long endTick) {
        public RadarVisualWindow {
            Objects.requireNonNull(profile, "profile");
            activeSectorIndices = List.copyOf(activeSectorIndices);
            if (activeSectorIndices.isEmpty() || activeSectorIndices.size() > profile.sectorCount()
                    || activeSectorIndices.stream().anyMatch(index -> index < 0 || index >= profile.sectorCount())
                    || new HashSet<>(activeSectorIndices).size() != activeSectorIndices.size()
                    || startTick < 0 || endTick <= startTick) {
                throw new IllegalArgumentException("Invalid radar visual window");
            }
        }
    }
}
