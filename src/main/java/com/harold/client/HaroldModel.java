package com.harold.client;

import com.harold.entity.HaroldEntity;
import net.minecraft.client.model.PlayerModel;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.util.Mth;

/** Модель игрока (тонкие руки) с позами Гарольда: сидит, приседает, наклоняет голову. */
public class HaroldModel extends PlayerModel<HaroldEntity> {
    public HaroldModel(ModelPart root) {
        super(root, true);
    }

    @Override
    public void setupAnim(HaroldEntity e, float limbSwing, float limbSwingAmount, float ageInTicks, float netHeadYaw, float headPitch) {
        this.riding = e.isSitting();
        this.crouching = e.isCrouching();
        super.setupAnim(e, limbSwing, limbSwingAmount, ageInTicks, netHeadYaw, headPitch);

        // по-кошачьи наклоняет голову, когда стоит или сидит на месте
        if (limbSwingAmount < 0.05f && !e.isNapping()) {
            float phase = (e.getId() * 37 + ageInTicks) * 0.02f;
            float tilt = Mth.sin(phase) > 0.75f ? (Mth.sin(phase * 3.1f) * 0.22f) : 0f;
            this.head.zRot = tilt;
        } else {
            this.head.zRot = 0f;
        }
        if (e.isSitting()) {
            // лапки на коленках
            this.rightArm.xRot = -0.9f;
            this.leftArm.xRot = -0.9f;
            this.rightArm.zRot = 0.15f;
            this.leftArm.zRot = -0.15f;
            this.rightSleeve.copyFrom(this.rightArm);
            this.leftSleeve.copyFrom(this.leftArm);
        }
        this.hat.copyFrom(this.head);
    }
}
