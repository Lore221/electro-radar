package com.electroradar.radar.dock;

import com.electroradar.ElectroRadar;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.item.Item;
import net.minecraft.world.level.block.entity.BlockEntityType;
import net.minecraft.world.level.block.state.BlockBehaviour;
import net.minecraft.world.level.material.MapColor;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.neoforge.registries.DeferredBlock;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

/** Registrations of the Logic Dock block, block entity and the three filter cards. */
public final class LogicDockContent {
    private static final DeferredRegister.Blocks BLOCKS = DeferredRegister.createBlocks(ElectroRadar.MOD_ID);
    private static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ElectroRadar.MOD_ID);
    private static final DeferredRegister<BlockEntityType<?>> BLOCK_ENTITIES =
            DeferredRegister.create(Registries.BLOCK_ENTITY_TYPE, ElectroRadar.MOD_ID);

    public static final DeferredBlock<LogicDockBlock> LOGIC_DOCK = BLOCKS.registerBlock(
            "logic_dock", LogicDockBlock::new,
            BlockBehaviour.Properties.of().mapColor(MapColor.METAL).strength(1.5F)
                    .requiresCorrectToolForDrops().noOcclusion());
    public static final DeferredItem<LogicDockItem> LOGIC_DOCK_ITEM = ITEMS.register(
            "logic_dock", () -> new LogicDockItem(LOGIC_DOCK.get(), new Item.Properties()));
    public static final DeferredItem<RadarFilterCardItem> TARGETING_CARD = ITEMS.register(
            "targeting_card", () -> new RadarFilterCardItem(RadarFilterCardItem.Kind.TARGETING,
                    new Item.Properties().stacksTo(1)));
    public static final DeferredItem<RadarFilterCardItem> DISPLAY_CARD = ITEMS.register(
            "display_card", () -> new RadarFilterCardItem(RadarFilterCardItem.Kind.DISPLAY,
                    new Item.Properties().stacksTo(1)));
    public static final DeferredItem<RadarFilterCardItem> ALLOWLIST_CARD = ITEMS.register(
            "allowlist_card", () -> new RadarFilterCardItem(RadarFilterCardItem.Kind.ALLOWLIST,
                    new Item.Properties().stacksTo(1)));
    public static final DeferredHolder<BlockEntityType<?>, BlockEntityType<LogicDockBlockEntity>> LOGIC_DOCK_ENTITY =
            BLOCK_ENTITIES.register("logic_dock", () -> BlockEntityType.Builder
                    .of(LogicDockBlockEntity::new, LOGIC_DOCK.get()).build(null));

    private LogicDockContent() {
    }

    public static void register(IEventBus bus) {
        BLOCKS.register(bus);
        ITEMS.register(bus);
        BLOCK_ENTITIES.register(bus);
    }
}
