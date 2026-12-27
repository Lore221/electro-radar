package com.electroradar.client.dock;

import com.electroradar.ElectroRadar;
import com.electroradar.radar.dock.CardOpenPayload;
import com.electroradar.radar.dock.LogicDockContent;
import com.electroradar.radar.dock.RadarFilterCardItem;
import net.minecraft.client.Minecraft;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.EntityRenderersEvent;
import net.neoforged.neoforge.client.event.ModelEvent;
import net.neoforged.neoforge.network.event.RegisterPayloadHandlersEvent;

/** Client-side registration for Logic Dock rendering and filter-card screens. */
@EventBusSubscriber(modid = ElectroRadar.MOD_ID, value = Dist.CLIENT)
public final class LogicDockClientEvents {
    private LogicDockClientEvents() {
    }

    @SubscribeEvent
    public static void registerPayloads(RegisterPayloadHandlersEvent event) {
        event.registrar("1").playToClient(CardOpenPayload.TYPE, CardOpenPayload.STREAM_CODEC,
                (payload, context) -> context.enqueueWork(() -> openScreen(payload)));
    }

    private static void openScreen(CardOpenPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (payload.kind() == RadarFilterCardItem.Kind.ALLOWLIST) {
            minecraft.setScreen(new AllowlistCardScreen(payload));
        } else {
            minecraft.setScreen(new CategoryCardScreen(payload));
        }
    }

    @SubscribeEvent
    public static void registerRenderers(EntityRenderersEvent.RegisterRenderers event) {
        event.registerBlockEntityRenderer(LogicDockContent.LOGIC_DOCK_ENTITY.get(), LogicDockRenderer::new);
    }

    @SubscribeEvent
    public static void registerAdditionalModels(ModelEvent.RegisterAdditional event) {
        LogicDockRenderer.registerAdditionalModels(event);
    }
}
