package com.electroradar.cannon.controller;

import com.electroradar.cannon.ballistics.AimConstraints;
import com.electroradar.cannon.ballistics.FireSolution;
import com.electroradar.cannon.ballistics.TrajectoryTrace;
import com.electroradar.cannon.ballistics.Vector3;
import com.electroradar.cannon.diagnostics.CannonDiagnostics;
import com.electroradar.cannon.diagnostics.ShotPrediction;
import com.electroradar.cannon.mount.CannonKind;
import com.electroradar.cannon.mount.CannonMunition;
import com.electroradar.cannon.mount.MountedCannon;
import com.electroradar.config.RadarServerConfig;
import com.electroradar.radar.dock.LogicDockPolicy;
import com.electroradar.radar.network.ConsumerConnection;
import com.electroradar.radar.network.ConsumerConnectionLifecycle;
import com.electroradar.radar.network.LiveResult;
import com.electroradar.radar.network.NetworkId;
import com.electroradar.radar.network.NetworkLinkTarget;
import com.electroradar.radar.network.TargetAvailability;
import com.electroradar.radar.network.TargetCategory;
import com.electroradar.radar.network.TargetRef;
import com.electroradar.radar.network.TargetSources;
import com.electroradar.radar.spatial.RadarSpatial;
import com.electroradar.radar.spatial.StructureMeasurement;
import com.simibubi.create.api.equipment.goggles.IHaveGoggleInformation;
import com.simibubi.create.foundation.blockEntity.SmartBlockEntity;
import com.simibubi.create.foundation.blockEntity.behaviour.BlockEntityBehaviour;
import com.simibubi.create.foundation.blockEntity.behaviour.CenteredSideValueBoxTransform;
import com.simibubi.create.foundation.blockEntity.behaviour.scrollValue.ScrollOptionBehaviour;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.Set;
import java.util.function.Supplier;
import net.minecraft.ChatFormatting;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Контроллер наведения: наводит соседнюю установку CBC на цель, выбранную на мониторе сети, и
 * вызывает штатный fireShot CBC, когда ствол смотрит в рассчитанную точку.
 *
 * <p><b>Цикл тика.</b> Выбор цели берётся из сети; сеть же разрешает огонь, пока доступный радар
 * наблюдает цель или помнит её. Точное движение цели читается из мира и сглаживается
 * {@link TargetTrack}. Снаряд и геометрию выстрела даёт {@link MountedCannon}, попадание ищет ядро
 * решателя через {@link InterceptPlanner}, к углам решения установку ведёт {@link AimDrive}, а
 * готовность проверяется по фактическому направлению ствола CBC, а не по ожидаемым углам.</p>
 *
 * <p>Питания нет: скорость и ускорение привода и дистанции запрета огня задаёт серверный конфиг.</p>
 */
