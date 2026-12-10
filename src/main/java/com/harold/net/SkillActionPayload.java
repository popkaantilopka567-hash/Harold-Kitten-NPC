package com.harold.net;

import com.harold.HaroldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.ByteBufCodecs;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Клиент → сервер: "open" (открыть экран навыков) или "unlock:<id>". */
public record SkillActionPayload(String action) implements CustomPacketPayload {
    public static final Type<SkillActionPayload> TYPE = new Type<>(HaroldMod.id("skill_action"));
    public static final StreamCodec<RegistryFriendlyByteBuf, SkillActionPayload> CODEC = StreamCodec.composite(
            ByteBufCodecs.STRING_UTF8, SkillActionPayload::action, SkillActionPayload::new);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
