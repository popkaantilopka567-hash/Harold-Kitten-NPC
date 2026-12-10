package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.ai.goal.AvoidEntityGoal;
import net.minecraft.world.entity.ai.goal.target.NearestAttackableTargetGoal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.EnderMan;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.entity.monster.ZombifiedPiglin;

/**
 * Монстры злятся на Гарольда и нападают на него, а криперы его боятся — как ванильных кошек.
 * Цели добавляются при загрузке моба (поля goalSelector/targetSelector открыты через access widener).
 */
public final class MobTweaks {
    private MobTweaks() {}

    public static void onMobLoad(Entity entity) {
        if (entity instanceof Creeper creeper) {
            creeper.goalSelector.addGoal(3, new AvoidEntityGoal<>(creeper, HaroldEntity.class, 6.0f, 1.0, 1.2));
            return;
        }
        if (entity instanceof Monster m && !(m instanceof EnderMan) && !(m instanceof ZombifiedPiglin)
                && !(m instanceof net.minecraft.world.entity.monster.piglin.AbstractPiglin)
                && !(m instanceof net.minecraft.world.entity.monster.warden.Warden)
                && !(m instanceof net.minecraft.world.entity.monster.Zoglin)
                && !(m instanceof net.minecraft.world.entity.monster.breeze.Breeze)) {
            m.targetSelector.addGoal(3, new NearestAttackableTargetGoal<>(m, HaroldEntity.class, 10, true, false,
                    e -> e instanceof HaroldEntity h && !h.isKnocked()));
        }
    }
}
