package com.electroradar.radar.dock;

import com.electroradar.ElectroRadar;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;

/** Server-to-client snapshot used to open the configuration screen of a filter card. */
public record CardOpenPayload(
        InteractionHand hand,
        RadarFilterCardItem.Kind kind,
        int mask,
        boolean whitelist,
        List<String> players,
        List<String> structures,
        List<String> onlinePlayers
) implements CustomPacketPayload {
    public static final Type<CardOpenPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ElectroRadar.MOD_ID, "card_open"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CardOpenPayload> STREAM_CODEC =
            StreamCodec.of(CardOpenPayload::write, CardOpenPayload::read);

    public CardOpenPayload {
        players = List.copyOf(players);
        structures = List.copyOf(structures);
        onlinePlayers = List.copyOf(onlinePlayers);
    }

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }

    private static void write(RegistryFriendlyByteBuf buffer, CardOpenPayload payload) {
        buffer.writeEnum(payload.hand);
        buffer.writeEnum(payload.kind);
        buffer.writeVarInt(payload.mask);
        buffer.writeBoolean(payload.whitelist);
        writeStrings(buffer, payload.players);
        writeStrings(buffer, payload.structures);
        writeStrings(buffer, payload.onlinePlayers);
    }

    private static CardOpenPayload read(RegistryFriendlyByteBuf buffer) {
        return new CardOpenPayload(
                buffer.readEnum(InteractionHand.class),
                buffer.readEnum(RadarFilterCardItem.Kind.class),
                buffer.readVarInt(),
                buffer.readBoolean(),
                readStrings(buffer),
                readStrings(buffer),
                readStrings(buffer));
    }

    static void writeStrings(RegistryFriendlyByteBuf buffer, List<String> values) {
        List<String> safe = values == null ? List.of() : values.stream().limit(1024).toList();
        buffer.writeVarInt(safe.size());
        for (String value : safe) {
            buffer.writeUtf(value == null ? "" : value, LogicDockPolicy.MAX_NAME_LENGTH);
        }
    }

    static List<String> readStrings(RegistryFriendlyByteBuf buffer) {
        int count = Math.min(buffer.readVarInt(), 1024);
        ArrayList<String> values = new ArrayList<>(count);
        for (int i = 0; i < count; i++) {
            values.add(buffer.readUtf(LogicDockPolicy.MAX_NAME_LENGTH));
        }
        return List.copyOf(values);
    }
}
