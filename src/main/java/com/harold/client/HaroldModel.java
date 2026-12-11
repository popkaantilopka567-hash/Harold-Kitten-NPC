package com.harold.client;

import com.harold.entity.HaroldEntity;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;

/**
 * Модель игрока (тонкие руки) с кошачьими позами и анимациями:
 * дыхание, наклон головы, умывание лапкой, потягивание, выпрашивание, помахать,
 * шипение с лапами вперёд, подкрадывание, радость, вздрагивание, обнюхивание, зевок, отключка.
 */
public class HaroldModel extends PlayerModel<HaroldEntity> {
    public HaroldModel(ModelPart root) {
        super(root, true);
    }

    @Override
    public void setupAnim(HaroldEntity e, float limbSwing, float limbSwingAmount, float age, float netHeadYaw, float headPitch) {
        // сидячая поза только когда он стоит на месте — никакой ходьбы сидя
        this.riding = e.isSitting() && !e.isKnocked() && limbSwingAmount < 0.15f;
        this.crouching = e.isCrouching();
        super.setupAnim(e, limbSwing, limbSwingAmount, age, netHeadYaw, headPitch);

        boolean idle = limbSwingAmount < 0.05f;
        float seed = e.getId() * 37f;

        // дыхание
        float breath = Mth.sin((age + seed) * 0.09f) * 0.035f;
        this.rightArm.zRot += breath;
        this.leftArm.zRot -= breath;

        // наклон головы по-кошачьи
        if (idle && !e.isNapping() && !e.isKnocked()) {
            float phase = (seed + age) * 0.02f;
            this.head.zRot = Mth.sin(phase) > 0.75f ? (Mth.sin(phase * 3.1f) * 0.22f) : 0f;
        } else {
            this.head.zRot = 0f;
        }

        if (this.riding) {
            // лапки на коленках
            this.rightArm.xRot = -0.9f;
            this.leftArm.xRot = -0.9f;
            this.rightArm.zRot = 0.15f;
            this.leftArm.zRot = -0.15f;
        }

        switch (e.getAnim()) {
            case HaroldEntity.ANIM_GROOM -> {
                if (!idle) break;
                float lick = Mth.sin(age * 0.55f);
                this.rightArm.xRot = -2.25f + lick * 0.18f;
                this.rightArm.yRot = -0.5f;
                this.rightArm.zRot = 0.1f;
                this.head.xRot = 0.3f + Math.max(0, lick) * 0.15f;
                this.head.yRot = -0.25f;
            }
            case HaroldEntity.ANIM_STRETCH -> {
                this.rightArm.xRot = -2.9f;
                this.leftArm.xRot = -2.9f;
                this.rightArm.zRot = 0.25f;
                this.leftArm.zRot = -0.25f;
                this.head.xRot = -0.5f;
            }
            case HaroldEntity.ANIM_BEG -> {
                float w = Mth.sin(age * 0.35f) * 0.2f;
                this.rightArm.xRot = -1.7f + w;
                this.leftArm.xRot = -1.7f - w;
                this.rightArm.zRot = 0.1f;
                this.leftArm.zRot = -0.1f;
                this.head.zRot = 0.18f;
            }
            case HaroldEntity.ANIM_WAVE -> {
                this.rightArm.xRot = -2.7f;
                this.rightArm.zRot = -0.25f + Mth.sin(age * 0.8f) * 0.45f;
            }
            case HaroldEntity.ANIM_HISS -> {
                float shake = Mth.sin(age * 2.2f) * 0.06f;
                this.rightArm.xRot = -1.45f;
                this.leftArm.xRot = -1.45f;
                this.rightArm.zRot = 0.35f;
                this.leftArm.zRot = -0.35f;
                this.head.yRot += shake;
                this.head.xRot = Math.min(this.head.xRot, 0.1f);
            }
            case HaroldEntity.ANIM_STALK -> {
                this.rightArm.xRot = -0.75f + Mth.sin(age * 0.3f) * 0.1f;
                this.leftArm.xRot = -0.75f - Mth.sin(age * 0.3f) * 0.1f;
            }
            case HaroldEntity.ANIM_HAPPY -> {
                float b = Mth.sin(age * 0.9f);
                this.head.zRot = b * 0.25f;
                this.rightArm.zRot += Math.abs(b) * 0.25f;
                this.leftArm.zRot -= Math.abs(b) * 0.25f;
            }
            case HaroldEntity.ANIM_FLINCH -> {
                this.rightArm.xRot = -1.9f;
                this.leftArm.xRot = -1.9f;
                this.rightArm.zRot = 0.5f;
                this.leftArm.zRot = -0.5f;
                this.head.xRot = 0.35f;
            }
            case HaroldEntity.ANIM_SNIFF -> {
                this.head.xRot = 0.6f + Mth.sin(age * 1.4f) * 0.05f;
                this.head.yRot += Mth.sin(age * 0.4f) * 0.25f;
            }
            case HaroldEntity.ANIM_YAWN -> {
                this.head.xRot = -0.45f;
                this.rightArm.xRot = -0.6f;
            }
            default -> {}
        }

        if (e.isKnocked()) {
            // лапки раскинуты, голова набок
            this.rightArm.xRot = 0f;
            this.leftArm.xRot = 0f;
            this.rightArm.zRot = 0.9f;
            this.leftArm.zRot = -0.9f;
            this.rightLeg.xRot = 0f;
            this.leftLeg.xRot = 0f;
            this.rightLeg.zRot = 0.2f;
            this.leftLeg.zRot = -0.2f;
            this.head.yRot = 0.5f;
            this.head.xRot = 0f;
            this.head.zRot = 0.2f;
        }

        this.rightSleeve.copyFrom(this.rightArm);
        this.leftSleeve.copyFrom(this.leftArm);
        this.rightPants.copyFrom(this.rightLeg);
        this.leftPants.copyFrom(this.leftLeg);
        this.hat.copyFrom(this.head);
    }
}
