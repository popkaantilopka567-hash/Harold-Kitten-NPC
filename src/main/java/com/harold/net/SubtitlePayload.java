package com.harold.net;

import com.harold.HaroldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/**
 * Реплика Гарольда для субтитров.
 * sound: 0 — без звука, 1 — обычное мяу, 2 — злое мяу.
 * text может быть пустым — тогда это только звук (например, серия ударов).
 */
public record SubtitlePayload(String text, int sound, boolean urgent, int entityId) implements CustomPacketPayload {
    public static final Type<SubtitlePayload> TYPE = new Type<>(HaroldMod.id("subtitle"));

    public static final StreamCodec<RegistryFriendlyByteBuf, SubtitlePayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, SubtitlePayload::text,
            ByteBufCodecs.VAR_INT, SubtitlePayload::sound,
            ByteBufCodecs.BOOL, SubtitlePayload::urgent,
            ByteBufCodecs.VAR_INT, SubtitlePayload::entityId,
            SubtitlePayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
