package com.electroradar.radar.dock;

import com.electroradar.radar.network.NetworkBoundBlockItem;
import com.electroradar.radar.network.NetworkId;
import com.electroradar.radar.network.NetworkItemBinding;
import com.electroradar.radar.network.NetworkKind;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.context.BlockPlaceContext;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

/** Предмет Logic Dock; заранее привязанный предмет не даёт поставить второй док в занятую сеть. */
public final class LogicDockItem extends NetworkBoundBlockItem {
    public LogicDockItem(Block block, Properties properties) {
        super(block, properties, "message.electroradar.logic_dock.bound");
    }

    @Override
    protected boolean acceptsBinding(NetworkKind kind) {
        return kind == NetworkKind.RADAR || kind == NetworkKind.SIMPLE_RADAR;
    }

    @Override
    public InteractionResult place(BlockPlaceContext context) {
        NetworkId copied = NetworkItemBinding.read(context.getItemInHand());
        if (copied != null && context.getLevel() instanceof ServerLevel world) {
            BlockPos placementPos = context.getClickedPos();
            GlobalPos target = GlobalPos.of(world.dimension(), placementPos);
            if (LogicDockBindings.forServer(world.getServer()).isOccupiedByOther(copied, target)) {
                Player player = context.getPlayer();
                if (player != null) {
                    player.displayClientMessage(Component.translatable(
                            "message.electroradar.logic_dock.network_occupied"), true);
                }
                return InteractionResult.FAIL;
            }
        }
        return super.place(context);
    }

    @Override
    protected void initializePlacedBlock(BlockEntity placed, NetworkId networkId) {
        if (networkId != null && placed instanceof LogicDockBlockEntity dock) {
            if (!dock.reconfigureNetwork(networkId)) {
                // The network became occupied between the pre-check and placement; keep the block unbound.
                dock.reconfigureNetwork(null);
            }
        }
    }
}
