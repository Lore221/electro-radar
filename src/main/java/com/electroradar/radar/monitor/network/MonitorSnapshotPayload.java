package com.electroradar.radar.monitor.network;

import com.electroradar.radar.network.EndpointKey;
import com.electroradar.radar.network.EndpointKeyCodec;
import com.electroradar.radar.spatial.Silhouette;
import com.electroradar.radar.spatial.ScanAnchor;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import io.netty.buffer.Unpooled;

import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.Registries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.FriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;

import com.electroradar.ElectroRadar;
import com.electroradar.radar.monitor.MonitorSnapshotData;
import com.electroradar.radar.monitor.MonitorTargetData;
import com.electroradar.radar.monitor.MonitorVisualPhase;
import com.electroradar.radar.network.TargetRef;
import com.electroradar.radar.visual.RadarSectorOrder;
import com.electroradar.radar.visual.RadarVisualAnimation;
import com.electroradar.radar.visual.RadarVisualFadeStyle;
import com.electroradar.radar.visual.RadarVisualGeometry;
import com.electroradar.radar.visual.RadarVisualProfile;
import com.electroradar.radar.simple.RadarRotation;

/**
 * Одна часть полного снимка монитора. Части одной серии имеют общий заголовок и применяются
 * на клиенте только целиком; размер каждой части ограничен.
 *
 * <p>{@code includesGeometry} говорит, несёт ли серия профили радаров. Без геометрии клиент
 * оставляет у себя профили той же {@code geometryVersion}, а фазы применяет к ним.</p>
 */
