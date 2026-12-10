package com.harold.entity;

import com.harold.brain.HaroldBrain;
import com.harold.brain.HaroldBrain.Act;
import com.harold.brain.HaroldManager;
import com.harold.brain.Mood;
import com.harold.brain.Talk;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Parrot;
import net.minecraft.world.entity.animal.Rabbit;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;
import java.util.Random;

/**
 * Как Гарольд двигается. Машина состояний:
 * следует за игроком (с разбегом и прыжками как у игрока), а рядом с ним живёт своей жизнью —
 * оглядывается, сидит, нюхает цветы, умывается, гоняет куриц, дремлет, дуется, выпрашивает рыбу.
 * Плюс защита от застреваний: прыжок → перестройка пути → телепорт к хозяину.
 */
public class HaroldBehaviorGoal extends Goal {
    private static final Random RNG = new Random();
    private final HaroldEntity h;

    private Act act = Act.IDLE;
    private int actTicks;
    private int repathCd;
    private int sprintJumpCd;
    private int lookCd;
    private Vec3 lookTarget;
    private BlockPos spot;
    private Entity chaseTarget;
    private int counter;
    private boolean arrived;

    // застревание
    private Vec3 lastCheckPos;
    private int stuckChecks;
    private int stuckTimer;

    public HaroldBehaviorGoal(HaroldEntity h) {
        this.h = h;
        this.setFlags(EnumSet.of(Flag.MOVE, Flag.LOOK));
    }

    @Override
    public boolean canUse() {
        return h.isAlive() && h.getTarget() == null;
    }

    @Override
    public boolean canContinueToUse() {
        return canUse();
    }

    @Override
    public boolean requiresUpdateEveryTick() {
        return true;
    }

    @Override
    public void start() {
        enter(Act.IDLE, 10);
    }

    @Override
    public void stop() {
        h.standUp();
        h.setSprinting(false);
        h.getNavigation().stop();
    }

    // =====================================================================
    @Override
    public void tick() {
        HaroldBrain b = h.brain;
        ServerPlayer owner = h.getOwnerPlayer();
        Level level = h.level();

        // ест — стоит и жуёт
        if (b.eatTicks > 0) {
            h.getNavigation().stop();
            h.setSprinting(false);
            if (owner != null) h.getLookControl().setLookAt(owner.getX(), owner.getEyeY() - 0.6, owner.getZ(), 10f, 30f);
            return;
        }

        // просьбы от мозга (события, чат, удары)
        if (b.pendingAct != null) {
            Act a = b.pendingAct;
            int d = b.pendingDuration;
            spot = b.pendingPos;
            chaseTarget = b.pendingEntity;
            b.pendingAct = null;
            enter(a, d);
        }

        boolean sameLevel = owner != null && owner.level() == level && !owner.isSpectator();
        double dist = sameLevel ? h.distanceTo(owner) : 999;

        // не отставать от хозяина
        if (sameLevel && !b.stay && act != Act.FOLLOW && act != Act.HIDE && act != Act.GO_TO) {
            double startFollow = switch (act) {
                case NAP -> 11;
                case NAP_NEAR -> 16;
                case SIT, GROOM -> 7.5;
                case SULK -> 20;
                case CHASE -> 15;
                default -> 6.5;
            };
            if (dist > startFollow) {
                if (act == Act.NAP && RNG.nextFloat() < 0.6f) Talk.say(h, "nap.woken", Talk.P.EVENT);
                if (act == Act.SULK) {
                    // дуется, но держится поблизости
                    spot = null;
                }
                if (act != Act.SULK || dist > 20) enter(Act.FOLLOW, 0);
            }
        }

        if (actTicks > 0) actTicks--;

        switch (act) {
            case FOLLOW -> tickFollow(owner, sameLevel, dist);
            case IDLE -> {
                h.standUp();
                enter(pickIdle(owner, dist), -1);
            }
            case LOOK_AROUND -> tickLookAround(owner);
            case STARE -> tickStare(owner);
            case SIT -> tickSit(owner);
            case NAP, NAP_NEAR -> tickNap();
            case SNIFF -> tickSniff();
            case WANDER -> tickWander();
            case GROOM -> tickGroom();
            case CHASE -> tickChase();
            case SULK -> tickSulk(owner, sameLevel);
            case HOP -> tickHop(owner);
            case CROUCH_GREET -> tickCrouchGreet(owner);
            case BEG -> tickBeg(owner, dist);
            case HIDE -> tickHide(owner, sameLevel);
            case GO_TO -> tickGoTo();
        }

        tickStuck(owner, sameLevel, dist);
    }

