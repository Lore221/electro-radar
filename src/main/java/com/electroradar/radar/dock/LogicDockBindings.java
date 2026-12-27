package com.electroradar.radar.dock;

import com.electroradar.radar.network.NetworkId;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Persistent exclusive ownership: a radar network can have at most one Logic Dock, even while
 * the dock's chunk is unloaded.
 */
public final class LogicDockBindings extends SavedData {
    public static final Factory<LogicDockBindings> FACTORY =
            new Factory<>(LogicDockBindings::new, LogicDockBindings::load, null);

    private final Map<NetworkId, GlobalPos> owners = new HashMap<>();

    public static LogicDockBindings forServer(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(FACTORY, "electroradar_logic_docks");
    }

    public Optional<GlobalPos> owner(NetworkId networkId) {
        return Optional.ofNullable(this.owners.get(networkId));
    }

    public boolean isOccupiedByOther(NetworkId networkId, GlobalPos position) {
        GlobalPos owner = this.owners.get(networkId);
        return owner != null && !owner.equals(position);
    }

    public boolean claim(NetworkId networkId, GlobalPos position) {
        GlobalPos existing = this.owners.get(networkId);
        if (existing != null) return existing.equals(position);
        this.owners.put(networkId, position);
        setDirty();
        return true;
    }

    public void release(NetworkId networkId, GlobalPos position) {
        if (this.owners.remove(networkId, position)) setDirty();
    }

    public static LogicDockBindings load(CompoundTag tag, HolderLookup.Provider registries) {
        LogicDockBindings data = new LogicDockBindings();
        ListTag entries = tag.getList("Docks", Tag.TAG_COMPOUND);
        for (int i = 0; i < entries.size(); i++) {
            CompoundTag entry = entries.getCompound(i);
            if (!entry.hasUUID("Id") || !entry.contains("Dimension", Tag.TAG_STRING)) continue;
            ResourceLocation dimensionId = ResourceLocation.tryParse(entry.getString("Dimension"));
            if (dimensionId == null) continue;
            ResourceKey<Level> dimension = ResourceKey.create(Registries.DIMENSION, dimensionId);
            data.owners.put(new NetworkId(entry.getUUID("Id")),
                    GlobalPos.of(dimension, BlockPos.of(entry.getLong("Pos"))));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag entries = new ListTag();
        this.owners.forEach((networkId, position) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("Id", networkId.value());
            entry.putString("Dimension", position.dimension().location().toString());
            entry.putLong("Pos", position.pos().asLong());
            entries.add(entry);
        });
        tag.put("Docks", entries);
        return tag;
    }
}
