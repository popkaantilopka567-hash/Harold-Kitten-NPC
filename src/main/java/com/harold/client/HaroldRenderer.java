package com.harold.client;

import com.harold.HaroldMod;
import com.harold.entity.HaroldEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import net.minecraft.client.model.geom.ModelLayers;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.entity.HumanoidMobRenderer;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

public class HaroldRenderer extends HumanoidMobRenderer<HaroldEntity, HaroldModel> {
    private static final ResourceLocation TEXTURE = HaroldMod.id("textures/entity/harold.png");

    public HaroldRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new HaroldModel(ctx.bakeLayer(ModelLayers.PLAYER_SLIM)), 0.4f);
        // броня, которую ты ему дал
        this.addLayer(new net.minecraft.client.renderer.entity.layers.HumanoidArmorLayer<>(this,
                new net.minecraft.client.model.HumanoidArmorModel<>(ctx.bakeLayer(ModelLayers.PLAYER_SLIM_INNER_ARMOR)),
                new net.minecraft.client.model.HumanoidArmorModel<>(ctx.bakeLayer(ModelLayers.PLAYER_SLIM_OUTER_ARMOR)),
                ctx.getModelManager()));
    }

    @Override
    public ResourceLocation getTextureLocation(HaroldEntity entity) {
        return TEXTURE;
    }

    @Override
    public void render(HaroldEntity entity, float yaw, float partialTicks, PoseStack poseStack, MultiBufferSource buffers, int light) {
        if (entity.isSitting() && !entity.isKnocked() && entity.walkAnimation.speed() < 0.15f) {
            // опускаем на длину ног, чтобы сидел на земле, а не в воздухе
            poseStack.pushPose();
            poseStack.translate(0.0, -0.62 * entity.getScale(), 0.0);
            super.render(entity, yaw, partialTicks, poseStack, buffers, light);
            poseStack.popPose();
        } else if ((entity.isNapping() || entity.isKnocked()) && entity.getSleepingPos().isEmpty()) {
            // лёжа модель поворачивается вокруг ног — приподнимаем, чтобы не тонул в полу
            poseStack.pushPose();
            poseStack.translate(0.0, 0.3 * entity.getScale(), 0.0);
            super.render(entity, yaw, partialTicks, poseStack, buffers, light);
            poseStack.popPose();
        } else {
            super.render(entity, yaw, partialTicks, poseStack, buffers, light);
        }
    }

    @Override
    protected boolean shouldShowName(HaroldEntity entity) {
        return false; // без ника над головой
    }

    @Override
    public Vec3 getRenderOffset(HaroldEntity entity, float partialTicks) {
        if (entity.isCrouching()) return new Vec3(0.0, -0.125 * entity.getScale(), 0.0);
        return super.getRenderOffset(entity, partialTicks);
    }
}
