package com.harold.entity;

import com.harold.brain.Talk;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;

import java.util.EnumSet;

/** Вступается за игрока: бьёт тех, кто бьёт его, и тех, кого бьёт он. Криперов не трогает — не дурак. */
public class HaroldDefendGoal extends Goal {
    private final HaroldEntity h;
    private LivingEntity candidate;
    private int cd;
    private long lastShout = -10000;

    public HaroldDefendGoal(HaroldEntity h) {
        this.h = h;
        this.setFlags(EnumSet.of(Flag.TARGET));
    }

    @Override
    public boolean canUse() {
        if (--cd > 0) return false;
        cd = 10;
        if (!h.brain.canFight() || h.brain.isSulking() || h.brain.eatTicks > 0) return false;
        ServerPlayer owner = h.getOwnerPlayer();
        candidate = null;
        if (owner != null && owner.level() == h.level()) {
            LivingEntity a = owner.getLastHurtByMob();
            if (valid(a) && owner.tickCount - owner.getLastHurtByMobTimestamp() < 100) candidate = a;
            LivingEntity b = owner.getLastHurtMob();
            if (candidate == null && valid(b) && owner.tickCount - owner.getLastHurtMobTimestamp() < 100) candidate = b;
        }
        if (candidate == null) {
            // монстр охотится на самого Гарольда — вооружённый кот принимает бой
            for (net.minecraft.world.entity.Mob m : h.level().getEntitiesOfClass(net.minecraft.world.entity.Mob.class,
                    h.getBoundingBox().inflate(10, 4, 10), mob -> mob.getTarget() == h)) {
                if (valid(m)) {
                    candidate = m;
                    break;
                }
            }
        }
        LivingEntity self = h.getLastHurtByMob();
        if (candidate == null && valid(self) && h.tickCount - h.getLastHurtByMobTimestamp() < 100) candidate = self;
        return candidate != null;
    }

    private boolean valid(LivingEntity e) {
        return e != null && e.isAlive() && !(e instanceof Player) && !(e instanceof HaroldEntity)
                && e instanceof Enemy && !(e instanceof Creeper)
                && e.level() == h.level() && e.distanceTo(h) < 16;
    }

    @Override
    public void start() {
        h.standUp();
        h.setTarget(candidate);
        long now = h.level().getGameTime();
        if (now - lastShout > 600) {
            lastShout = now;
            Talk.sayAngry(h, h.brain.isArmed() ? "fight.armed" : "fight.start", Talk.P.EVENT, "mob", com.harold.brain.WorldWatcher.mobName(candidate));
        }
    }

    @Override
    public boolean canContinueToUse() {
        LivingEntity t = h.getTarget();
        return t != null && t.isAlive() && t.distanceTo(h) < 20 && h.brain.canFight();
    }

    @Override
    public void stop() {
        h.setTarget(null);
    }
}
