package com.electroradar.radar.dock;

import com.electroradar.radar.network.TargetCategory;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import net.minecraft.ChatFormatting;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResultHolder;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.TooltipFlag;
import net.minecraft.world.item.component.CustomData;
import net.minecraft.world.level.Level;
import net.neoforged.neoforge.network.PacketDistributor;

/** Предмет карты фильтрации, настраиваемый в руке и вставляемый в соответствующий слот Logic Dock. */
public final class RadarFilterCardItem extends Item {
    public enum Kind {
        TARGETING,
        DISPLAY,
        ALLOWLIST
    }

    private static final String MASK_TAG = "electroradar_card_mask";
    private static final String WHITELIST_TAG = "electroradar_card_whitelist";
    private static final String PLAYERS_TAG = "electroradar_card_players";
    private static final String STRUCTURES_TAG = "electroradar_card_structures";
    public static final int MAX_NAMES = 1024;

    private final Kind kind;

    public RadarFilterCardItem(Kind kind, Properties properties) {
        super(properties);
        this.kind = kind;
    }

    public Kind kind() {
        return this.kind;
    }

    private static CompoundTag customTag(ItemStack stack) {
        return stack.getOrDefault(DataComponents.CUSTOM_DATA, CustomData.EMPTY).copyTag();
    }

    public static int filterMask(ItemStack stack, Kind kind) {
        int raw = customTag(stack).getInt(MASK_TAG);
        return kind == Kind.DISPLAY
                ? TargetCategoryMask.sanitizeDisplay(raw)
                : TargetCategoryMask.sanitizeTargeting(raw);
    }

    public static boolean whitelistMode(ItemStack stack, Kind kind) {
        CompoundTag tag = customTag(stack);
        if (tag.contains(WHITELIST_TAG)) return tag.getBoolean(WHITELIST_TAG);
        return kind != Kind.DISPLAY;
    }

    public static int effectiveMask(ItemStack stack, Kind kind) {
        int selected = filterMask(stack, kind);
        boolean whitelist = whitelistMode(stack, kind);
        if (kind == Kind.DISPLAY) {
            return whitelist ? selected : TargetCategoryMask.DISPLAY_MASK & ~selected;
        }
        if (kind == Kind.TARGETING) {
            return whitelist ? selected : TargetCategoryMask.TARGETING_MASK & ~selected;
        }
        return selected;
    }

    public static int configFingerprint(ItemStack stack, Kind kind) {
        return Objects.hash(kind, filterMask(stack, kind), whitelistMode(stack, kind),
                playerNames(stack), structureNames(stack));
    }

    public static int effectiveDisplayMask(ItemStack stack) {
        return effectiveMask(stack, Kind.DISPLAY);
    }

    public static int effectiveTargetingMask(ItemStack stack) {
        return effectiveMask(stack, Kind.TARGETING);
    }

    public static List<String> playerNames(ItemStack stack) {
        return readNames(customTag(stack), PLAYERS_TAG);
    }

    public static List<String> structureNames(ItemStack stack) {
        return readNames(customTag(stack), STRUCTURES_TAG);
    }

