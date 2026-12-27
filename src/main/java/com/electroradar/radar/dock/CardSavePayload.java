package com.electroradar.radar.dock;

import com.electroradar.ElectroRadar;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;

/** Client-to-server save of the configuration shown in a filter card screen. */
public record CardSavePayload(
        InteractionHand hand,
        RadarFilterCardItem.Kind kind,
        int mask,
        boolean whitelist,
        List<String> players,
        List<String> structures
) implements CustomPacketPayload {
    public static final Type<CardSavePayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ElectroRadar.MOD_ID, "card_save"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CardSavePayload> STREAM_CODEC =
            StreamCodec.of(CardSavePayload::write, CardSavePayload::read);

    public CardSavePayload {
        players = List.copyOf(players);
        structures = List.copyOf(structures);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void write(RegistryFriendlyByteBuf buffer, CardSavePayload payload) {
        buffer.writeEnum(payload.hand);
        buffer.writeEnum(payload.kind);
        buffer.writeVarInt(payload.mask);
        buffer.writeBoolean(payload.whitelist);
        CardOpenPayload.writeStrings(buffer, payload.players);
        CardOpenPayload.writeStrings(buffer, payload.structures);
    }

    private static CardSavePayload read(RegistryFriendlyByteBuf buffer) {
        return new CardSavePayload(
                buffer.readEnum(InteractionHand.class),
                buffer.readEnum(RadarFilterCardItem.Kind.class),
                buffer.readVarInt(),
                buffer.readBoolean(),
                CardOpenPayload.readStrings(buffer),
                CardOpenPayload.readStrings(buffer));
    }
}
