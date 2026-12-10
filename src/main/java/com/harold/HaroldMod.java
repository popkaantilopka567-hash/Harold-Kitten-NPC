package com.harold;

import com.harold.brain.EventHooks;
import com.harold.brain.HaroldManager;
import com.harold.brain.Lines;
import com.harold.entity.HaroldEntity;
import com.harold.net.CallPayload;
import com.harold.net.SubtitlePayload;
import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.networking.v1.PayloadTypeRegistry;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.fabricmc.fabric.api.object.builder.v1.entity.FabricDefaultAttributeRegistry;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

public class HaroldMod implements ModInitializer {
    public static final String MOD_ID = "harold";
    public static final Logger LOG = LoggerFactory.getLogger("Harold");

    public static ResourceLocation id(String path) {
        return ResourceLocation.fromNamespaceAndPath(MOD_ID, path);
    }

    public static final EntityType<HaroldEntity> HAROLD = Registry.register(
            BuiltInRegistries.ENTITY_TYPE, id("harold"),
            EntityType.Builder.of(HaroldEntity::new, MobCategory.MISC)
                    .sized(0.6f, 1.8f)
                    .eyeHeight(1.62f)
                    .clientTrackingRange(10)
                    .build("harold"));

    public static final SoundEvent MEOW = sound("meow");
    public static final SoundEvent ANGRY = sound("angry");

    private static SoundEvent sound(String name) {
        ResourceLocation id = id(name);
        return Registry.register(BuiltInRegistries.SOUND_EVENT, id, SoundEvent.createVariableRangeEvent(id));
    }

    @Override
    public void onInitialize() {
        FabricDefaultAttributeRegistry.register(HAROLD, HaroldEntity.createAttributes());

        PayloadTypeRegistry.playS2C().register(SubtitlePayload.TYPE, SubtitlePayload.CODEC);
        PayloadTypeRegistry.playC2S().register(CallPayload.TYPE, CallPayload.CODEC);
        PayloadTypeRegistry.playS2C().register(com.harold.net.SkillSyncPayload.TYPE, com.harold.net.SkillSyncPayload.CODEC);
        PayloadTypeRegistry.playC2S().register(com.harold.net.SkillActionPayload.TYPE, com.harold.net.SkillActionPayload.CODEC);
        ServerPlayNetworking.registerGlobalReceiver(com.harold.net.SkillActionPayload.TYPE,
                (payload, context) -> context.player().server.execute(() -> com.harold.brain.Skills.onAction(context.player(), payload.action())));
        ServerPlayNetworking.registerGlobalReceiver(CallPayload.TYPE,
                (payload, context) -> context.player().server.execute(() -> HaroldManager.onCall(context.player())));

        Lines.load();
        EventHooks.register();
        LOG.info("Гарольд проснулся. Недоволен.");
    }
}
