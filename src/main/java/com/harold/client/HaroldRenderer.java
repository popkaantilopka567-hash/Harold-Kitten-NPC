package com.harold.client;

import com.harold.entity.HaroldEntity;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.math.Axis;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.block.state.BlockState;
import org.jetbrains.annotations.Nullable;
import software.bernie.geckolib.cache.object.GeoBone;
import software.bernie.geckolib.renderer.GeoEntityRenderer;
import software.bernie.geckolib.renderer.layer.BlockAndItemGeoLayer;
import software.bernie.geckolib.renderer.layer.ItemArmorGeoLayer;

/** Рендер Гарольда через GeckoLib: модель с хвостом и ушками, броня, предмет в лапе, без ника. */
public class HaroldRenderer extends GeoEntityRenderer<HaroldEntity> {

    public HaroldRenderer(EntityRendererProvider.Context ctx) {
        super(ctx, new HaroldGeoModel());
        this.shadowRadius = 0.4f;

        // броня на костях armor_*
        addRenderLayer(new ItemArmorGeoLayer<>(this) {
            @Nullable
            @Override
            protected ItemStack getArmorItemForBone(GeoBone bone, HaroldEntity h) {
                return switch (bone.getName()) {
                    case "armor_head" -> stackOrNull(h.getItemBySlot(EquipmentSlot.HEAD));
                    case "armor_body", "armor_right_arm", "armor_left_arm" -> stackOrNull(h.getItemBySlot(EquipmentSlot.CHEST));
                    case "armor_right_leg", "armor_left_leg" -> stackOrNull(h.getItemBySlot(EquipmentSlot.LEGS));
                    case "armor_right_boot", "armor_left_boot" -> stackOrNull(h.getItemBySlot(EquipmentSlot.FEET));
                    default -> null;
                };
            }

            @Override
            protected EquipmentSlot getEquipmentSlotForBone(GeoBone bone, ItemStack stack, HaroldEntity h) {
                return switch (bone.getName()) {
                    case "armor_head" -> EquipmentSlot.HEAD;
                    case "armor_right_leg", "armor_left_leg" -> EquipmentSlot.LEGS;
                    case "armor_right_boot", "armor_left_boot" -> EquipmentSlot.FEET;
                    default -> EquipmentSlot.CHEST;
                };
            }

            @Override
            protected net.minecraft.client.model.geom.ModelPart getModelPartForBone(GeoBone bone, EquipmentSlot slot, ItemStack stack,
                                                                                  HaroldEntity h, net.minecraft.client.model.HumanoidModel<?> base) {
                return switch (bone.getName()) {
                    case "armor_head" -> base.head;
                    case "armor_right_arm" -> base.rightArm;
                    case "armor_left_arm" -> base.leftArm;
                    case "armor_right_leg", "armor_right_boot" -> base.rightLeg;
                    case "armor_left_leg", "armor_left_boot" -> base.leftLeg;
                    default -> base.body;
                };
            }
        });

        // предмет в правой лапе (оружие, еда, инструмент, подарок)
        addRenderLayer(new BlockAndItemGeoLayer<>(this) {
            @Nullable
            @Override
            protected ItemStack getStackForBone(GeoBone bone, HaroldEntity h) {
                if (!"item_right".equals(bone.getName())) return null;
                ItemStack s = h.getMainHandItem();
                return s.isEmpty() ? null : s;
            }

            @Nullable
            @Override
            protected BlockState getBlockForBone(GeoBone bone, HaroldEntity h) {
                return null;
            }

            @Override
            protected ItemDisplayContext getTransformTypeForStack(GeoBone bone, ItemStack stack, HaroldEntity h) {
                return ItemDisplayContext.THIRD_PERSON_RIGHT_HAND;
            }

            @Override
            protected void renderStackForBone(PoseStack poseStack, GeoBone bone, ItemStack stack, HaroldEntity h,
                                              MultiBufferSource buffers, float partialTick, int light, int overlay) {
                poseStack.mulPose(Axis.XP.rotationDegrees(-90f));
                poseStack.translate(0, 0.1, -0.05);
                super.renderStackForBone(poseStack, bone, stack, h, buffers, partialTick, light, overlay);
            }
        });
    }

    private static ItemStack stackOrNull(ItemStack s) {
        return s.isEmpty() ? null : s;
    }

    /** Без ника над головой. */
    @Override
    public boolean shouldShowName(HaroldEntity entity) {
        return false;
    }

    /**
     * Дрёма и отключка — это Pose.SLEEPING без кровати. Ванильный поворот "на бок" тут не нужен:
     * позу лёжа рисуют сами анимации (nap / knocked). В настоящей кровати — как обычно.
     */
    @Override
    protected void applyRotations(HaroldEntity h, PoseStack poseStack, float ageInTicks, float rotationYaw, float partialTick, float nativeScale) {
        if (h.hasPose(Pose.SLEEPING) && h.getSleepingPos().isEmpty()) {
            poseStack.mulPose(Axis.YP.rotationDegrees(180f - rotationYaw));
            return;
        }
        super.applyRotations(h, poseStack, ageInTicks, rotationYaw, partialTick, nativeScale);
    }
}
