package com.harold.entity;

import com.harold.brain.Mood;
import net.minecraft.util.Mth;
import software.bernie.geckolib.animation.AnimationState;
import software.bernie.geckolib.animation.PlayState;
import software.bernie.geckolib.animation.RawAnimation;

/**
 * Выбор анимаций GeckoLib для Гарольда. Четыре слоя:
 * base   — поза и движение всего тела (стоит, идёт, бежит, сидит, спит, в отключке, плывёт...);
 * action — действие поверх позы (умывается, потягивается, машет, шипит, ест, копает, бьёт лапой...);
 * tail   — хвост по настроению (виляет, распушён, опущен, обёрнут вокруг лап...);
 * ears   — ушки (подёргиваются, прижаты, навострены).
 */
public final class HaroldAnimations {
    private HaroldAnimations() {}

    private static RawAnimation loop(String n) {
        return RawAnimation.begin().thenLoop("animation.harold." + n);
    }

    private static RawAnimation once(String n) {
        return RawAnimation.begin().thenPlay("animation.harold." + n);
    }

    // базовые
    private static final RawAnimation IDLE = loop("idle"), WALK = loop("walk"), RUN = loop("run"), CROUCH = loop("crouch"),
            STALK = loop("stalk"), SIT = loop("sit"), NAP = loop("nap"), SLEEP_BED = loop("sleep_bed"),
            KNOCKED = loop("knocked"), SWIM = loop("swim"), BEG = loop("beg");
    // действия
    private static final RawAnimation GROOM = loop("groom"), STRETCH = once("stretch"), WAVE = once("wave"), HISS = loop("hiss"),
            HAPPY = once("happy"), FLINCH = once("flinch"), SNIFF = loop("sniff"), YAWN = once("yawn"), EAT = loop("eat"),
            WORK = loop("work"), SWIPE = once("swipe"), POUNCE = once("pounce");
    // хвост и уши
    private static final RawAnimation T_IDLE = loop("tail_idle"), T_WAG = loop("tail_wag"), T_PUFF = loop("tail_puff"),
            T_LOW = loop("tail_low"), T_SIT = loop("tail_sit"), T_RUN = loop("tail_run"), T_CURL = loop("tail_curl"),
            T_LIMP = loop("tail_limp");
    private static final RawAnimation E_IDLE = loop("ears_idle"), E_FLAT = loop("ears_flat"), E_PERK = loop("ears_perk");

    private static Mood mood(HaroldEntity h) {
        Mood[] all = Mood.values();
        int id = h.getMoodId();
        return id >= 0 && id < all.length ? all[id] : Mood.CALM;
    }

    public static PlayState base(AnimationState<HaroldEntity> state) {
        HaroldEntity h = state.getAnimatable();
        int anim = h.getAnim();
        if (h.isKnocked()) return state.setAndContinue(KNOCKED);
        if (h.isSleeping()) return state.setAndContinue(SLEEP_BED);
        if (h.isNapping()) return state.setAndContinue(NAP);
        boolean moving = state.isMoving() && h.walkAnimation.speed() > 0.08f;
        if (h.isSitting() && !moving) return state.setAndContinue(SIT);
        if (h.isInWater() && !h.onGround()) return state.setAndContinue(SWIM);
        if (h.isCrouching()) return state.setAndContinue(anim == HaroldEntity.ANIM_STALK ? STALK : CROUCH);
        if (anim == HaroldEntity.ANIM_BEG && !moving) return state.setAndContinue(BEG);
        if (moving) return state.setAndContinue(h.isSprinting() || h.walkAnimation.speed() > 0.65f ? RUN : WALK);
        return state.setAndContinue(IDLE);
    }

    /** Ноги перебирают в такт реальной скорости. */
    public static Double baseSpeed(HaroldEntity h) {
        float s = h.walkAnimation.speed();
        if (s < 0.08f) return 1.0;
        return (double) Mth.clamp(s * 2.2f, 0.7f, 2.2f);
    }

    public static PlayState action(AnimationState<HaroldEntity> state) {
        HaroldEntity h = state.getAnimatable();
        if (h.isKnocked() || h.isSleeping()) return PlayState.STOP;
        RawAnimation a = switch (h.getAnim()) {
            case HaroldEntity.ANIM_GROOM -> state.isMoving() ? null : GROOM;
            case HaroldEntity.ANIM_STRETCH -> STRETCH;
            case HaroldEntity.ANIM_WAVE -> WAVE;
            case HaroldEntity.ANIM_HISS -> HISS;
            case HaroldEntity.ANIM_HAPPY -> HAPPY;
            case HaroldEntity.ANIM_FLINCH -> FLINCH;
            case HaroldEntity.ANIM_SNIFF -> SNIFF;
            case HaroldEntity.ANIM_YAWN -> YAWN;
            case HaroldEntity.ANIM_EAT -> EAT;
            case HaroldEntity.ANIM_WORK -> WORK;
            case HaroldEntity.ANIM_POUNCE -> POUNCE;
            default -> null;
        };
        if (a == null && h.swinging) a = SWIPE;
        if (a == null) return PlayState.STOP;
        return state.setAndContinue(a);
    }

    public static PlayState tail(AnimationState<HaroldEntity> state) {
        HaroldEntity h = state.getAnimatable();
        int anim = h.getAnim();
        Mood m = mood(h);
        RawAnimation a;
        if (h.isKnocked()) a = T_LIMP;
        else if (h.isNapping() || h.isSleeping()) a = T_CURL;
        else if (h.isSitting() && !state.isMoving()) a = T_SIT;
        else if (anim == HaroldEntity.ANIM_HISS || anim == HaroldEntity.ANIM_FLINCH || m == Mood.SCARED || m == Mood.ANGRY) a = T_PUFF;
        else if (h.isSprinting()) a = T_RUN;
        else if (anim == HaroldEntity.ANIM_HAPPY || anim == HaroldEntity.ANIM_EAT || anim == HaroldEntity.ANIM_BEG
                || m == Mood.HAPPY || m == Mood.PLAYFUL) a = T_WAG;
        else if (m == Mood.GRUMPY || m == Mood.SULKING || m == Mood.SLEEPY) a = T_LOW;
        else a = T_IDLE;
        return state.setAndContinue(a);
    }

    public static PlayState ears(AnimationState<HaroldEntity> state) {
        HaroldEntity h = state.getAnimatable();
        int anim = h.getAnim();
        Mood m = mood(h);
        RawAnimation a;
        if (h.isKnocked() || h.isNapping() || h.isSleeping()) a = E_IDLE;
        else if (anim == HaroldEntity.ANIM_HISS || anim == HaroldEntity.ANIM_FLINCH
                || m == Mood.ANGRY || m == Mood.SCARED || m == Mood.SULKING) a = E_FLAT;
        else if (anim == HaroldEntity.ANIM_STALK || anim == HaroldEntity.ANIM_BEG || anim == HaroldEntity.ANIM_SNIFF
                || m == Mood.HAPPY || m == Mood.PLAYFUL) a = E_PERK;
        else a = E_IDLE;
        return state.setAndContinue(a);
    }
}
