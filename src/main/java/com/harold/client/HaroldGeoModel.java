package com.harold.client;

import com.harold.HaroldMod;
import com.harold.entity.HaroldEntity;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.model.DefaultedEntityGeoModel;

/**
 * GeckoLib-модель Гарольда: geo/entity/harold.geo.json, textures/entity/harold.png,
 * animations/entity/harold.animation.json. Поворот головы за взглядом — через кость "neck",
 * а сама "head" остаётся свободной для анимаций (нюхает, умывается, наклоняет голову).
 */
public class HaroldGeoModel extends DefaultedEntityGeoModel<HaroldEntity> {
    public HaroldGeoModel() {
        super(HaroldMod.id("harold"), "neck");
    }

    @Override
    public void setCustomAnimations(HaroldEntity animatable, long instanceId, AnimationState<HaroldEntity> animationState) {
        // лёжа, во сне и в отключке головой не крутит
        if (animatable.isKnocked() || animatable.isNapping() || animatable.isSleeping()) return;
        super.setCustomAnimations(animatable, instanceId, animationState);
    }
}
