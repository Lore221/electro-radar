package com.electroradar.radar.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electroradar.radar.network.NetworkId;
import com.electroradar.radar.network.TargetCategory;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import net.minecraft.SharedConstants;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.level.Level;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class LogicDockBindingsTest {
    private static final ResourceKey<Level> OVERWORLD = ResourceKey.create(Registries.DIMENSION,
            ResourceLocation.withDefaultNamespace("overworld"));

    @BeforeAll
    static void bootstrap() {
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    @Test
    void oneDockPerNetworkOwnershipIsExclusiveAndReleasable() {
        LogicDockBindings bindings = new LogicDockBindings();
        NetworkId network = new NetworkId(new UUID(0, 1));
        GlobalPos first = GlobalPos.of(OVERWORLD, new BlockPos(1, 64, 1));
        GlobalPos second = GlobalPos.of(OVERWORLD, new BlockPos(2, 64, 2));

        assertTrue(bindings.claim(network, first, LogicDockPolicy.NONE));
        assertTrue(bindings.claim(network, first, LogicDockPolicy.NONE), "same position may re-claim");
        assertTrue(bindings.isOccupiedByOther(network, second));
        assertFalse(bindings.claim(network, second, LogicDockPolicy.NONE));
        assertEquals(first, bindings.owner(network).orElseThrow());

        bindings.release(network, second);
        assertFalse(bindings.owner(network).isEmpty(), "wrong position must not release");
        bindings.release(network, first);
        assertTrue(bindings.owner(network).isEmpty());
        assertTrue(bindings.claim(network, second, LogicDockPolicy.NONE));
    }

    @Test
    void ownershipAndPolicySurviveSaveAndLoad() {
        LogicDockBindings bindings = new LogicDockBindings();
        NetworkId network = new NetworkId(new UUID(0, 7));
        GlobalPos position = GlobalPos.of(OVERWORLD, new BlockPos(10, 70, -30));
        UUID shipId = new UUID(0, 99);
        LogicDockPolicy policy = new LogicDockPolicy(
                TargetCategoryMask.DISPLAY_MASK & ~TargetCategoryMask.bit(TargetCategory.PLAYER),
                TargetCategoryMask.bit(TargetCategory.HOSTILE_MOB),
                false,
                Set.of("Alice"),
                Set.of("The Ship", shipId.toString()));
        bindings.claim(network, position, policy);

        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        CompoundTag saved = bindings.save(new CompoundTag(), registries);
        LogicDockBindings loaded = LogicDockBindings.load(saved, registries);
        assertEquals(position, loaded.owner(network).orElseThrow());
        assertEquals(policy, loaded.policy(network));
        assertTrue(loaded.policy(network).structureIds().contains(shipId));
        assertTrue(loaded.isOccupiedByOther(network, GlobalPos.of(OVERWORLD, new BlockPos(11, 70, -30))));
    }

    @Test
    void policyUpdatePersistsOnlyForOwnedDock() {
        LogicDockBindings bindings = new LogicDockBindings();
        NetworkId network = new NetworkId(new UUID(0, 12));
        NetworkId other = new NetworkId(new UUID(0, 13));
        GlobalPos position = GlobalPos.of(OVERWORLD, new BlockPos(3, 64, 3));
        bindings.claim(network, position, LogicDockPolicy.NONE);
        LogicDockPolicy updated = new LogicDockPolicy(TargetCategoryMask.DISPLAY_MASK,
                TargetCategoryMask.bit(TargetCategory.PLAYER), true, Set.of(), Set.of());

        bindings.updatePolicy(network, updated);
        bindings.updatePolicy(other, updated);
        assertEquals(updated, bindings.policy(network));
        assertEquals(LogicDockPolicy.NONE, bindings.policy(other));
    }
}