    // =====================================================================
    private void enter(Act a, int duration) {
        if (a != Act.SIT && a != Act.BEG && a != Act.SULK) h.setSitting(false);
        if (a != Act.NAP && a != Act.NAP_NEAR) h.setNapping(false);
        if (a != Act.GROOM && a != Act.CROUCH_GREET && a != Act.SNIFF && a != Act.HIDE) h.setCrouch(false);
        h.setSprinting(false);
        act = a;
        counter = 0;
        arrived = false;
        repathCd = 0;
        lookCd = 0;
        actTicks = duration >= 0 ? duration : defaultDuration(a);
        if (a == Act.SNIFF) spot = findSniffSpot();
        if (a == Act.WANDER && spot == null) spot = randomSpotNear(h.getOwnerPlayer() != null ? h.getOwnerPlayer().blockPosition() : h.blockPosition(), 6);
        if (a == Act.SULK) spot = null;
        if (a == Act.CHASE && chaseTarget == null) chaseTarget = findPrey();
        if (a == Act.IDLE) {
            spot = null;
            chaseTarget = null;
        }
    }

    private int defaultDuration(Act a) {
        return switch (a) {
            case LOOK_AROUND -> 60 + RNG.nextInt(90);
            case STARE -> 50 + RNG.nextInt(60);
            case SIT -> 160 + RNG.nextInt(340);
            case NAP -> 500 + RNG.nextInt(900);
            case NAP_NEAR -> 2400;
            case SNIFF -> 120 + RNG.nextInt(60);
            case WANDER -> 160;
            case GROOM -> 60 + RNG.nextInt(70);
            case CHASE -> 200;
            case SULK -> 1200;
            case HOP -> 60;
            case CROUCH_GREET -> 36;
            case BEG -> 300;
            case HIDE -> 160;
            case GO_TO -> 200;
            default -> 40;
        };
    }

    /** Чем заняться рядом с игроком. Веса зависят от настроения, времени, скуки и того, что делает игрок. */
    private Act pickIdle(ServerPlayer owner, double dist) {
        HaroldBrain b = h.brain;
        if (b.isSulking()) return Act.SULK;
        if (owner != null && dist < 12 && (HaroldBrain.isFish(owner.getMainHandItem()) || HaroldBrain.isFish(owner.getOffhandItem()))) {
            return Act.BEG;
        }
        boolean night = h.level().isNight();
        boolean ownerStill = owner != null && owner.getDeltaMovement().horizontalDistanceSqr() < 0.0004;
        boolean ownerAfk = owner != null && HaroldManager.ownerAfkTicks(owner) > 600;
        Entity prey = findPrey();

        int wLook = 30, wStare = 10, wSit = 14, wSniff = 12, wWander = 9, wGroom = 8;
        int wChase = prey != null ? 8 + b.boredom / 4 : 0;
        int wNap = 0;
        if (ownerStill) wSit += 18;
        if (ownerAfk) { wNap += 45; wSit += 15; }
        if (night) { wNap += 8; wSit += 6; }
        if (b.mood == Mood.PLAYFUL || b.mood == Mood.HAPPY) { wChase *= 2; wWander += 8; }
        if (b.mood == Mood.GRUMPY) { wSit += 12; wStare = 4; }
        if (b.mood == Mood.SLEEPY) wNap += 30;
        if (b.stay) { wWander = 0; wChase = 0; wSniff = 4; }
        if (b.stay && owner != null && dist > 12) wStare = 0;
        if (h.isInWater()) return Act.WANDER;

        int total = wLook + wStare + wSit + wSniff + wWander + wGroom + wChase + wNap;
        int r = RNG.nextInt(Math.max(1, total));
        if ((r -= wLook) < 0) return Act.LOOK_AROUND;
        if ((r -= wStare) < 0) return Act.STARE;
        if ((r -= wSit) < 0) return Act.SIT;
        if ((r -= wSniff) < 0) return Act.SNIFF;
        if ((r -= wWander) < 0) return Act.WANDER;
        if ((r -= wGroom) < 0) return Act.GROOM;
        if ((r -= wChase) < 0) { chaseTarget = prey; return Act.CHASE; }
        return Act.NAP;
    }

