package com.harold.net;

import com.harold.HaroldMod;
import net.minecraft.network.RegistryFriendlyByteBuf;
import net.minecraft.network.codec.StreamCodec;
import net.minecraft.network.protocol.common.custom.CustomPacketPayload;

/** Клавиша "позвать Гарольда". */
public record CallPayload() implements CustomPacketPayload {
    public static final CallPayload INSTANCE = new CallPayload();
    public static final Type<CallPayload> TYPE = new Type<>(HaroldMod.id("call"));
    public static final StreamCodec<RegistryFriendlyByteBuf, CallPayload> CODEC = StreamCodec.unit(INSTANCE);

    @Override
    public Type<? extends CustomPacketPayload> type() {
        return TYPE;
    }
}