public final class TargetControllerBlockEntity extends SmartBlockEntity
        implements NetworkLinkTarget, IHaveGoggleInformation {
    private static final String NETWORK_ID_TAG = "electroradar_network_id";
    private static final String STATUS_TAG = "electroradar_fire_status";
    private static final String CANNON_KIND_TAG = "electroradar_cannon_kind";
    /** Допуск наведения ограничен снизу точностью привода и сверху разумным разбросом очереди. */
    private static final double MIN_AIM_TOLERANCE_DEGREES = 0.05D;
    private static final double MAX_AIM_TOLERANCE_DEGREES = 2.0D;

    private final TargetTrack track = new TargetTrack();
    private final AimDrive drive = new AimDrive();
    private final FireTrigger trigger = new FireTrigger();
    private final TrajectoryCheckCache trajectoryCheck = new TrajectoryCheckCache();
    private final InterceptPlanner planner = new InterceptPlanner();
    private final CannonDiagnostics diagnostics = new CannonDiagnostics();
    private CannonDiagnostics.Plan diagnosticPlan;

    private ScrollOptionBehaviour<TrajectoryMode> trajectoryMode;
    private CannonKind connectedKind;
    private NetworkId networkId;
    private final ConsumerConnectionLifecycle connection =
            new ConsumerConnectionLifecycle("target_controller_registration_failed");

    private final CannonMunitionCache munitionCache = new CannonMunitionCache();
    private final StatusSync statusSync = new StatusSync();
    private TargetRef hintTarget;
    private OptionalInt hintTick = OptionalInt.empty();
    private final AutoTargetSelector<AutoTargetCandidate> autoSelector = new AutoTargetSelector<>();

    private FireStatus status = FireStatus.NO_NETWORK;

    public TargetControllerBlockEntity(BlockPos pos, BlockState state) {
        super(TargetControllerContent.TARGET_CONTROLLER_ENTITY.get(), pos, state);
    }

    @Override
    public void addBehaviours(List<BlockEntityBehaviour> behaviours) {
        trajectoryMode = new ScrollOptionBehaviour<>(TrajectoryMode.class,
                Component.translatable("message.electroradar.target_controller.trajectory"), this,
                new CenteredSideValueBoxTransform(TargetControllerBlockEntity::isTrajectoryPanelFace));
        trajectoryMode.withCallback(value -> hintTick = OptionalInt.empty());
        trajectoryMode.onlyActiveWhen(() -> connectedKind != null && connectedKind.selectableTrajectory());
        behaviours.add(trajectoryMode);
    }

    /** Панель режима — на боковых гранях; лицевая занята установкой, задняя свободна для проводки. */
    private static boolean isTrajectoryPanelFace(BlockState state, Direction direction) {
        Direction facing = state.getValue(TargetControllerBlock.FACING);
        return direction == facing.getClockWise() || direction == facing.getCounterClockWise();
    }

    public FireStatus status() {
        return status;
    }

    void serverTick() {
        tick();
        if (!(level instanceof ServerLevel serverLevel)) return;
        Direction facing = getBlockState().getValue(TargetControllerBlock.FACING);
        // Одно чтение установки за тик: из него берутся и тип для панели, и орудие для наведения.
        MountedCannon cannon = MountedCannon.find(serverLevel, worldPosition.relative(facing)).orElse(null);
        CannonKind currentKind = cannon == null ? null : cannon.kind();
        if (currentKind != connectedKind) {
            connectedKind = currentKind;
            hintTick = OptionalInt.empty();
            munitionCache.invalidate();
            drive.stop();
            sendData();
        }
        Outcome outcome = evaluate(serverLevel, cannon);
        status = outcome.status();
        boolean next = outcome.kind() != null && trigger.update(outcome.kind(), outcome.ready(), outcome.held());
        if (outcome.kind() == null) trigger.reset();
        if (next && outcome.toFire() != null) {
            // Регистрация до вызова: EntityJoinLevelEvent вызывается синхронно внутри fireShot.
            CannonDiagnostics.armed(serverLevel, diagnosticPlan, true);
            if (outcome.toFire().tryFire(serverLevel)) munitionCache.invalidate();
        } else if (outcome.kind() == CannonKind.DROP_MORTAR) {
            CannonDiagnostics.armed(serverLevel, diagnosticPlan, false);
        }
        syncStatus(serverLevel.getGameTime());
    }

    private Outcome evaluate(ServerLevel level, MountedCannon cannon) {
        diagnosticPlan = null;
        connection.ensure(level, worldPosition, networkId);
        ConsumerConnection current = connection.current();
        if (current == null) {
            diagnostics.selection(level, worldPosition, null);
            autoSelector.reset();
            return idle(FireStatus.NO_NETWORK, null);
        }
        LogicDockPolicy policy = current.logicDockPolicy();
        Optional<TargetRef> manualSelection = current.selectedTarget();
        boolean manualVisible = manualSelection.map(current::isTargetVisible).orElse(false);
        if (!policy.enablesAutoTarget()) autoSelector.reset();

        FireStatus manualProblem = null;
        TargetRef selected = null;
        Optional<AimTarget> selectedAim = Optional.empty();
        boolean usingManual = false;
        if (manualSelection.isPresent()) {
            TargetRef manual = manualSelection.get();
            if (!manualVisible) {
                manualProblem = FireStatus.TARGET_UNSUPPORTED;
            } else {
                selectedAim = trackedTarget(level, manual);
                if (selectedAim.isEmpty()) {
                    manualProblem = manual.dimension().equals(level.dimension())
                            ? FireStatus.TARGET_LOST : FireStatus.TARGET_UNSUPPORTED;
                } else {
                    selected = manual;
                    usingManual = true;
                }
            }
        }
        if (selected == null && !policy.enablesAutoTarget()) {
            diagnostics.selection(level, worldPosition, manualSelection.orElse(null));
            return idle(manualProblem != null ? manualProblem
                    : manualSelection.isPresent() ? FireStatus.TARGET_UNSUPPORTED : FireStatus.NO_TARGET,
                    cannon == null ? null : cannon.kind());
        }
        if (cannon == null) {
            diagnostics.selection(level, worldPosition, selected);
            return idle(manualProblem != null ? manualProblem : FireStatus.NO_CANNON, null);
        }
        if (!cannon.controllable()) {
            diagnostics.selection(level, worldPosition, selected);
            return idle(FireStatus.CANNON_BUSY, cannon.kind());
        }
        CannonMunition reading = munition(level, cannon);
        if (selected == null) {
            if (reading.status() != CannonMunition.Status.READY) {
                diagnostics.selection(level, worldPosition, null);
                return idle(reading.status() == CannonMunition.Status.NO_AMMUNITION
                        ? FireStatus.NO_AMMUNITION : FireStatus.UNSUPPORTED_MUNITION, cannon.kind());
            }
            selected = selectAutoTarget(level, cannon, reading, current, policy);
            if (selected == null) {
                diagnostics.selection(level, worldPosition, null);
                return idle(manualProblem != null ? manualProblem : FireStatus.NO_TARGET, cannon.kind());
            }
            selectedAim = trackedTarget(level, selected);
            if (selectedAim.isEmpty()) {
                autoSelector.defer(selected, level.getGameTime(), AutoTargetSelector.BLOCKED_RETRY_TICKS);
                diagnostics.selection(level, worldPosition, null);
                return idle(manualProblem != null ? manualProblem : FireStatus.NO_TARGET, cannon.kind());
            }
        }
        final TargetRef target = selected;
        diagnostics.selection(level, worldPosition, target);

        Optional<AimTarget> entity = selectedAim;
        if (entity.isEmpty()) return idle(target.dimension().equals(level.dimension()) ? FireStatus.TARGET_LOST
                : FireStatus.TARGET_UNSUPPORTED, cannon.kind());

        if (reading.status() != CannonMunition.Status.READY) {
            return idle(reading.status() == CannonMunition.Status.NO_AMMUNITION
                    ? FireStatus.NO_AMMUNITION : FireStatus.UNSUPPORTED_MUNITION, cannon.kind());
        }

        AABB bounds = entity.get().bounds();
        TargetTrack.Estimate estimate = track.sample(target, level.getGameTime(), vector(bounds.getCenter()),
                vector(entity.get().velocity()), entity.get().onGround());
        MountFrame mount = MountFrame.of(level, cannon);
        Vector3 pivot = mount.pivot();
        AimConstraints constraints = new AimConstraints(Math.max(-90.0D, cannon.minPitch()),
                Math.min(90.0D, cannon.maxPitch()), cannon.kind().family(trajectoryMode.get().family()));
        Optional<FireSolution> solution = planner.planMounted(reading.profile().orElseThrow(), vector(cannon.pivot()), mount.frame(),
                level.getMinBuildHeight(), reading.reach(), constraints, estimate, cannon.kind().launchDelayTicks(),
                target.equals(hintTarget) ? hintTick : OptionalInt.empty());
        hintTarget = target;
        hintTick = solution.map(fire -> OptionalInt.of(fire.tick())).orElse(OptionalInt.empty());
        if (solution.isEmpty()) {
            drive.stop();
            if (!usingManual) autoSelector.defer(target, level.getGameTime(), AutoTargetSelector.BLOCKED_RETRY_TICKS);
            return new Outcome(FireStatus.TARGET_UNREACHABLE, cannon.kind(), false, false);
        }

        FireSolution fire = solution.get();
        RadarServerConfig.TargetControllerParameters parameters = RadarServerConfig.snapshot().targetController();
        MountFrame.Angles desired = mount.local(fire);
        AimDrive.Step step = drive.step(target, level.getGameTime(), cannon.yaw(), cannon.pitch(),
                desired.yaw(), desired.pitch(), AimDrive.degreesPerTick(parameters.driveRpm()),
                AimDrive.degreesPerTickSquared(parameters.accelerationRpmPerSecond()));
        cannon.aim((float) step.yaw(), (float) step.pitch());
        // Направление после поворота этого тика: по нему CBC выстрелит, по нему же проверяются допуск и путь.
        Vec3 barrel = mount.barrel();

        double distance = estimate.position().subtract(pivot).length();
        double halfSize = 0.5D * Math.min(bounds.getXsize(), bounds.getYsize()) + reading.reach();
        double tolerance = Math.max(MIN_AIM_TOLERANCE_DEGREES,
                Math.min(MAX_AIM_TOLERANCE_DEGREES, Math.toDegrees(Math.atan2(halfSize, Math.max(distance, 1.0E-6D)))));
        boolean aligned = misalignmentDegrees(barrel, fire.direction()) <= tolerance;
        double minimumDistance = cannon.kind() == CannonKind.AUTOCANNON
                ? parameters.autocannonMinDistance() : parameters.bigCannonMinDistance();

        FireStatus next;
        if (distance < minimumDistance) {
            next = FireStatus.TARGET_TOO_CLOSE;
        } else if (estimate.lockTicks() < TargetTrack.ACCELERATION_WARMUP_TICKS) {
            next = FireStatus.TARGET_LOCKING;
        } else if (!aligned || !step.settled()) {
            next = FireStatus.AIMING;
        } else {
            next = FireStatus.READY;
        }
        boolean wantsFire = trigger.wouldFire(cannon.kind(), next == FireStatus.READY,
                next == FireStatus.READY || next == FireStatus.AIMING);
        boolean canAttempt = wantsFire && cannon.canFireNow();
        // Для сопровождения достаточно кеша; профиль перечитывается, только когда CBC готов выстрелить.
        // При смене боеприпаса сохраняем свежий профиль и пересчитываем решение в следующем тике.
        if (canAttempt && !munition(level, cannon, true).equals(reading)) {
            hintTick = OptionalInt.empty();
            return new Outcome(FireStatus.AIMING, cannon.kind(), false, false);
        }
        // Для миномёта это справочная проверка готовности к загрузке: сам запуск ведёт CBC.
        boolean advisory = cannon.kind() == CannonKind.DROP_MORTAR && next == FireStatus.READY;
        if (canAttempt || advisory) {
            Vector3 actualDirection = vector(barrel);
            var key = new TrajectoryCheckCache.Key(level, cannon.identity(), reading.profile().orElseThrow(),
                    pivot, actualDirection, fire.tick(), fire.fraction(), target);
            Supplier<TrajectoryTrace.Result> trace = () -> TrajectoryTrace.check(key.profile(), pivot,
                    actualDirection, fire.tick(), fire.fraction(), new WorldTrajectoryProbe(level, target));
            var checked = advisory
                    ? trajectoryCheck.advisory(key, level.getGameTime(), trace)
                    : trajectoryCheck.check(key, level.getGameTime(), cannon.kind() != CannonKind.BIG_CANNON, trace);
            if (checked.result().status() != TrajectoryTrace.Status.CLEAR) {
                next = checked.result().status() == TrajectoryTrace.Status.BLOCKED
                        ? FireStatus.TRAJECTORY_BLOCKED : FireStatus.TRAJECTORY_UNLOADED;
                if (!usingManual) {
                    autoSelector.defer(target, level.getGameTime(), AutoTargetSelector.BLOCKED_RETRY_TICKS);
                }
            }
            if (!checked.reused()) diagnostics.preflight(level, worldPosition, target.id(), checked.result());
        }
        if (CannonDiagnostics.enabled()) {
            ShotPrediction prediction = new ShotPrediction(reading.profile().orElseThrow(), pivot,
                    InterceptPlanner.forecast(pivot, estimate, cannon.kind().launchDelayTicks()), fire);
            diagnosticPlan = new CannonDiagnostics.Plan(level.dimension().location().toString(),
                    worldPosition.immutable(), cannon.mountPos().immutable(), target.id(),
                    entity.get().description(),
                    pivot.add(vector(barrel).scale(cannon.spawnOffset())), estimate.position(), prediction);
            diagnostics.solution(level, diagnosticPlan, next, barrel);
        }
        // Очередь автопушки переживает колебания привода, но не запрет огня по дистанции или стороне.
        boolean held = next == FireStatus.READY || next == FireStatus.AIMING;
        return new Outcome(next, cannon.kind(), next == FireStatus.READY, held,
                canAttempt && held ? cannon : null);
    }

    /**
     * Автоцель выбирается среди видимых целей сети, разрешённых Targeting Card и Allowlist Card.
     * Свои зарегистрированные структуры сети всегда исключаются. Удерживаемая цель проверяется
     * точечным запросом без полного обхода сети; полный поиск ограничен интервалом и бюджетом проб,
     * а заблокированные/недостижимые цели временно откладываются.
     */
    private TargetRef selectAutoTarget(ServerLevel level, MountedCannon cannon, CannonMunition reading,
                                       ConsumerConnection currentConnection, LogicDockPolicy policy) {
        long now = level.getGameTime();
        MountFrame mount = MountFrame.of(level, cannon);
        AimConstraints constraints = new AimConstraints(Math.max(-90.0D, cannon.minPitch()),
                Math.min(90.0D, cannon.maxPitch()), cannon.kind().family(trajectoryMode.get().family()));
        Vector3 launchPivot = vector(cannon.pivot());
        Vec3 pivotPosition = cannon.pivot();
        RadarServerConfig.TargetControllerParameters parameters = RadarServerConfig.snapshot().targetController();
        double minimumDistance = cannon.kind() == CannonKind.AUTOCANNON
                ? parameters.autocannonMinDistance() : parameters.bigCannonMinDistance();
        Map<TargetRef, Optional<AimTarget>> aims = new HashMap<>();
        AutoTargetSelector.Source<AutoTargetCandidate> source = new AutoTargetSelector.Source<>() {
            @Override
            public Optional<AutoTargetCandidate> current(TargetRef target) {
                return currentConnection.queryTargetDetails(List.of(target), view -> new AutoTargetCandidate(
                                view.target(), view.liveResult(), view.categories(),
                                view.observingNow(), view.registeredStructure()))
                        .targets().stream().findFirst();
            }

            @Override
            public List<AutoTargetCandidate> search() {
                return currentConnection.queryTargets(view -> new AutoTargetCandidate(
                        view.target(), view.liveResult(), view.categories(),
                        view.observingNow(), view.registeredStructure())).targets();
            }
        };
        AutoTargetSelector.Rule<AutoTargetCandidate> rule = new AutoTargetSelector.Rule<>() {
            @Override
            public TargetRef target(AutoTargetCandidate candidate) {
                return candidate.target();
            }

            @Override
            public boolean available(AutoTargetCandidate candidate) {
                return candidate.target().dimension().equals(level.dimension())
                        && candidate.live().availability() == TargetAvailability.AVAILABLE;
            }

            @Override
            public boolean capturable(AutoTargetCandidate candidate) {
                // Первичный захват — только по свежему наблюдению; удерживаемая цель может
                // продолжаться по серверной памяти (observingNow=false, но AVAILABLE).
                return candidate.observingNow();
            }

            @Override
            public boolean ownStructure(AutoTargetCandidate candidate) {
                return candidate.registeredStructure();
            }

            @Override
            public boolean allowed(AutoTargetCandidate candidate, LogicDockPolicy dockPolicy) {
                TargetRef ref = candidate.target();
                boolean structure = ref.sourceKind() == TargetRef.SourceKind.MOVING_STRUCTURE;
                boolean anonymous = candidate.categories().isEmpty();
                String name = "";
                if (!anonymous && structure) {
                    name = candidate.live().structure().map(StructureMeasurement::name).orElse("");
                } else if (!anonymous) {
                    Entity entity = level.getEntity(ref.id());
                    if (entity instanceof Player player) name = player.getGameProfile().getName();
                }
                return dockPolicy.autoTargetAllowed(candidate.categories(), name, structure,
                        structure && !anonymous ? ref.id() : null);
            }

            @Override
            public double distanceSq(AutoTargetCandidate candidate) {
                AimTarget aim = aim(candidate.target()).orElse(null);
                return aim == null ? Double.MAX_VALUE : aim.bounds().getCenter().distanceToSqr(pivotPosition);
            }

            @Override
            public boolean feasible(AutoTargetCandidate candidate, LogicDockPolicy dockPolicy) {
                if (!candidate.target().dimension().equals(level.dimension())) return false;
                AimTarget aim = aim(candidate.target()).orElse(null);
                if (aim == null) return false;
                AABB bounds = aim.bounds();
                if (bounds.getCenter().distanceTo(pivotPosition) < minimumDistance) return false;
                TargetTrack trial = new TargetTrack();
                TargetTrack.Estimate estimate = trial.sample(candidate.target(), now,
                        vector(bounds.getCenter()), vector(aim.velocity()), aim.onGround());
                return planner.planMounted(reading.profile().orElseThrow(), launchPivot, mount.frame(),
                        level.getMinBuildHeight(), reading.reach(), constraints, estimate,
                        cannon.kind().launchDelayTicks(), OptionalInt.empty()).isPresent();
            }

            private Optional<AimTarget> aim(TargetRef ref) {
                return aims.computeIfAbsent(ref, target -> trackedTarget(level, target));
            }
        };
        return autoSelector.select(now, policy, source, rule);
    }

    private record AutoTargetCandidate(TargetRef target, LiveResult live, Set<TargetCategory> categories,
                                       boolean observingNow, boolean registeredStructure) {
        private AutoTargetCandidate {
            categories = Set.copyOf(categories);
        }
    }

    /**
     * Цель, которую сеть разрешает обстреливать: доступный радар наблюдает её или помнит в пределах
     * своего цикла. Положение для наведения читается у живой сущности в этом измерении.
     */
    private record AimTarget(AABB bounds, Vec3 velocity, boolean onGround, String description) { }

    private Optional<AimTarget> trackedTarget(ServerLevel level, TargetRef target) {
        if (!target.dimension().equals(level.dimension())) return Optional.empty();
        TargetSources sources = connection.current().sourcesForTarget(target);
        boolean permitted = sources.confirmed() && sources.liveResult()
                .map(LiveResult::availability).filter(TargetAvailability.AVAILABLE::equals).isPresent();
        if (!permitted) return Optional.empty();
        if (target.sourceKind() == TargetRef.SourceKind.MOVING_STRUCTURE) {
            if (sources.liveResult().orElseThrow().structure().isEmpty()) {
                return RadarSpatial.backend().structureContact(level, target.id()).map(contact ->
                        new AimTarget(contact.bounds(), contact.velocity(), false, "sable:" + target.id()));
            }
            return RadarSpatial.backend().structure(level, target.id()).map(body -> {
                var measured = body.measurement();
                Vec3 center = measured.aimCenter();
                double radius = Math.max(0.01D, measured.aimRadius());
                return new AimTarget(new AABB(center, center).inflate(radius), measured.velocity(), false, "sable:" + target.id());
            });
        }
        Entity entity = level.getEntity(target.id());
        if (entity == null || !entity.isAlive()) return Optional.empty();
        var placement = RadarSpatial.placement(level, entity.blockPosition());
        if (placement.isEmpty()) return Optional.empty();
        var frame = placement.get().transform();
        return Optional.of(new AimTarget(frame.bounds(entity.getBoundingBox()), frame.direction(entity.getDeltaMovement()),
                entity.onGround(), BuiltInRegistries.ENTITY_TYPE.getKey(entity.getType()).toString()));
    }

    private CannonMunition munition(ServerLevel level, MountedCannon cannon) {
        return munition(level, cannon, false);
    }

    private CannonMunition munition(ServerLevel level, MountedCannon cannon, boolean fresh) {
        return munitionCache.read(cannon.identity(), cannon.spawnOffset(), level.getGameTime(), fresh,
                () -> cannon.readMunition(level));
    }

    private Outcome idle(FireStatus reason, CannonKind kind) {
        drive.stop();
        if (reason == FireStatus.NO_CANNON) munitionCache.invalidate();
        if (reason == FireStatus.NO_TARGET || reason == FireStatus.NO_NETWORK) {
            track.reset();
            hintTarget = null;
            hintTick = OptionalInt.empty();
            if (reason == FireStatus.NO_NETWORK) autoSelector.reset();
        }
        return new Outcome(reason, kind, false, false);
    }

    private void syncStatus(long now) {
        if (statusSync.update(status, now)) sendData();
    }

    /** Угол между фактическим и требуемым направлениями ствола, градусы. */
    static double misalignmentDegrees(Vec3 barrel, Vector3 wanted) {
        double cosine = barrel.x * wanted.x() + barrel.y * wanted.y() + barrel.z * wanted.z();
        double sine = new Vec3(barrel.y * wanted.z() - barrel.z * wanted.y(),
                barrel.z * wanted.x() - barrel.x * wanted.z(),
                barrel.x * wanted.y() - barrel.y * wanted.x()).length();
        return barrel.lengthSqr() < 1.0E-12D ? 180.0D : Math.toDegrees(Math.atan2(sine, cosine));
    }

    private static Vector3 vector(Vec3 vec) {
        return new Vector3(vec.x, vec.y, vec.z);
    }

    // --- Сеть ---------------------------------------------------------------------------------

    /** Привязка от предмета при установке блока. */
    void bindNetwork(NetworkId networkId) {
        reconfigureNetwork(networkId);
    }

    @Override
    public NetworkId networkIdForLinking() {
        return networkId;
    }

    @Override
    public boolean reconfigureNetwork(NetworkId replacement) {
        if (Objects.equals(networkId, replacement)) return true;
        connection.close();
        networkId = replacement;
        track.reset();
        hintTarget = null;
        hintTick = OptionalInt.empty();
        autoSelector.reset();
        setChanged();
        return true;
    }

    /** Create вызывает и при разрушении блока, и при выгрузке чанка; связь закрывается идемпотентно. */
    @Override
    public void invalidate() {
        connection.close();
        super.invalidate();
    }

    // --- Сохранение и очки --------------------------------------------------------------------

    @Override
    protected void write(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.write(tag, registries, clientPacket);
        if (networkId != null) tag.putUUID(NETWORK_ID_TAG, networkId.value());
        if (clientPacket) {
            tag.putString(STATUS_TAG, status.name());
            if (connectedKind != null) tag.putString(CANNON_KIND_TAG, connectedKind.name());
        }
    }

    @Override
    protected void read(CompoundTag tag, HolderLookup.Provider registries, boolean clientPacket) {
        super.read(tag, registries, clientPacket);
        NetworkId saved = tag.hasUUID(NETWORK_ID_TAG) ? new NetworkId(tag.getUUID(NETWORK_ID_TAG)) : null;
        if (!Objects.equals(saved, networkId)) {
            connection.close();
            networkId = saved;
        }
        if (clientPacket) {
            if (tag.contains(STATUS_TAG)) {
                try {
                    status = FireStatus.valueOf(tag.getString(STATUS_TAG));
                } catch (IllegalArgumentException ignored) {
                    status = FireStatus.NO_NETWORK;
                }
            }
            try {
                connectedKind = tag.contains(CANNON_KIND_TAG) ? CannonKind.valueOf(tag.getString(CANNON_KIND_TAG)) : null;
            } catch (IllegalArgumentException ignored) {
                connectedKind = null;
            }
        }
    }

    @Override
    public boolean addToGoggleTooltip(List<Component> tooltip, boolean isPlayerSneaking) {
        tooltip.add(Component.literal("    ").append(
                Component.translatable("goggles.electroradar.target_controller")));
        tooltip.add(Component.literal("    ").append(Component.translatable(
                "goggles.electroradar.target_controller.status",
                Component.translatable(status.translationKey())
                        .withStyle(status == FireStatus.READY ? ChatFormatting.GREEN : ChatFormatting.GOLD))
                .withStyle(ChatFormatting.GRAY)));
        if (trajectoryMode != null && connectedKind != null && connectedKind.selectableTrajectory()) {
            tooltip.add(Component.literal("    ").append(Component.translatable(
                    "goggles.electroradar.target_controller.trajectory",
                    Component.translatable(trajectoryMode.get().getTranslationKey()).withStyle(ChatFormatting.AQUA))
                    .withStyle(ChatFormatting.GRAY)));
        }
        return true;
    }

    /**
     * Итог оценки одного тика.
     *
     * @param kind тип найденного орудия; null — орудия нет, сигнал не подаётся
     * @param ready все условия выстрела выполнены
     * @param held огонь по цели разрешён и она достижима, хотя готовность могла пропасть на тик
     */
    private record Outcome(FireStatus status, CannonKind kind, boolean ready, boolean held, MountedCannon toFire) {
        Outcome(FireStatus status, CannonKind kind, boolean ready, boolean held) {
            this(status, kind, ready, held, null);
        }
    }
}