    // =====================================================================
    private void tickFollow(ServerPlayer owner, boolean sameLevel, double dist) {
        h.standUp();
        if (!sameLevel || h.brain.stay) {
            enter(Act.IDLE, 0);
            return;
        }
        if (dist > 7 || RNG.nextInt(40) == 0) {
            h.getLookControl().setLookAt(owner, 20f, 20f);
        }
        if (--repathCd <= 0) {
            repathCd = 7;
            double speed = dist > 14 ? 1.55 : dist > 8 ? 1.3 : 1.0;
            h.getNavigation().moveTo(owner, speed);
            h.setSprinting(speed > 1.25);
        }
        trySprintJump(dist);
        if (dist < 2.6 + RNG.nextDouble() * 1.4) {
            h.getNavigation().stop();
            h.setSprinting(false);
            enter(Act.IDLE, 0);
        }
    }

    /** Разбег с прыжком как у игрока, только на ровном и безопасном участке. */
    private void trySprintJump(double dist) {
        if (--sprintJumpCd > 0) return;
        if (dist < 9 || !h.onGround() || h.isInWater() || h.getNavigation().isDone()) return;
        Vec3 mv = h.getDeltaMovement();
        if (mv.horizontalDistance() < 0.07) return;
        Path p = h.getNavigation().getPath();
        if (p == null) return;
        int y = h.getBlockY();
        int from = p.getNextNodeIndex();
        int to = Math.min(from + 3, p.getNodeCount() - 1);
        if (to - from < 2) return;
        for (int k = from; k <= to; k++) {
            Node n = p.getNode(k);
            if (n.y != y) return;
        }
        Vec3 dir = new Vec3(mv.x, 0, mv.z).normalize();
        Level level = h.level();
        for (int s = 1; s <= 3; s++) {
            BlockPos ahead = BlockPos.containing(h.position().add(dir.scale(s)));
            BlockState head = level.getBlockState(ahead.above(2));
            BlockState floor = level.getBlockState(ahead.below());
            if (!head.getCollisionShape(level, ahead.above(2)).isEmpty()) return;
            if (floor.isAir() || !floor.getFluidState().isEmpty() || floor.is(BlockTags.FIRE)) return;
        }
        h.setSprinting(true);
        h.getJumpControl().jump();
        sprintJumpCd = 10 + RNG.nextInt(10);
    }

