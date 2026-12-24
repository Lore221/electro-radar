package com.electroradar.radar.spatial;

import com.electroradar.radar.network.EndpointKey;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import net.minecraft.core.BlockPos;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

/** Integration interface. Implementations never force chunks or sub-levels to load. */
public interface SpatialBackend {
    Optional<Placement> placement(Level level, BlockPos position);
    /** Selection volumes may occupy empty plot chunks; identifying their space must not load them. */
    default Optional<Placement> selectionPlacement(Level level, BlockPos position) {
        return placement(level, position);
    }
    default Optional<Placement> renderPlacement(Level level, BlockPos position, float partialTick) {
        return placement(level, position);
    }
    Optional<BlockPos> resolve(Level level, EndpointKey endpoint);
    List<ServerPlayer> watchers(ServerLevel level, BlockPos position);
    default List<StructureContact> structureContacts(ServerLevel level) { return List.of(); }
    default Optional<StructureContact> structureContact(ServerLevel level,UUID id) {
        return structureContacts(level).stream().filter(contact -> contact.target().id().equals(id)).findFirst();
    }
    default List<StructureBody> structures(ServerLevel level) { return List.of(); }
    default Optional<StructureBody> structure(ServerLevel level, UUID id) {
        return structures(level).stream().filter(body -> body.target().id().equals(id)).findFirst();
    }
    /** Линейная скорость пространства прибора в мире, блоков за тик; у обычного мира — ноль. */
    default Vec3 linearVelocity(Level level, EndpointKey endpoint) {
        return Vec3.ZERO;
    }
    default void invalidate(Level level, BlockPos position) { }
    default void beginPhase(MinecraftServer server) { }
    default void completePhase() { }
    default void clear() { }
}
