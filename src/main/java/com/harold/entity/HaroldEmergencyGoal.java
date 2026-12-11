package com.harold.entity;

import com.harold.brain.Talk;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.tags.FluidTags;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;

/**
 * Срочное (по мотивам "Тушится" / "Heat" из мода Бори):
 * горит — бежит к ближайшей воде, а если её нет — мечется, сбивая огонь;
 * рядом лава — отходит от края.
 */
public class HaroldEmergencyGoal extends Goal {
    private final HaroldEntity h;
    private Vec3 dest;
    private int cd, repath;
    private boolean fire;
    private long lastLine = -1000;

    public HaroldEmergencyGoal(HaroldEntity h) {
        this.h = h;
        setFlags(EnumSet.of(Flag.MOVE));
    }

    @Override
    public boolean canUse() {
        if (--cd > 0 || h.isKnocked() || h.isSleeping()) return false;
        cd = 5;
        var fpr = h.brain.profile();
        if (fpr != null && fpr.has(com.harold.brain.Skills.FIREPROOF)) return false; // огнеупорному огонь не страшен
        if (h.isOnFire() && !h.isInWater()) {
            fire = true;
            BlockPos water = findWater();
            dest = water != null ? Vec3.atBottomCenterOf(water) : DefaultRandomPos.getPos(h, 8, 3);
            return dest != null;
        }
        BlockPos lava = lavaNear();
        if (lava != null) {
            fire = false;
            dest = DefaultRandomPos.getPosAway(h, 6, 3, Vec3.atCenterOf(lava));
            return dest != null;
        }
        return false;
    }

    @Override
    public void start() {
        h.standUp();
        h.setSprinting(true);
        repath = 0;
        long now = h.level().getGameTime();
        if (now - lastLine > 120) {
            lastLine = now;
            Talk.sayAngry(h, fire ? "on_fire" : "lava.near", Talk.P.URGENT);
        }
    }

    @Override
    public void tick() {
        if (--repath <= 0) {
            repath = 10;
            if (fire && findWater() == null) {
                Vec3 d = DefaultRandomPos.getPos(h, 8, 3);  // мечется туда-сюда
                if (d != null) dest = d;
            }
            if (dest != null) h.getNavigation().moveTo(dest.x, dest.y, dest.z, 1.7);
        }
    }

    @Override
    public boolean canContinueToUse() {
        if (fire) return h.isOnFire() && !h.isInWater();
        return lavaNear() != null && !h.getNavigation().isDone();
    }

    @Override
    public void stop() {
        h.setSprinting(false);
        if (fire && !h.isOnFire()) Talk.say(h, "on_fire.out", Talk.P.EVENT);
    }

    private BlockPos findWater() {
        Level level = h.level();
        BlockPos base = h.blockPosition();
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(base.offset(-10, -3, -10), base.offset(10, 3, 10))) {
            if (!level.getFluidState(q).is(FluidTags.WATER)) continue;
            double d = q.distSqr(base);
            if (d < bd) {
                bd = d;
                best = q.immutable();
            }
        }
        return best;
    }

    private BlockPos lavaNear() {
        Level level = h.level();
        BlockPos p = h.blockPosition();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            for (int dy = -1; dy <= 0; dy++) {
                BlockPos q = p.relative(d).above(dy);
                if (level.getFluidState(q).is(FluidTags.LAVA)) return q;
            }
        }
        return level.getFluidState(p.below()).is(FluidTags.LAVA) ? p.below() : null;
    }
}
