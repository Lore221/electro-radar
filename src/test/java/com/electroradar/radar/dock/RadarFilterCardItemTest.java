package com.electroradar.radar.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.electroradar.radar.network.TargetCategory;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.item.ItemStack;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class RadarFilterCardItemTest {
    @BeforeAll
    static void bootstrap() {
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static ItemStack card(RadarFilterCardItem.Kind kind) {
        // Card helpers only read/write ItemStack custom data, so a vanilla stack exercises the same code.
        return new ItemStack(net.minecraft.world.item.Items.PAPER);
    }

    @Test
    void freshDisplayCardShowsAllCategories() {
        ItemStack stack = card(RadarFilterCardItem.Kind.DISPLAY);
        assertFalse(RadarFilterCardItem.whitelistMode(stack, RadarFilterCardItem.Kind.DISPLAY));
        assertEquals(TargetCategoryMask.DISPLAY_MASK, RadarFilterCardItem.effectiveDisplayMask(stack));
    }

    @Test
    void freshTargetingCardEnablesNoCategories() {
        ItemStack stack = card(RadarFilterCardItem.Kind.TARGETING);
        assertTrue(RadarFilterCardItem.whitelistMode(stack, RadarFilterCardItem.Kind.TARGETING));
        assertEquals(0, RadarFilterCardItem.effectiveTargetingMask(stack));
    }

    @Test
    void categoryCardRoundTripsBothModesAndSanitizesMask() {
        ItemStack stack = card(RadarFilterCardItem.Kind.DISPLAY);
        int players = TargetCategoryMask.bit(TargetCategory.PLAYER);
        RadarFilterCardItem.writeCategoryConfig(stack, RadarFilterCardItem.Kind.DISPLAY, players, true);
        assertEquals(players, RadarFilterCardItem.filterMask(stack, RadarFilterCardItem.Kind.DISPLAY));
        assertEquals(players, RadarFilterCardItem.effectiveDisplayMask(stack));
        assertTrue(RadarFilterCardItem.whitelistMode(stack, RadarFilterCardItem.Kind.DISPLAY));

        RadarFilterCardItem.writeCategoryConfig(stack, RadarFilterCardItem.Kind.DISPLAY, players, false);
        assertFalse(RadarFilterCardItem.whitelistMode(stack, RadarFilterCardItem.Kind.DISPLAY));
        assertEquals(TargetCategoryMask.DISPLAY_MASK & ~players, RadarFilterCardItem.effectiveDisplayMask(stack));

        RadarFilterCardItem.writeCategoryConfig(stack, RadarFilterCardItem.Kind.TARGETING,
                TargetCategoryMask.DISPLAY_MASK, false);
        assertEquals(TargetCategoryMask.TARGETING_MASK,
                RadarFilterCardItem.filterMask(stack, RadarFilterCardItem.Kind.TARGETING));
        assertEquals(0, RadarFilterCardItem.effectiveTargetingMask(stack));
    }

    @Test
    void allowlistCardStoresSanitizedNamesAndMode() {
        ItemStack stack = card(RadarFilterCardItem.Kind.ALLOWLIST);
        assertTrue(RadarFilterCardItem.whitelistMode(stack, RadarFilterCardItem.Kind.ALLOWLIST));
        RadarFilterCardItem.writeAllowlistConfig(stack, false,
                List.of(" Alice ", "alice", "", "Bob"), List.of("Ship\tOne", "  "));
        assertFalse(RadarFilterCardItem.whitelistMode(stack, RadarFilterCardItem.Kind.ALLOWLIST));
        assertEquals(List.of("Alice", "Bob"), RadarFilterCardItem.playerNames(stack));
        assertEquals(List.of("Ship One"), RadarFilterCardItem.structureNames(stack));
    }

    @Test
    void emptyInventoryUsesDefaultsAndExtractFailsCleanly() {
        LogicDockCardInventory inventory = new LogicDockCardInventory();
        assertEquals(LogicDockPolicy.NONE, inventory.policy());
        assertEquals(0, inventory.presenceMask());
        assertFalse(inventory.hasCard(LogicDockCardInventory.DISPLAY_SLOT));
        assertTrue(inventory.extract(LogicDockCardInventory.TARGETING_SLOT).isEmpty());
        assertTrue(inventory.extract(99).isEmpty());
    }

    @Test
    void categoryBitsAndCardSlotsHaveStableExplicitValues() {
        assertEquals(1, TargetCategoryMask.bit(TargetCategory.PROJECTILE));
        assertEquals(2, TargetCategoryMask.bit(TargetCategory.SHELL));
        assertEquals(4, TargetCategoryMask.bit(TargetCategory.PLAYER));
        assertEquals(8, TargetCategoryMask.bit(TargetCategory.HOSTILE_MOB));
        assertEquals(16, TargetCategoryMask.bit(TargetCategory.PASSIVE_MOB));
        assertEquals(32, TargetCategoryMask.bit(TargetCategory.MOVING_STRUCTURE));
        assertEquals(64, TargetCategoryMask.bit(TargetCategory.OTHER));
        assertEquals(LogicDockCardInventory.TARGETING_SLOT,
                LogicDockCardInventory.slot(RadarFilterCardItem.Kind.TARGETING));
        assertEquals(LogicDockCardInventory.DISPLAY_SLOT,
                LogicDockCardInventory.slot(RadarFilterCardItem.Kind.DISPLAY));
        assertEquals(LogicDockCardInventory.ALLOWLIST_SLOT,
                LogicDockCardInventory.slot(RadarFilterCardItem.Kind.ALLOWLIST));
    }

}
