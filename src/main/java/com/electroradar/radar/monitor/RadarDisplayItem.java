package com.electroradar.radar.monitor;

import com.electroradar.radar.network.NetworkBoundBlockItem;
import com.electroradar.radar.network.NetworkId;
import com.electroradar.radar.network.NetworkKind;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.entity.BlockEntity;

/**
 * Сетевой предмет монитора добавляет только создание идентичности физической панели.
 * Привязка по ПКМ, outline и порядок переноса NetworkId принадлежат общему классу.
 */
public final class RadarDisplayItem extends NetworkBoundBlockItem {
    public RadarDisplayItem(Block block, Properties properties) {
        super(block, properties, "message.electroradar.monitor.bound");
    }

    /** Вызывается общим предметом только после успешной установки на сервере. */
    @Override protected boolean acceptsBinding(NetworkKind kind) {
        return kind == NetworkKind.RADAR
                || kind == NetworkKind.SIMPLE_RADAR;
    }

    @Override
    protected void initializePlacedBlock(BlockEntity placed, NetworkId networkId) {
        if (placed instanceof RadarDisplayBlockEntity display) {
            display.initializeStandalone(networkId);
        }
    }
}