public record MonitorSnapshotPayload(
        UUID displayId,
        BlockPos rootPosition,
        ResourceLocation dimension,
        UUID loadId,
        long sequence,
        long geometryVersion,
        long observedServerTick,
        boolean linked,
        boolean selectedTargetUnavailable,
        TargetRef selectedTarget,
        boolean includesGeometry,
        int partIndex,
        int partCount,
        Body body,
        EndpointKey rootEndpoint
) implements CustomPacketPayload {
    public static final int TARGETS_PER_PART = 192;
    public static final int PROFILES_PER_PART = 8;
    public static final int PHASES_PER_PART = 256;
    public static final int MAX_PARTS = 4_096;
    public static final Type<MonitorSnapshotPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ElectroRadar.MOD_ID, "monitor_snapshot"));
    public static final StreamCodec<RegistryFriendlyByteBuf, MonitorSnapshotPayload> STREAM_CODEC =
            StreamCodec.of(MonitorSnapshotPayload::write, MonitorSnapshotPayload::read);

    public MonitorSnapshotPayload {
        Objects.requireNonNull(displayId, "displayId");
        rootPosition = Objects.requireNonNull(rootPosition, "rootPosition").immutable();
        Objects.requireNonNull(dimension, "dimension");
        Objects.requireNonNull(loadId, "loadId");
        Objects.requireNonNull(body, "body");
        Objects.requireNonNull(rootEndpoint, "rootEndpoint");
        if (!rootEndpoint.dimension().location().equals(dimension)) {
            throw new IllegalArgumentException("Root dimension mismatch");
        }
        if (sequence < 0 || geometryVersion < 0 || observedServerTick < 0
                || partCount < 1 || partCount > MAX_PARTS || partIndex < 0 || partIndex >= partCount
                || body.targets.size() > TARGETS_PER_PART || body.visualProfiles.size() > PROFILES_PER_PART
                || body.visualPhases.size() > PHASES_PER_PART
                || !body.visualProfiles.isEmpty() && (!includesGeometry || !linked)) {
            throw new IllegalArgumentException("Invalid monitor snapshot part bounds");
        }
    }

    public MonitorSnapshotPayload(UUID displayId, BlockPos rootPosition, ResourceLocation dimension,
            UUID loadId, long sequence, long geometryVersion, long observedServerTick, boolean linked,
            boolean selectedTargetUnavailable, TargetRef selectedTarget, boolean includesGeometry,
            int partIndex, int partCount, List<MonitorTargetData> targets,
            List<RadarVisualProfile> visualProfiles, List<MonitorVisualPhase> visualPhases,
            EndpointKey rootEndpoint) {
        this(displayId, rootPosition, dimension, loadId, sequence, geometryVersion, observedServerTick,
                linked, selectedTargetUnavailable, selectedTarget, includesGeometry, partIndex, partCount,
                new Body(targets, visualProfiles, visualPhases), rootEndpoint);
    }

    public List<MonitorTargetData> targets() { return body.targets; }
    public List<RadarVisualProfile> visualProfiles() { return body.visualProfiles; }
    public List<MonitorVisualPhase> visualPhases() { return body.visualPhases; }

    /** Разбивает снимок на части; профили включаются, только если {@code includeGeometry}. */
    public static List<MonitorSnapshotPayload> split(MonitorSnapshotData snapshot, boolean includeGeometry) {
        return prepare(snapshot.targets(), snapshot.visualProfiles(), snapshot.visualPhases())
                .address(snapshot, includeGeometry);
    }

    public static Prepared prepare(List<MonitorTargetData> targets, List<RadarVisualProfile> profiles,
                                   List<MonitorVisualPhase> phases) {
        return new Prepared(targets, profiles, phases);
    }

    /** Shared by all displays of one immutable network view. Preparation is lazy until a viewer exists. */
    public static final class Prepared {
        private final List<MonitorTargetData> targets;
        private final List<RadarVisualProfile> profiles;
        private final List<MonitorVisualPhase> phases;
        private List<List<MonitorTargetData>> targetParts;
        private List<Body> fullParts;
        private List<Body> updateParts;

        private Prepared(List<MonitorTargetData> targets, List<RadarVisualProfile> profiles,
                         List<MonitorVisualPhase> phases) {
            this.targets = List.copyOf(targets);
            this.profiles = List.copyOf(profiles);
            this.phases = List.copyOf(phases);
        }

        public List<MonitorSnapshotPayload> address(MonitorSnapshotData snapshot, boolean includeGeometry) {
            List<Body> bodies = bodies(includeGeometry);
            ArrayList<MonitorSnapshotPayload> addressed = new ArrayList<>(bodies.size());
            for (int index = 0; index < bodies.size(); index++) {
                addressed.add(new MonitorSnapshotPayload(snapshot.displayId(), snapshot.rootPosition(),
                        snapshot.dimension(), snapshot.loadId(), snapshot.sequence(), snapshot.geometryVersion(),
                        snapshot.observedServerTick(), snapshot.linked(), snapshot.selectedTargetUnavailable(),
                        snapshot.selectedTarget(), includeGeometry, index, bodies.size(), bodies.get(index),
                        snapshot.rootEndpoint()));
            }
            return List.copyOf(addressed);
        }

        private synchronized List<Body> bodies(boolean geometry) {
            List<Body> cached = geometry ? fullParts : updateParts;
            if (cached != null) return cached;
            if (targetParts == null) {
                List<List<MonitorTargetData>> batches = new ArrayList<>();
                List<MonitorTargetData> batch = new ArrayList<>();
                int bytes = 0;
                for (MonitorTargetData target : targets) {
                    int weight = 256 + target.silhouette().fills().size() * 64
                            + target.silhouette().outline().size() * 32;
                    if (!batch.isEmpty() && (bytes + weight > 300_000 || batch.size() >= TARGETS_PER_PART)) {
                        batches.add(List.copyOf(batch));
                        batch.clear();
                        bytes = 0;
                    }
                    batch.add(target); bytes += weight;
                }
                if (!batch.isEmpty()) batches.add(List.copyOf(batch));
                targetParts = List.copyOf(batches);
            }
            List<RadarVisualProfile> outgoingProfiles = geometry ? profiles : List.of();
            int count = Math.max(1, Math.max(targetParts.size(),
                    Math.max(parts(outgoingProfiles.size(), PROFILES_PER_PART), parts(phases.size(), PHASES_PER_PART))));
            if (count > MAX_PARTS) throw new IllegalArgumentException("Monitor snapshot exceeds multipart limit");
            List<Body> prepared = new ArrayList<>(count);
            for (int index = 0; index < count; index++) {
                prepared.add(new Body(index < targetParts.size() ? targetParts.get(index) : List.of(),
                        slice(outgoingProfiles, index, PROFILES_PER_PART), slice(phases, index, PHASES_PER_PART)));
            }
            cached = List.copyOf(prepared);
            if (geometry) fullParts = cached; else updateParts = cached;
            return cached;
        }
    }

    /** Registry-independent wire body; bytes are immutable and reused across recipients and displays. */
    public static final class Body {
        private final List<MonitorTargetData> targets;
        private final List<RadarVisualProfile> visualProfiles;
        private final List<MonitorVisualPhase> visualPhases;
        private volatile byte[] encoded;

        private Body(List<MonitorTargetData> targets, List<RadarVisualProfile> profiles, List<MonitorVisualPhase> phases) {
            this.targets = List.copyOf(targets);
            this.visualProfiles = List.copyOf(profiles);
            this.visualPhases = List.copyOf(phases);
        }

        private void writeTo(FriendlyByteBuf output) {
            byte[] bytes = encoded;
            output.writeBytes(bytes == null ? encode() : bytes);
        }

        private synchronized byte[] encode() {
            if (encoded == null) {
                FriendlyByteBuf buffer = new FriendlyByteBuf(Unpooled.buffer());
                try {
                    buffer.writeVarInt(visualProfiles.size());
                    for (RadarVisualProfile profile : visualProfiles) writeProfile(buffer, profile);
                    buffer.writeVarInt(visualPhases.size());
                    for (MonitorVisualPhase phase : visualPhases) writePhase(buffer, phase);
                    buffer.writeVarInt(targets.size());
                    for (MonitorTargetData target : targets) writeTargetData(buffer, target);
                    byte[] bytes = new byte[buffer.readableBytes()];
                    buffer.readBytes(bytes);
                    encoded = bytes;
                } finally { buffer.release(); }
            }
            return encoded;
        }

        @Override public boolean equals(Object other) {
            return this == other || other instanceof Body value && targets.equals(value.targets)
                    && visualProfiles.equals(value.visualProfiles) && visualPhases.equals(value.visualPhases);
        }

        @Override public int hashCode() { return Objects.hash(targets, visualProfiles, visualPhases); }
    }

    private static int parts(int size, int perPart) {
        return (size + perPart - 1) / perPart;
    }

    private static <T> List<T> slice(List<T> values, int index, int perPart) {
        int from = Math.min(values.size(), index * perPart);
        return values.subList(from, Math.min(values.size(), from + perPart));
    }

    /** Заголовок серии одинаков во всех её частях; по нему клиент отбрасывает чужие части. */
    public boolean sameSeries(MonitorSnapshotPayload other) {
        return rootEndpoint.equals(other.rootEndpoint) && displayId.equals(other.displayId)
                && loadId.equals(other.loadId) && sequence == other.sequence && partCount == other.partCount
                && geometryVersion == other.geometryVersion && includesGeometry == other.includesGeometry
                && observedServerTick == other.observedServerTick && linked == other.linked
                && selectedTargetUnavailable == other.selectedTargetUnavailable
                && Objects.equals(selectedTarget, other.selectedTarget);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void write(RegistryFriendlyByteBuf buffer, MonitorSnapshotPayload payload) {
        EndpointKeyCodec.write(buffer, payload.rootEndpoint);
        buffer.writeUUID(payload.displayId);
        buffer.writeBlockPos(payload.rootPosition);
        buffer.writeResourceLocation(payload.dimension);
        buffer.writeUUID(payload.loadId);
        buffer.writeVarLong(payload.sequence);
        buffer.writeVarLong(payload.geometryVersion);
        buffer.writeVarLong(payload.observedServerTick);
        buffer.writeBoolean(payload.linked);
        buffer.writeBoolean(payload.selectedTargetUnavailable);
        writeTargetRef(buffer, payload.selectedTarget);
        buffer.writeBoolean(payload.includesGeometry);
        buffer.writeVarInt(payload.partIndex);
        buffer.writeVarInt(payload.partCount);
        payload.body.writeTo(buffer);
    }

    private static MonitorSnapshotPayload read(RegistryFriendlyByteBuf buffer) {
        var endpoint = EndpointKeyCodec.read(buffer);
        UUID displayId = buffer.readUUID();
        BlockPos root = buffer.readBlockPos();
        ResourceLocation dimension = buffer.readResourceLocation();
        UUID loadId = buffer.readUUID();
        long sequence = buffer.readVarLong();
        long geometryVersion = buffer.readVarLong();
        long observedServerTick = buffer.readVarLong();
        boolean linked = buffer.readBoolean();
        boolean selectionUnavailable = buffer.readBoolean();
        TargetRef selected = readTargetRef(buffer);
        boolean includesGeometry = buffer.readBoolean();
        int index = buffer.readVarInt();
        int count = buffer.readVarInt();
        int profileCount = readCount(buffer, PROFILES_PER_PART);
        ArrayList<RadarVisualProfile> profiles = new ArrayList<>(profileCount);
        for (int i = 0; i < profileCount; i++) profiles.add(readProfile(buffer));
        int phaseCount = readCount(buffer, PHASES_PER_PART);
        ArrayList<MonitorVisualPhase> phases = new ArrayList<>(phaseCount);
        for (int i = 0; i < phaseCount; i++) phases.add(readPhase(buffer));
        int targetCount = readCount(buffer, TARGETS_PER_PART);
        ArrayList<MonitorTargetData> targets = new ArrayList<>(targetCount);
        for (int i = 0; i < targetCount; i++) targets.add(readTargetData(buffer));
        return new MonitorSnapshotPayload(displayId, root, dimension, loadId, sequence, geometryVersion,
                observedServerTick, linked, selectionUnavailable, selected, includesGeometry, index, count,
                targets, profiles, phases, endpoint);
    }

    private static void writePhase(FriendlyByteBuf buffer, MonitorVisualPhase phase) {
        buffer.writeBlockPos(phase.radarPosition());
        EndpointKeyCodec.write(buffer, phase.radarEndpoint());
        buffer.writeVarInt(phase.activeSectorIndices().size());
        for (int sectorIndex : phase.activeSectorIndices()) buffer.writeVarInt(sectorIndex);
        buffer.writeVarLong(phase.windowStartTick());
        buffer.writeVarLong(phase.windowEndTick());
    }

    private static MonitorVisualPhase readPhase(RegistryFriendlyByteBuf buffer) {
        BlockPos radarPosition = buffer.readBlockPos();
        var endpoint = EndpointKeyCodec.read(buffer);
        int count = readCount(buffer, RadarVisualProfile.MAX_SECTOR_COUNT);
        if (count == 0) throw new IllegalArgumentException("Monitor phase has no active sectors");
        int[] indices = new int[count];
        long seen = 0L;
        for (int i = 0; i < count; i++) {
            int index = buffer.readVarInt();
            if (index < 0 || index >= RadarVisualProfile.MAX_SECTOR_COUNT) {
                throw new IllegalArgumentException("Monitor phase sector index exceeds bounds");
            }
            long bit = 1L << index;
            if ((seen & bit) != 0L) throw new IllegalArgumentException("Duplicate monitor phase sector index");
            seen |= bit;
            indices[i] = index;
        }
        ArrayList<Integer> active = new ArrayList<>(count);
        for (int index : indices) active.add(index);
        return new MonitorVisualPhase(radarPosition, active,
                buffer.readVarLong(), buffer.readVarLong(), endpoint);
    }

    private static void writeTargetData(FriendlyByteBuf buffer, MonitorTargetData target) {
        writeTargetRef(buffer, target.target());
        buffer.writeBoolean(target.observing());
        buffer.writeBoolean(target.hasPosition());
        buffer.writeBoolean(target.registeredStructure());
        buffer.writeBoolean(target.scanAnchor().isPresent());
        target.scanAnchor().ifPresent(anchor -> {
            EndpointKeyCodec.write(buffer, anchor.radar());
            writePoint(buffer, anchor.point());
        });
        if (target.hasPosition()) {
            buffer.writeDouble(target.x());
            buffer.writeDouble(target.y());
            buffer.writeDouble(target.z());
            buffer.writeUtf(target.entityTypeId(), 256);
        }
        if (target.target().sourceKind() == TargetRef.SourceKind.MOVING_STRUCTURE) writeSilhouette(buffer, target.silhouette());
        buffer.writeVarLong(target.freezeTick() + 1L);
        buffer.writeVarLong(target.fadeDurationTicks());
    }

    private static MonitorTargetData readTargetData(RegistryFriendlyByteBuf buffer) {
        TargetRef ref = readTargetRef(buffer);
        if (ref == null) throw new IllegalArgumentException("Monitor target record cannot be null");
        boolean observing = buffer.readBoolean();
        boolean hasPosition = buffer.readBoolean();
        boolean registeredStructure = buffer.readBoolean();
        Optional<ScanAnchor> scanAnchor = buffer.readBoolean()
                ? Optional.of(new ScanAnchor(EndpointKeyCodec.read(buffer), readPoint(buffer))) : Optional.empty();
        double x = 0;
        double y = 0;
        double z = 0;
        String typeId = "";
        if (hasPosition) {
            x = buffer.readDouble();
            y = buffer.readDouble();
            z = buffer.readDouble();
            typeId = buffer.readUtf(256);
        }
        var silhouette = ref.sourceKind() == TargetRef.SourceKind.MOVING_STRUCTURE ? readSilhouette(buffer)
                : Silhouette.EMPTY;
        long freezeTick = buffer.readVarLong() - 1L;
        long fadeTicks = buffer.readVarLong();
        return new MonitorTargetData(ref, observing, hasPosition, x, y, z, typeId, freezeTick, fadeTicks, silhouette,
                registeredStructure, scanAnchor);
    }

    private static void writeSilhouette(FriendlyByteBuf b, Silhouette shape) {
        b.writeBoolean(shape.detailLimited());
        b.writeVarInt(shape.fills().size());
        for (var q : shape.fills()) { writePoint(b, q.a()); writePoint(b, q.b()); writePoint(b, q.c()); writePoint(b, q.d()); }
        b.writeVarInt(shape.outline().size());
        for (var line : shape.outline()) { writePoint(b, line.start()); writePoint(b, line.end()); }
    }
    private static Silhouette readSilhouette(RegistryFriendlyByteBuf b) {
        boolean limited = b.readBoolean();
        int count = readCount(b, Silhouette.MAX_PRIMITIVES);
        var fills = new ArrayList<Silhouette.Quad>(count);
        for (int i = 0; i < count; i++) fills.add(new Silhouette.Quad(
                readPoint(b), readPoint(b), readPoint(b), readPoint(b)));
        int lines = readCount(b, Silhouette.MAX_PRIMITIVES - count);
        var outline = new ArrayList<RadarVisualGeometry.Segment>(lines);
        for (int i = 0; i < lines; i++) outline.add(new RadarVisualGeometry.Segment(readPoint(b), readPoint(b)));
        return new Silhouette(fills, outline, limited);
    }

    /** Универсальный формат примитивов; номер порядка одинаков для всех наблюдателей. */
    private static void writeProfile(FriendlyByteBuf buffer, RadarVisualProfile profile) {
        buffer.writeResourceLocation(profile.dimension());
        buffer.writeBlockPos(profile.radarPosition());
        EndpointKeyCodec.write(buffer, profile.source());
        // Явный ограниченный ID сохраняет wire-контракт независимым от enum.ordinal().
        buffer.writeVarInt(profile.animation().wireId());
        profile.rotation().ifPresent(rotation -> {
            buffer.writeLong(rotation.epochTick());
            buffer.writeDouble(rotation.angleAtEpoch());
            buffer.writeDouble(rotation.rightX());
            buffer.writeDouble(rotation.rightZ());
            buffer.writeDouble(rotation.forwardX());
            buffer.writeDouble(rotation.forwardZ());
        });
        buffer.writeVarInt(profile.sectorOrderVariant());
        buffer.writeVarInt(profile.inactiveSectorFadeStyle().wireId());
        buffer.writeDouble(profile.centerX());
        buffer.writeDouble(profile.centerY());
        buffer.writeDouble(profile.centerZ());
        RadarVisualGeometry.Coverage geometry = profile.coverage();
        writeSegments(buffer, geometry.outline());
        writeSegments(buffer, geometry.separators());
        buffer.writeVarInt(geometry.sectors().size());
        for (RadarVisualGeometry.Sector sector : geometry.sectors()) {
            buffer.writeVarInt(sector.triangles().size());
            for (RadarVisualGeometry.Triangle triangle : sector.triangles()) {
                writePoint(buffer, triangle.a());
                writePoint(buffer, triangle.b());
                writePoint(buffer, triangle.c());
            }
            writeSegments(buffer, sector.boundary());
        }
    }

    /** Проверяет размеры до выделения списков и до передачи геометрии клиентскому рендеру. */
    private static RadarVisualProfile readProfile(RegistryFriendlyByteBuf buffer) {
        ResourceLocation dimension = buffer.readResourceLocation();
        BlockPos position = buffer.readBlockPos();
        var source = EndpointKeyCodec.read(buffer);
        RadarVisualAnimation animation = RadarVisualAnimation.fromWireId(buffer.readVarInt());
        var rotation = animation == RadarVisualAnimation.ROTATING_SWEEP
                ? Optional.of(new RadarRotation(buffer.readLong(), buffer.readDouble(),
                        buffer.readDouble(), buffer.readDouble(), buffer.readDouble(), buffer.readDouble()))
                : Optional.<RadarRotation>empty();
        int orderVariant = buffer.readVarInt();
        RadarVisualFadeStyle inactiveSectorFadeStyle = RadarVisualFadeStyle.fromWireId(buffer.readVarInt());
        if (!RadarSectorOrder.validVariant(orderVariant)) {
            throw new IllegalArgumentException("Invalid radar sector order variant");
        }
        double centerX = buffer.readDouble();
        double centerY = buffer.readDouble();
        double centerZ = buffer.readDouble();
        List<RadarVisualGeometry.Segment> outline = readSegments(buffer);
        List<RadarVisualGeometry.Segment> separators = readSegments(buffer);
        int sectorCount = readCount(buffer, RadarVisualProfile.MAX_SECTOR_COUNT);
        if (sectorCount < RadarVisualProfile.MIN_SECTOR_COUNT) {
            throw new IllegalArgumentException("Empty radar visual coverage");
        }
        ArrayList<RadarVisualGeometry.Sector> sectors = new ArrayList<>(sectorCount);
        int triangleCount = 0;
        int lineCount = outline.size() + separators.size();
        for (int i = 0; i < sectorCount; i++) {
            int count = readCount(buffer, RadarVisualGeometry.MAX_TRIANGLES - triangleCount);
            ArrayList<RadarVisualGeometry.Triangle> triangles = new ArrayList<>(count);
            for (int j = 0; j < count; j++) {
                triangles.add(new RadarVisualGeometry.Triangle(
                        readPoint(buffer), readPoint(buffer), readPoint(buffer)));
            }
            triangleCount += count;
            List<RadarVisualGeometry.Segment> boundary = readSegments(buffer);
            lineCount += boundary.size();
            if (lineCount > RadarVisualGeometry.MAX_LINES) {
                throw new IllegalArgumentException("Radar visual geometry has too many lines");
            }
            sectors.add(new RadarVisualGeometry.Sector(i, triangles, boundary));
        }
        // Общие инварианты пустых частей и покрытия проверяет Coverage также при создании на сервере.
        return new RadarVisualProfile(dimension, position, centerX, centerY, centerZ,
                new RadarVisualGeometry.Coverage(outline, separators, sectors), animation, orderVariant,
                inactiveSectorFadeStyle, source, rotation);
    }

    private static void writePoint(FriendlyByteBuf buffer, RadarVisualGeometry.Point point) {
        buffer.writeDouble(point.x());
        buffer.writeDouble(point.z());
    }

    private static RadarVisualGeometry.Point readPoint(RegistryFriendlyByteBuf buffer) {
        return new RadarVisualGeometry.Point(buffer.readDouble(), buffer.readDouble());
    }

    private static void writeSegments(FriendlyByteBuf buffer,
                                      List<RadarVisualGeometry.Segment> segments) {
        buffer.writeVarInt(segments.size());
        for (RadarVisualGeometry.Segment segment : segments) {
            writePoint(buffer, segment.start());
            writePoint(buffer, segment.end());
        }
    }

    private static List<RadarVisualGeometry.Segment> readSegments(RegistryFriendlyByteBuf buffer) {
        int count = readCount(buffer, RadarVisualGeometry.MAX_LINES);
        ArrayList<RadarVisualGeometry.Segment> segments = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            segments.add(new RadarVisualGeometry.Segment(readPoint(buffer), readPoint(buffer)));
        }
        return List.copyOf(segments);
    }

    private static int readCount(RegistryFriendlyByteBuf buffer, int maximum) {
        int count = buffer.readVarInt();
        if (count < 0 || count > maximum) {
            throw new IllegalArgumentException("Monitor snapshot list exceeds packet bounds");
        }
        return count;
    }

    static void writeTargetRef(FriendlyByteBuf buffer, TargetRef target) {
        buffer.writeBoolean(target != null);
        if (target == null) {
            return;
        }
        buffer.writeResourceLocation(target.dimension().location());
        buffer.writeVarInt(target.sourceKind().ordinal());
        buffer.writeUUID(target.id());
    }

    static TargetRef readTargetRef(RegistryFriendlyByteBuf buffer) {
        if (!buffer.readBoolean()) {
            return null;
        }
        ResourceLocation dimension = buffer.readResourceLocation();
        int source = buffer.readVarInt();
        if (source < 0 || source >= TargetRef.SourceKind.values().length) {
            throw new IllegalArgumentException("Unknown monitor target source kind");
        }
        return new TargetRef(ResourceKey.create(Registries.DIMENSION, dimension),
                TargetRef.SourceKind.values()[source], buffer.readUUID());
    }
}
