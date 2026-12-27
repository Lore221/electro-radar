package com.electroradar.radar.dock;

import com.electroradar.radar.network.NetworkId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.saveddata.SavedData;

/**
 * Постоянное владение док-станцией и снимок её политики: у радарной сети не более одного
 * Logic Dock, даже пока чанк дока выгружен. Снимок политики позволяет сети сохранять
 * фильтрацию и автонаведение между выгрузкой и повторной загрузкой чанка.
 */
public final class LogicDockBindings extends SavedData {
    public static final Factory<LogicDockBindings> FACTORY =
            new Factory<>(LogicDockBindings::new, LogicDockBindings::load, null);

    private final Map<NetworkId, DockRecord> owners = new HashMap<>();

    public static LogicDockBindings forServer(MinecraftServer server) {
        return server.overworld().getDataStorage()
                .computeIfAbsent(FACTORY, "electroradar_logic_docks");
    }

    public Optional<GlobalPos> owner(NetworkId networkId) {
        DockRecord record = this.owners.get(networkId);
        return record == null ? Optional.empty() : Optional.of(record.position());
    }

    public Optional<DockRecord> record(NetworkId networkId) {
        return Optional.ofNullable(this.owners.get(networkId));
    }

    public LogicDockPolicy policy(NetworkId networkId) {
        DockRecord record = this.owners.get(networkId);
        return record == null ? LogicDockPolicy.NONE : record.policy();
    }

    public boolean isOccupiedByOther(NetworkId networkId, GlobalPos position) {
        DockRecord record = this.owners.get(networkId);
        return record != null && !record.position().equals(position);
    }

    public boolean claim(NetworkId networkId, GlobalPos position, LogicDockPolicy policy) {
        DockRecord existing = this.owners.get(networkId);
        if (existing != null) {
            if (!existing.position().equals(position)) return false;
        }
        LogicDockPolicy next = policy == null ? LogicDockPolicy.NONE : policy;
        DockRecord replacement = new DockRecord(position, next);
        if (!replacement.equals(existing)) {
            this.owners.put(networkId, replacement);
            setDirty();
        }
        return true;
    }

    public void updatePolicy(NetworkId networkId, LogicDockPolicy policy) {
        DockRecord existing = this.owners.get(networkId);
        if (existing == null) return;
        LogicDockPolicy next = policy == null ? LogicDockPolicy.NONE : policy;
        if (existing.policy().equals(next)) return;
        this.owners.put(networkId, new DockRecord(existing.position(), next));
        setDirty();
    }

    public void release(NetworkId networkId, GlobalPos position) {
        DockRecord existing = this.owners.get(networkId);
        if (existing != null && existing.position().equals(position) && this.owners.remove(networkId, existing)) {
            setDirty();
        }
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
            GlobalPos position = GlobalPos.of(dimension, BlockPos.of(entry.getLong("Pos")));
            LogicDockPolicy policy = entry.contains("Policy", Tag.TAG_COMPOUND)
                    ? loadPolicy(entry.getCompound("Policy")) : LogicDockPolicy.NONE;
            data.owners.put(new NetworkId(entry.getUUID("Id")), new DockRecord(position, policy));
        }
        return data;
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag entries = new ListTag();
        this.owners.forEach((networkId, record) -> {
            CompoundTag entry = new CompoundTag();
            entry.putUUID("Id", networkId.value());
            entry.putString("Dimension", record.position().dimension().location().toString());
            entry.putLong("Pos", record.position().pos().asLong());
            entry.put("Policy", savePolicy(record.policy()));
            entries.add(entry);
        });
        tag.put("Docks", entries);
        return tag;
    }

    private static CompoundTag savePolicy(LogicDockPolicy policy) {
        CompoundTag tag = new CompoundTag();
        tag.putInt("DisplayMask", policy.displayMask());
        tag.putInt("TargetingMask", policy.targetingMask());
        tag.putBoolean("AllowlistWhitelist", policy.allowlistWhitelist());
        tag.put("PlayerNames", stringList(policy.playerNames()));
        tag.put("StructureNames", stringList(policy.structureNames()));
        ListTag ids = new ListTag();
        policy.structureIds().forEach(id -> ids.add(StringTag.valueOf(id.toString())));
        tag.put("StructureIds", ids);
        return tag;
    }

    private static LogicDockPolicy loadPolicy(CompoundTag tag) {
        return new LogicDockPolicy(
                tag.getInt("DisplayMask"),
                tag.getInt("TargetingMask"),
                tag.getBoolean("AllowlistWhitelist"),
                new java.util.HashSet<>(readStrings(tag.getList("PlayerNames", Tag.TAG_STRING))),
                new java.util.HashSet<>(readStrings(tag.getList("StructureNames", Tag.TAG_STRING))),
                readUuids(tag.getList("StructureIds", Tag.TAG_STRING)));
    }

    private static ListTag stringList(Iterable<String> values) {
        ListTag list = new ListTag();
        for (String value : values) list.add(StringTag.valueOf(value));
        return list;
    }

    private static List<String> readStrings(ListTag list) {
        java.util.ArrayList<String> values = new java.util.ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) values.add(list.getString(i));
        return List.copyOf(values);
    }

    private static java.util.Set<java.util.UUID> readUuids(ListTag list) {
        java.util.LinkedHashSet<java.util.UUID> ids = new java.util.LinkedHashSet<>();
        for (int i = 0; i < list.size(); i++) {
            try {
                ids.add(java.util.UUID.fromString(list.getString(i)));
            } catch (IllegalArgumentException ignored) {
                // Повреждённая запись UUID пропускается.
            }
        }
        return java.util.Set.copyOf(ids);
    }

    public record DockRecord(GlobalPos position, LogicDockPolicy policy) {
        public DockRecord {
            if (position == null) throw new IllegalArgumentException("Dock position is required");
            if (policy == null) throw new IllegalArgumentException("Dock policy is required");
        }
    }
}
