package com.harold.entity;

import com.harold.brain.Mood;
import com.harold.brain.Talk;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;

/** Убегает от криперов, вардена и вообще от всего, когда здоровья мало. */
public class HaroldFleeGoal extends Goal {
    private final HaroldEntity h;
    private LivingEntity threat;
    private Vec3 dest;
    private int checkCd;

    public HaroldFleeGoal(HaroldEntity h) {
        this.h = h;
        this.setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (--checkCd > 0) return false;
        checkCd = 5;
        threat = findThreat();
        if (threat == null) return false;
        dest = DefaultRandomPos.getPosAway(h, 12, 5, threat.position());
        return dest != null;
    }

    private LivingEntity findThreat() {
        boolean weak = h.getHealth() < h.getMaxHealth() * 0.3f;
        List<LivingEntity> list = h.level().getEntitiesOfClass(LivingEntity.class, h.getBoundingBox().inflate(16, 6, 16),
                e -> e.isAlive() && e != h);
        LivingEntity best = null;
        double bd = Double.MAX_VALUE;
        for (LivingEntity e : list) {
            double d = e.distanceTo(h);
            boolean scary = (e instanceof Creeper c && (d < 4.5 || (c.getSwellDir() > 0 && d < 7)))
                    || (e instanceof Warden && d < 16)
                    || (weak && e instanceof Enemy && d < 7);
            if (scary && d < bd) {
                bd = d;
                best = e;
            }
        }
        return best;
    }

    @Override
    public void start() {
        h.standUp();
        h.setSprinting(true);
        h.getNavigation().moveTo(dest.x, dest.y, dest.z, 1.6);
        h.brain.setMood(Mood.SCARED, 200);
        String g = threat instanceof Creeper ? "flee.creeper" : threat instanceof Warden ? "flee.warden" : "flee.weak";
        Talk.sayAngry(h, g, Talk.P.EVENT);
    }

    @Override
    public boolean canContinueToUse() {
        return !h.getNavigation().isDone() && threat != null && threat.isAlive() && threat.distanceTo(h) < 14;
    }

    @Override
    public void stop() {
        h.setSprinting(false);
        threat = null;
    }
}
