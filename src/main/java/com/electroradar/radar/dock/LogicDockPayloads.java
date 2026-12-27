package com.electroradar.radar.dock;

import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.item.ItemStack;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.loading.FMLEnvironment;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;
import net.neoforged.neoforge.network.handling.IPayloadContext;
import net.neoforged.neoforge.network.registration.PayloadRegistrar;

/** Пакеты настройки карт: сохранение от клиента и пустой клиентский обработчик на сервере. */
public final class LogicDockPayloads {
    public static final String PROTOCOL_VERSION = "1";

    private LogicDockPayloads() {
    }

    public static void register(RegisterPayloadHandlersEvent event) {
        PayloadRegistrar registrar = event.registrar(PROTOCOL_VERSION);
        registrar.playToServer(CardSavePayload.TYPE, CardSavePayload.STREAM_CODEC, LogicDockPayloads::handleSave);
        if (FMLEnvironment.dist == Dist.DEDICATED_SERVER) {
            registrar.playToClient(CardOpenPayload.TYPE, CardOpenPayload.STREAM_CODEC, (payload, context) -> { });
        }
    }

    private static void handleSave(CardSavePayload payload, IPayloadContext context) {
        if (!(context.player() instanceof ServerPlayer player)) return;
        context.enqueueWork(() -> {
            ItemStack stack = player.getItemInHand(payload.hand());
            if (!(stack.getItem() instanceof RadarFilterCardItem card) || card.kind() != payload.kind()) return;
            if (RadarFilterCardItem.configFingerprint(stack, card.kind()) != payload.fingerprint()) return;
            if (card.kind() == RadarFilterCardItem.Kind.ALLOWLIST) {
                RadarFilterCardItem.writeAllowlistConfig(stack, payload.whitelist(),
                        payload.players(), payload.structures());
            } else {
                RadarFilterCardItem.writeCategoryConfig(stack, card.kind(), payload.mask(), payload.whitelist());
            }
            player.inventoryMenu.broadcastChanges();
            if (player.containerMenu != player.inventoryMenu) player.containerMenu.broadcastChanges();
        });
    }
}
