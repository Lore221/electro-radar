package com.electroradar.radar.dock;

import com.electroradar.ElectroRadar;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.InteractionHand;

/** Серверный снимок, открывающий экран настройки карты фильтрации. */
public record CardOpenPayload(
        InteractionHand hand,
        RadarFilterCardItem.Kind kind,
        int mask,
        boolean whitelist,
        int fingerprint,
        List<String> players,
        List<String> structures,
        List<String> onlinePlayers
) implements CustomPacketPayload {
    public static final Type<CardOpenPayload> TYPE = new Type<>(
            ResourceLocation.fromNamespaceAndPath(ElectroRadar.MOD_ID, "card_open"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CardOpenPayload> STREAM_CODEC =
            StreamCodec.of(CardOpenPayload::write, CardOpenPayload::read);
    public static final int MAX_NAMES = RadarFilterCardItem.MAX_NAMES;
    public static final int MAX_STRING_BYTES = 256 * 1024;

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
        buffer.writeInt(payload.fingerprint);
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
                buffer.readInt(),
                readStrings(buffer),
                readStrings(buffer),
                readStrings(buffer));
    }

    static void writeStrings(RegistryFriendlyByteBuf buffer, List<String> values) {
        List<String> safe = values == null ? List.of() : values.stream()
                .filter(Objects::nonNull)
                .map(LogicDockPolicy::sanitizeName)
                .filter(value -> !value.isEmpty())
                .limit(MAX_NAMES)
                .toList();
        int totalBytes = 0;
        for (String value : safe) {
            int bytes = value.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_STRING_BYTES || totalBytes + bytes > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("String list exceeds byte budget");
            }
            totalBytes += bytes;
        }
        buffer.writeVarInt(safe.size());
        for (String value : safe) {
            buffer.writeUtf(value, LogicDockPolicy.MAX_NAME_LENGTH);
        }
    }

    static List<String> readStrings(RegistryFriendlyByteBuf buffer) {
        int count = buffer.readVarInt();
        if (count < 0 || count > MAX_NAMES) {
            throw new IllegalArgumentException("Invalid string list size: " + count);
        }
        ArrayList<String> values = new ArrayList<>(count);
        int total = 0;
        for (int i = 0; i < count; i++) {
            String value = buffer.readUtf(LogicDockPolicy.MAX_NAME_LENGTH);
            int bytes = value.getBytes(StandardCharsets.UTF_8).length;
            if (bytes > MAX_STRING_BYTES || total + bytes > MAX_STRING_BYTES) {
                throw new IllegalArgumentException("String list exceeds byte budget");
            }
            total += bytes;
            values.add(value);
        }
        return List.copyOf(values);
    }
}
