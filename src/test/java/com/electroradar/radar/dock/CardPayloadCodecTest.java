package com.electroradar.radar.dock;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import io.netty.buffer.Unpooled;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import net.minecraft.SharedConstants;
import net.minecraft.core.RegistryAccess;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.server.Bootstrap;
import net.minecraft.world.InteractionHand;
import net.neoforged.fml.loading.LoadingModList;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;

class CardPayloadCodecTest {
    @BeforeAll
    static void bootstrap() {
        LoadingModList.of(List.of(), List.of(), List.of(), List.of(), Map.of());
        SharedConstants.tryDetectVersion();
        Bootstrap.bootStrap();
    }

    private static RegistryFriendlyByteBuf buffer() {
        RegistryAccess registries = RegistryAccess.fromRegistryOfRegistries(BuiltInRegistries.REGISTRY);
        return new RegistryFriendlyByteBuf(Unpooled.buffer(), registries);
    }

    @Test
    void openPayloadRoundTripsMultibyteNamesAndSanitizesInput() {
        CardOpenPayload payload = new CardOpenPayload(
                InteractionHand.MAIN_HAND,
                RadarFilterCardItem.Kind.ALLOWLIST,
                TargetCategoryMask.TARGETING_MASK,
                false,
                123456,
                Arrays.asList(" Alice ", "", "Игрок\tМира", "x".repeat(80)),
                List.of("Корабль"),
                List.of("Bob", "Алиса"));
        RegistryFriendlyByteBuf buffer = buffer();
        try {
            CardOpenPayload.STREAM_CODEC.encode(buffer, payload);
            CardOpenPayload decoded = CardOpenPayload.STREAM_CODEC.decode(buffer);
            assertEquals(InteractionHand.MAIN_HAND, decoded.hand());
            assertEquals(RadarFilterCardItem.Kind.ALLOWLIST, decoded.kind());
            assertEquals(TargetCategoryMask.TARGETING_MASK, decoded.mask());
            assertEquals(123456, decoded.fingerprint());
            assertEquals(List.of("Alice", "Игрок Мира", "x".repeat(64)), decoded.players());
            assertEquals(List.of("Корабль"), decoded.structures());
            assertEquals(List.of("Bob", "Алиса"), decoded.onlinePlayers());
        } finally {
            buffer.release();
        }
    }

    @Test
    void savePayloadRoundTripsLists() {
        CardSavePayload payload = new CardSavePayload(
                InteractionHand.OFF_HAND,
                RadarFilterCardItem.Kind.ALLOWLIST,
                0,
                true,
                99,
                List.of("Player"),
                List.of("a".repeat(1000)));
        RegistryFriendlyByteBuf buffer = buffer();
        try {
            CardSavePayload.STREAM_CODEC.encode(buffer, payload);
            CardSavePayload decoded = CardSavePayload.STREAM_CODEC.decode(buffer);
            assertEquals(payload.kind(), decoded.kind());
            assertEquals(payload.hand(), decoded.hand());
            assertEquals(payload.whitelist(), decoded.whitelist());
            assertEquals(payload.fingerprint(), decoded.fingerprint());
            assertEquals(payload.players(), decoded.players());
            assertEquals(List.of("a".repeat(64)), decoded.structures());
        } finally {
            buffer.release();
        }
    }

    @Test
    void stringListRejectsOutOfRangeCountAndTooLongString() {
        RegistryFriendlyByteBuf buffer = buffer();
        try {
            buffer.writeVarInt(-1);
            assertThrows(IllegalArgumentException.class, () -> CardOpenPayload.readStrings(buffer));
            buffer.clear();
            buffer.writeVarInt(CardOpenPayload.MAX_NAMES + 1);
            assertThrows(IllegalArgumentException.class, () -> CardOpenPayload.readStrings(buffer));
            buffer.clear();
            buffer.writeVarInt(1);
            buffer.writeUtf("x".repeat(65), 65);
            assertThrows(RuntimeException.class,
                    () -> CardOpenPayload.readStrings(buffer));
        } finally {
            buffer.release();
        }
    }
}
