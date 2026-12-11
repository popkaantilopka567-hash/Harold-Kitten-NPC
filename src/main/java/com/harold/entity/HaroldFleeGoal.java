package com.harold.entity;

import com.harold.brain.Mood;
import com.harold.brain.Talk;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Mob;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ai.util.DefaultRandomPos;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.monster.warden.Warden;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;

/**
 * Без оружия и брони Гарольд боится монстров: убегает, лучше всего — за спину игрока.
 * С оружием/бронёй (или навыком "Храбрость") — не бежит, а дерётся (см. HaroldDefendGoal).
 * Криперы сами его боятся, так что от них он бежит, только если тот уже шипит вплотную.
 */
public class HaroldFleeGoal extends Goal {
    private final HaroldEntity h;
    private LivingEntity threat;
    private Vec3 tntPos;
    private int checkCd, repathCd;
    private long lastLine = -10000;

    public HaroldFleeGoal(HaroldEntity h) {
        this.h = h;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        if (--checkCd > 0) return false;
        checkCd = 5;
        threat = findThreat();
        return threat != null && destination() != null;
    }

    private LivingEntity findThreat() {
        boolean weak = h.getHealth() < h.getMaxHealth() * 0.3f;
        boolean fight = h.brain.canFight();
        List<LivingEntity> list = h.level().getEntitiesOfClass(LivingEntity.class, h.getBoundingBox().inflate(14, 6, 14),
                e -> e.isAlive() && e != h && (e instanceof Enemy));
        LivingEntity best = null;
        double bd = Double.MAX_VALUE;
        // шипящий динамит рядом — бежать без разговоров
        for (net.minecraft.world.entity.item.PrimedTnt tnt : h.level().getEntitiesOfClass(net.minecraft.world.entity.item.PrimedTnt.class,
                h.getBoundingBox().inflate(7, 4, 7), e -> true)) {
            tntPos = tnt.position();
            return h;
        }
        tntPos = null;
        for (LivingEntity e : list) {
            double d = e.distanceTo(h);
            boolean scary;
            if (e instanceof Creeper c) scary = c.getSwellDir() > 0 && d < 4;
            else if (e instanceof Warden) scary = d < 16;
            else {
                boolean huntsMe = e instanceof Mob m && m.getTarget() == h;
                scary = (!fight && ((huntsMe && d < 12) || d < 5)) || (weak && d < 7);
            }
            if (scary && d < bd) {
                bd = d;
                best = e;
            }
        }
        return best;
    }

    /** Куда бежать: за спину игрока, если он рядом, иначе просто подальше. */
    private Vec3 destination() {
        if (tntPos != null) return DefaultRandomPos.getPosAway(h, 12, 4, tntPos);
        ServerPlayer owner = h.getOwnerPlayer();
        if (owner != null && owner.level() == h.level() && owner.distanceTo(h) < 24 && owner.isAlive()) {
            Vec3 away = owner.position().subtract(threat.position()).multiply(1, 0, 1);
            if (away.lengthSqr() < 0.01) away = owner.getLookAngle().scale(-1);
            return owner.position().add(away.normalize().scale(2.5));
        }
        return DefaultRandomPos.getPosAway(h, 12, 5, threat.position());
    }

    @Override
    public void start() {
        h.standUp();
        h.setSprinting(true);
        repathCd = 0;
        h.brain.setMood(Mood.SCARED, 200);
        long now = h.level().getGameTime();
        if (now - lastLine > 300) {
            lastLine = now;
            String g = tntPos != null ? "fuse" : threat instanceof Creeper ? "flee.creeper" : threat instanceof Warden ? "flee.warden"
                    : h.getHealth() < h.getMaxHealth() * 0.3f ? "flee.weak" : "flee.mob";
            Talk.sayAngry(h, g, Talk.P.EVENT, "mob", com.harold.brain.WorldWatcher.mobName(threat));
        }
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void tick() {
        if (--repathCd <= 0) {
            repathCd = 10;
            Vec3 d = destination();
            if (d != null) h.getNavigation().moveTo(d.x, d.y, d.z, 1.6);
        }
        if (tntPos == null && threat != null && threat != h && h.distanceTo(threat) > 3) {
            h.getLookControl().setLookAt(threat, 30f, 30f); // оглядывается на погоню
        }
    }

    @Override
    public boolean canContinueToUse() {
        if (tntPos != null) return !h.getNavigation().isDone();
        if (threat == null || !threat.isAlive() || threat.distanceTo(h) > 16) return false;
        if (threat instanceof Creeper c) return c.getSwellDir() > 0 || threat.distanceTo(h) < 4;
        if (h.brain.canFight() && !(threat instanceof Warden)) return false;
        return true;
    }

    @Override
    public void stop() {
        h.setSprinting(false);
        h.getNavigation().stop();
        threat = null;
    }
}
