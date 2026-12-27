package com.electroradar.radar.dock;

import java.util.LinkedHashSet;
import java.util.List;
import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;

/** Three fixed card slots of a Logic Dock: targeting, display and allowlist. */
public final class LogicDockCardInventory {
    public static final int SLOT_COUNT = 3;
    public static final int TARGETING_SLOT = 0;
    public static final int DISPLAY_SLOT = 1;
    public static final int ALLOWLIST_SLOT = 2;

    private final ItemStack[] cards = {ItemStack.EMPTY, ItemStack.EMPTY, ItemStack.EMPTY};

    public boolean insert(RadarFilterCardItem.Kind kind, ItemStack held, Player player) {
        int slot = slot(kind);
        if (!this.cards[slot].isEmpty()) return false;
        this.cards[slot] = held.copyWithCount(1);
        if (!player.getAbilities().instabuild) held.shrink(1);
        return true;
    }

    public ItemStack extract(int requestedSlot) {
        int slot = validSlot(requestedSlot) && !this.cards[requestedSlot].isEmpty()
                ? requestedSlot : firstOccupiedSlot();
        return slot < 0 ? ItemStack.EMPTY : removeExact(slot);
    }

    public ItemStack removeExact(int slot) {
        if (!validSlot(slot) || this.cards[slot].isEmpty()) return ItemStack.EMPTY;
        ItemStack extracted = this.cards[slot];
        this.cards[slot] = ItemStack.EMPTY;
        return extracted;
    }

    public boolean hasCard(int slot) {
        return validSlot(slot) && !this.cards[slot].isEmpty();
    }

    public int presenceMask() {
        int mask = 0;
        for (int slot = 0; slot < SLOT_COUNT; slot++) {
            if (!this.cards[slot].isEmpty()) mask |= 1 << slot;
        }
        return mask;
    }

    public void read(CompoundTag tag, HolderLookup.Provider registries) {
        for (int slot = 0; slot < this.cards.length; slot++) {
            this.cards[slot] = tag.contains("Card" + slot)
                    ? ItemStack.parseOptional(registries, tag.getCompound("Card" + slot))
                    : ItemStack.EMPTY;
        }
    }

    public void write(CompoundTag tag, HolderLookup.Provider registries) {
        for (int slot = 0; slot < this.cards.length; slot++) {
            if (!this.cards[slot].isEmpty()) {
                tag.put("Card" + slot, this.cards[slot].save(registries));
            }
        }
    }

    public LogicDockPolicy policy() {
        int displayMask = TargetCategoryMask.DISPLAY_MASK;
        int targetingMask = 0;
        boolean whitelist = true;
        List<String> players = List.of();
        List<String> structures = List.of();

        if (this.cards[DISPLAY_SLOT].getItem() instanceof RadarFilterCardItem card
                && card.kind() == RadarFilterCardItem.Kind.DISPLAY) {
            displayMask = RadarFilterCardItem.effectiveDisplayMask(this.cards[DISPLAY_SLOT]);
        }
        if (this.cards[TARGETING_SLOT].getItem() instanceof RadarFilterCardItem card
                && card.kind() == RadarFilterCardItem.Kind.TARGETING) {
            targetingMask = RadarFilterCardItem.effectiveTargetingMask(this.cards[TARGETING_SLOT]);
        }
        if (this.cards[ALLOWLIST_SLOT].getItem() instanceof RadarFilterCardItem card
                && card.kind() == RadarFilterCardItem.Kind.ALLOWLIST) {
            whitelist = RadarFilterCardItem.whitelistMode(this.cards[ALLOWLIST_SLOT],
                    RadarFilterCardItem.Kind.ALLOWLIST);
            players = RadarFilterCardItem.playerNames(this.cards[ALLOWLIST_SLOT]);
            structures = RadarFilterCardItem.structureNames(this.cards[ALLOWLIST_SLOT]);
        }
        return new LogicDockPolicy(displayMask, targetingMask, whitelist,
                new LinkedHashSet<>(players), new LinkedHashSet<>(structures));
    }

    public static int slot(RadarFilterCardItem.Kind kind) {
        return kind.ordinal();
    }

    private int firstOccupiedSlot() {
        for (int slot = 0; slot < this.cards.length; slot++) {
            if (!this.cards[slot].isEmpty()) return slot;
        }
        return -1;
    }

    private static boolean validSlot(int slot) {
        return slot >= 0 && slot < SLOT_COUNT;
    }
}
