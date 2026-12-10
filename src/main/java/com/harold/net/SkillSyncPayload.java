package com.harold.net;

import com.harold.HaroldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Состояние навыков Гарольда для экрана (сервер → клиент). */
public record SkillSyncPayload(int level, int xp, int need, int points, String unlocked, boolean open) implements CustomPacketPayload {
    public static final Type<SkillSyncPayload> TYPE = new Type<>(HaroldMod.id("skill_sync"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SkillSyncPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.VAR_INT, SkillSyncPayload::level,
            ByteBufCodecs.VAR_INT, SkillSyncPayload::xp,
            ByteBufCodecs.VAR_INT, SkillSyncPayload::need,
            ByteBufCodecs.VAR_INT, SkillSyncPayload::points,
            ByteBufCodecs.STRING_UTF8, SkillSyncPayload::unlocked,
            ByteBufCodecs.BOOL, SkillSyncPayload::open,
            SkillSyncPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