    public static void writeCategoryConfig(ItemStack stack, Kind kind, int mask, boolean whitelist) {
        int sanitized = kind == Kind.DISPLAY
                ? TargetCategoryMask.sanitizeDisplay(mask)
                : TargetCategoryMask.sanitizeTargeting(mask);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.putInt(MASK_TAG, sanitized);
            tag.putBoolean(WHITELIST_TAG, whitelist);
        });
    }

    public static void writeAllowlistConfig(ItemStack stack, boolean whitelist,
                                            List<String> players, List<String> structures) {
        List<String> sanitizedPlayers = sanitizeNames(players);
        List<String> sanitizedStructures = sanitizeNames(structures);
        int remaining = Math.max(0, MAX_NAMES - sanitizedPlayers.size());
        if (sanitizedStructures.size() > remaining) {
            sanitizedStructures = List.copyOf(sanitizedStructures.subList(0, remaining));
        }
        ListTag playerTags = nameList(sanitizedPlayers);
        ListTag structureTags = nameList(sanitizedStructures);
        CustomData.update(DataComponents.CUSTOM_DATA, stack, tag -> {
            tag.putBoolean(WHITELIST_TAG, whitelist);
            tag.put(PLAYERS_TAG, playerTags);
            tag.put(STRUCTURES_TAG, structureTags);
        });
    }

    public static List<String> sanitizeNames(Collection<String> raw) {
        LinkedHashMap<String, String> unique = new LinkedHashMap<>();
        if (raw != null) {
            for (String value : raw) {
                String name = LogicDockPolicy.sanitizeName(value);
                if (!name.isEmpty() && unique.size() < MAX_NAMES) {
                    unique.putIfAbsent(name.toLowerCase(Locale.ROOT), name);
                }
            }
        }
        return List.copyOf(unique.values());
    }

    private static List<String> readNames(CompoundTag tag, String key) {
        ListTag list = tag.getList(key, Tag.TAG_STRING);
        ArrayList<String> names = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            String name = LogicDockPolicy.sanitizeName(list.getString(i));
            if (!name.isEmpty()) names.add(name);
        }
        return List.copyOf(names);
    }

    private static ListTag nameList(List<String> names) {
        ListTag list = new ListTag();
        for (String name : names) list.add(StringTag.valueOf(name));
        return list;
    }

    @Override
    public InteractionResultHolder<ItemStack> use(Level level, Player player, InteractionHand hand) {
        ItemStack stack = player.getItemInHand(hand);
        if (!level.isClientSide && player instanceof ServerPlayer serverPlayer) {
            List<String> onlinePlayers = this.kind == Kind.ALLOWLIST
                    ? serverPlayer.getServer().getPlayerList().getPlayers().stream()
                            .map(online -> online.getGameProfile().getName())
                            .sorted(String.CASE_INSENSITIVE_ORDER)
                            .toList()
                    : List.of();
            PacketDistributor.sendToPlayer(serverPlayer, new CardOpenPayload(
                    hand,
                    this.kind,
                    filterMask(stack, this.kind),
                    whitelistMode(stack, this.kind),
                    configFingerprint(stack, this.kind),
                    playerNames(stack),
                    structureNames(stack),
                    onlinePlayers));
        }
        return InteractionResultHolder.sidedSuccess(stack, level.isClientSide());
    }

    @Override
    public void appendHoverText(ItemStack stack, TooltipContext context, List<Component> tooltip, TooltipFlag flag) {
        super.appendHoverText(stack, context, tooltip, flag);
        if (this.kind == Kind.ALLOWLIST) {
            boolean whitelist = whitelistMode(stack, this.kind);
            tooltip.add(Component.translatable(whitelist
                    ? "item.electroradar.card.mode.protect"
                    : "item.electroradar.card.mode.force").withStyle(ChatFormatting.GOLD));
            tooltip.add(Component.translatable("item.electroradar.card.allowlist.summary",
                    playerNames(stack).size(), structureNames(stack).size()).withStyle(ChatFormatting.GRAY));
            return;
        }
        boolean whitelist = whitelistMode(stack, this.kind);
        tooltip.add(Component.translatable(whitelist
                ? "item.electroradar.card.mode.whitelist"
                : "item.electroradar.card.mode.blacklist").withStyle(ChatFormatting.GOLD));
        tooltip.add(categorySummary(effectiveMask(stack, this.kind), this.kind).withStyle(ChatFormatting.GRAY));
    }

    private static MutableComponent categorySummary(int mask, Kind kind) {
        List<TargetCategory> known = kind == Kind.DISPLAY
                ? TargetCategoryMask.DISPLAY_CATEGORIES
                : TargetCategoryMask.TARGETING_CATEGORIES;
        int knownMask = kind == Kind.DISPLAY
                ? TargetCategoryMask.DISPLAY_MASK
                : TargetCategoryMask.TARGETING_MASK;
        if ((mask & knownMask) == knownMask) {
            return Component.translatable("item.electroradar.card.categories.all");
        }
        MutableComponent line = Component.empty();
        boolean first = true;
        for (TargetCategory category : known) {
            if (!TargetCategoryMask.enabled(mask, category)) continue;
            if (!first) line.append(Component.literal(", "));
            line.append(Component.translatable(TargetCategoryMask.translationKey(category)));
            first = false;
        }
        if (first) return Component.translatable("item.electroradar.card.categories.none");
        return Component.translatable("item.electroradar.card.categories", line);
    }
}