    private void tickLookAround(ServerPlayer owner) {
        h.getNavigation().stop();
        if (--lookCd <= 0) {
            lookCd = 12 + RNG.nextInt(28);
            int r = RNG.nextInt(10);
            if (r < 2 && owner != null) {
                lookTarget = owner.getEyePosition();
            } else if (r < 4) {
                LivingEntity e = nearestInteresting();
                lookTarget = e != null ? e.getEyePosition() : randomLook();
            } else {
                lookTarget = randomLook();
            }
        }
        if (lookTarget != null) h.getLookControl().setLookAt(lookTarget.x, lookTarget.y, lookTarget.z, 8f, 30f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private Vec3 randomLook() {
        float yaw = h.getYHeadRot() + (RNG.nextFloat() - 0.5f) * 220f;
        float pitch = -15f + RNG.nextFloat() * 40f;
        Vec3 v = Vec3.directionFromRotation(pitch, yaw);
        return h.getEyePosition().add(v.scale(5));
    }

    private void tickStare(ServerPlayer owner) {
        h.getNavigation().stop();
        if (owner != null) h.getLookControl().setLookAt(owner, 10f, 30f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private void tickSit(ServerPlayer owner) {
        h.getNavigation().stop();
        if (!h.isSitting()) h.setSitting(true);
        if (--lookCd <= 0) {
            lookCd = 30 + RNG.nextInt(50);
            lookTarget = (owner != null && RNG.nextBoolean()) ? owner.getEyePosition() : randomLook();
        }
        if (lookTarget != null) h.getLookControl().setLookAt(lookTarget.x, lookTarget.y, lookTarget.z, 5f, 20f);
        if (actTicks <= 0) {
            h.setSitting(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickNap() {
        h.getNavigation().stop();
        if (!h.isNapping()) h.setNapping(true);
        if (actTicks <= 0) {
            h.setNapping(false);
            if (RNG.nextFloat() < 0.3f) Talk.say(h, "nap.wake", Talk.P.AMBIENT);
            enter(Act.IDLE, 0);
        }
    }

    private void tickSniff() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atBottomCenterOf(spot);
        double d = h.position().distanceTo(c);
        if (!arrived) {
            if (--repathCd <= 0) {
                repathCd = 20;
                h.getNavigation().moveTo(c.x, c.y, c.z, 0.85);
            }
            if (d < 1.4 || h.getNavigation().isDone()) {
                arrived = true;
                h.getNavigation().stop();
                actTicks = 40 + RNG.nextInt(40);
            }
            if (actTicks <= 0) enter(Act.IDLE, 0);
        } else {
            h.setCrouch(true);
            h.getLookControl().setLookAt(c.x, c.y - 0.5, c.z, 10f, 40f);
            if (actTicks <= 0) {
                h.setCrouch(false);
                enter(Act.IDLE, 0);
            }
        }
    }

    private void tickWander() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        if (--repathCd <= 0) {
            repathCd = 25;
            h.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 0.9);
        }
        if (h.getNavigation().isDone() || actTicks <= 0) {
            spot = null;
            enter(Act.LOOK_AROUND, 30 + RNG.nextInt(40));
        }
    }

    private void tickGroom() {
        h.getNavigation().stop();
        counter++;
        if (counter % (6 + RNG.nextInt(5)) == 0) h.setCrouch(!h.isShiftKeyDown());
        h.getLookControl().setLookAt(h.getX() + Mth.sin(-h.yBodyRot * Mth.DEG_TO_RAD), h.getY() + 0.2,
                h.getZ() + Mth.cos(h.yBodyRot * Mth.DEG_TO_RAD), 10f, 40f);
        if (actTicks <= 0) {
            h.setCrouch(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickChase() {
        if (chaseTarget == null || !chaseTarget.isAlive() || chaseTarget.distanceTo(h) > 16 || actTicks <= 0) {
            if (chaseTarget != null && actTicks <= 0 && RNG.nextFloat() < 0.5f) Talk.say(h, "chase.fail", Talk.P.EVENT);
            chaseTarget = null;
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(chaseTarget, 30f, 30f);
        if (--repathCd <= 0) {
            repathCd = 6;
            h.getNavigation().moveTo(chaseTarget, 1.45);
            h.setSprinting(true);
        }
        if (h.distanceTo(chaseTarget) < 1.8 && h.onGround()) {
            // прыжок-наскок
            Vec3 dir = chaseTarget.position().subtract(h.position()).multiply(1, 0, 1).normalize();
            h.setDeltaMovement(dir.x * 0.35, 0.42, dir.z * 0.35);
            h.brain.boredom = Math.max(0, h.brain.boredom - 30);
            String name = chaseTarget instanceof ItemEntity ? "штуку" : com.harold.brain.WorldWatcher.mobName(chaseTarget);
            Talk.say(h, "chase.pounce", Talk.P.EVENT, "mob", name);
            chaseTarget = null;
            h.brain.setMood(Mood.PLAYFUL, 400);
            enter(Act.LOOK_AROUND, 40);
        }
    }

    private void tickSulk(ServerPlayer owner, boolean sameLevel) {
        HaroldBrain b = h.brain;
        if (!b.isSulking()) {
            h.setSitting(false);
            enter(Act.IDLE, 0);
            return;
        }
        if (!sameLevel) {
            h.getNavigation().stop();
            return;
        }
        if (spot == null) {
            Vec3 away = h.position().subtract(owner.position()).multiply(1, 0, 1);
            if (away.lengthSqr() < 0.01) away = new Vec3(1, 0, 0);
            away = away.normalize().yRot((RNG.nextFloat() - 0.5f) * 1.2f).scale(7 + RNG.nextInt(3));
            spot = randomSpotNear(BlockPos.containing(owner.position().add(away)), 1);
            arrived = false;
        }
        if (!arrived) {
            h.setSitting(false);
            if (--repathCd <= 0) {
                repathCd = 20;
                h.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 1.15);
            }
            if (h.getNavigation().isDone() || h.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 1.5) {
                arrived = true;
                h.getNavigation().stop();
            }
        } else {
            // сидит спиной к игроку
            h.setSitting(true);
            Vec3 away = h.position().subtract(owner.position());
            float yaw = (float) (Mth.atan2(away.z, away.x) * Mth.RAD_TO_DEG) - 90f;
            h.setYRot(yaw);
            h.yBodyRot = yaw;
            h.yHeadRot = yaw + Mth.sin(counter++ * 0.03f) * 25f;
            if (counter % 400 == 399 && RNG.nextFloat() < 0.5f) Talk.say(h, "sulk.idle", Talk.P.AMBIENT);
            if (h.distanceTo(owner) < 2.5 && counter % 60 == 0) {
                // игрок подошёл — отворачивается и отсаживается
                spot = null;
            }
        }
    }

    private void tickHop(ServerPlayer owner) {
        h.getNavigation().stop();
        if (owner != null) h.getLookControl().setLookAt(owner, 20f, 30f);
        if (h.onGround() && ++counter % 2 == 0) h.getJumpControl().jump();
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private void tickCrouchGreet(ServerPlayer owner) {
        h.getNavigation().stop();
        if (owner != null) h.getLookControl().setLookAt(owner, 20f, 30f);
        if (++counter % 4 == 0) h.setCrouch(!h.isShiftKeyDown());
        if (actTicks <= 0) {
            h.setCrouch(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickBeg(ServerPlayer owner, double dist) {
        if (owner == null || !(HaroldBrain.isFish(owner.getMainHandItem()) || HaroldBrain.isFish(owner.getOffhandItem()))) {
            h.setSitting(false);
            if (owner != null && RNG.nextFloat() < 0.35f) Talk.say(h, "beg.gone", Talk.P.EVENT);
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(owner, 20f, 30f);
        if (dist > 2.2) {
            h.setSitting(false);
            if (--repathCd <= 0) {
                repathCd = 10;
                h.getNavigation().moveTo(owner, 1.1);
            }
        } else {
            h.getNavigation().stop();
            if (!h.isSitting()) h.setSitting(true);
            if (++counter % 160 == 0) Talk.say(h, "beg", Talk.P.EVENT);
        }
        if (actTicks <= 0) {
            h.setSitting(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickHide(ServerPlayer owner, boolean sameLevel) {
        if (!sameLevel) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 threat = h.brain.threatPos != null ? h.brain.threatPos : h.position();
        Vec3 behind = owner.position().subtract(threat).multiply(1, 0, 1);
        if (behind.lengthSqr() < 0.01) behind = owner.getLookAngle().scale(-1);
        Vec3 target = owner.position().add(behind.normalize().scale(1.6));
        if (--repathCd <= 0) {
            repathCd = 10;
            h.getNavigation().moveTo(target.x, target.y, target.z, 1.4);
        }
        if (h.position().distanceTo(target) < 1.2) {
            h.setCrouch(true);
            h.getLookControl().setLookAt(threat.x, threat.y + 1, threat.z, 20f, 30f);
        }
        if (actTicks <= 0) {
            h.setCrouch(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickGoTo() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        if (--repathCd <= 0) {
            repathCd = 20;
            h.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 1.1);
        }
        if (h.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 1.6 || actTicks <= 0) {
            h.getNavigation().stop();
            enter(Act.NAP_NEAR, h.brain.pendingDuration > 0 ? h.brain.pendingDuration : 2400);
        }
    }

    // =====================================================================
    private void tickStuck(ServerPlayer owner, boolean sameLevel, double dist) {
        if (++stuckTimer < 20) return;
        stuckTimer = 0;
        Vec3 pos = h.position();
        boolean moving = !h.getNavigation().isDone();
        if (lastCheckPos != null && moving && pos.distanceToSqr(lastCheckPos) < 0.09) {
            stuckChecks++;
            if (stuckChecks == 2 && h.onGround()) h.getJumpControl().jump();
            if (stuckChecks == 3) h.getNavigation().recomputePath();
            if (stuckChecks >= 5) {
                h.getNavigation().stop();
                if (sameLevel && dist > 8 && !h.brain.stay) {
                    HaroldManager.teleportNear(h, owner, false);
                }
                stuckChecks = 0;
                enter(Act.IDLE, 0);
            }
        } else {
            stuckChecks = 0;
        }
        lastCheckPos = pos;
        if (h.brain.stay && h.brain.stayPos != null && act != Act.GO_TO
                && pos.distanceTo(Vec3.atBottomCenterOf(h.brain.stayPos)) > 4 && h.getNavigation().isDone()) {
            h.getNavigation().moveTo(h.brain.stayPos.getX() + 0.5, h.brain.stayPos.getY(), h.brain.stayPos.getZ() + 0.5, 1.0);
        }
    }

    private BlockPos randomSpotNear(BlockPos center, int r) {
        Level level = h.level();
        for (int i = 0; i < 12; i++) {
            BlockPos p = center.offset(RNG.nextInt(r * 2 + 1) - r, 0, RNG.nextInt(r * 2 + 1) - r);
            for (int dy = 2; dy >= -3; dy--) {
                BlockPos q = p.above(dy);
                if (level.getBlockState(q).getCollisionShape(level, q).isEmpty()
                        && level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()
                        && level.getBlockState(q.below()).isFaceSturdy(level, q.below(), net.minecraft.core.Direction.UP)
                        && level.getFluidState(q).isEmpty()) {
                    return q;
                }
            }
        }
        return null;
    }

    private BlockPos findSniffSpot() {
        Level level = h.level();
        BlockPos base = h.blockPosition();
        for (int i = 0; i < 24; i++) {
            BlockPos p = base.offset(RNG.nextInt(11) - 5, RNG.nextInt(3) - 1, RNG.nextInt(11) - 5);
            BlockState s = level.getBlockState(p);
            if (s.is(BlockTags.FLOWERS) || s.is(BlockTags.SMALL_FLOWERS) || s.is(BlockTags.LOGS)
                    || s.is(BlockTags.LEAVES) || s.is(BlockTags.CAMPFIRES) || s.is(BlockTags.BEDS)) {
                return p;
            }
        }
        return randomSpotNear(base, 4);
    }

    private Entity findPrey() {
        AABB box = h.getBoundingBox().inflate(10, 3, 10);
        List<Entity> list = h.level().getEntities(h, box, e -> e.isAlive() &&
                (e instanceof Chicken || e instanceof Rabbit || e instanceof Parrot || e instanceof Bat
                        || (e instanceof ItemEntity ie && ie.getAge() > 40)));
        if (list.isEmpty()) return null;
        return list.get(RNG.nextInt(list.size()));
    }

    private LivingEntity nearestInteresting() {
        AABB box = h.getBoundingBox().inflate(10, 4, 10);
        List<LivingEntity> list = h.level().getEntitiesOfClass(LivingEntity.class, box, e -> e != h && e.isAlive());
        LivingEntity best = null;
        double bd = Double.MAX_VALUE;
        for (LivingEntity e : list) {
            double d = e.distanceToSqr(h) * (e instanceof Enemy ? 0.5 : 1.0);
            if (d < bd && h.hasLineOfSight(e)) {
                bd = d;
                best = e;
            }
        }
        return best;
    }
}
