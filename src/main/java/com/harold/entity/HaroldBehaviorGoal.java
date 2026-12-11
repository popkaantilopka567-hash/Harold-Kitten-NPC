package com.harold.entity;

import com.harold.brain.HaroldBrain;
import com.harold.brain.HaroldBrain.Act;
import com.harold.brain.HaroldManager;
import com.harold.brain.Lines;
import com.harold.brain.Mood;
import com.harold.brain.Talk;
import com.harold.brain.WorldWatcher;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.ai.goal.Goal;
import net.minecraft.world.entity.ambient.Bat;
import net.minecraft.world.entity.animal.AbstractFish;
import net.minecraft.world.entity.animal.Chicken;
import net.minecraft.world.entity.animal.Parrot;
import net.minecraft.world.entity.animal.Rabbit;
import net.minecraft.world.entity.item.ItemEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.AbstractFurnaceBlock;
import net.minecraft.world.level.block.CampfireBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.pathfinder.Node;
import net.minecraft.world.level.pathfinder.Path;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.EnumSet;
import java.util.List;
import java.util.Random;

/**
 * Как Гарольд двигается. Машина состояний в духе "человеческого поведения" Бори:
 * - идёт рядом сбоку от игрока, подстраивает скорость под него, на длинных прямых бежит с прыжками;
 * - рядом живёт своей жизнью: оглядывается (и смотрит туда же, куда ты), сидит, дремлет, нюхает,
 *   умывается лапкой, трётся о ноги, носится "зумис", охотится с подкрадыванием и прыжком,
 *   смотрит на рыбу в воде, прячется от дождя, греется у костра, шипит на монстров,
 *   приносит подарки, выпрашивает рыбу, дуется, отскакивает от ударов и толчков;
 * - защита от застреваний: прыжок → новый путь → телепорт к хозяину.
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
    private int phase;
    private boolean arrived;
    private int followSide = RNG.nextBoolean() ? 1 : -1;
    private int sideSwapCd;
    private int zoomLeft;
    private float rubAngle;
    private long lastCozyScan = -1000, lastShelterScan = -1000;
    private long lastSitAt = -100000, lastGroomAt = -100000, lastCozyAt = -100000, lastSniffAt = -100000;
    private BlockPos cozyCache;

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
        return h.isAlive() && !h.isKnocked() && h.getTarget() == null;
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

        // просьбы от мозга (события, чат, удары, толчки) — выполняются сразу
        if (b.pendingAct != null) {
            Act a = b.pendingAct;
            int d = b.pendingDuration;
            spot = b.pendingPos;
            chaseTarget = b.pendingEntity;
            b.pendingAct = null;
            enter(a, d);
        }

        // ест — стоит и жуёт
        if (b.eatTicks > 0 && act != Act.GIFT) {
            h.getNavigation().stop();
            h.setSprinting(false);
            if (h.isSitting()) h.setSitting(false);
            if (owner != null) h.getLookControl().setLookAt(owner.getX(), owner.getEyeY() - 0.6, owner.getZ(), 10f, 30f);
            return;
        }

        boolean sameLevel = owner != null && owner.level() == level && !owner.isSpectator();
        double dist = sameLevel ? h.distanceTo(owner) : 999;

        // не отставать от хозяина
        if (sameLevel && !b.stay && act != Act.FOLLOW && act != Act.HIDE && act != Act.GO_TO
                && act != Act.FLINCH && act != Act.GIFT && act != Act.PILLAR && act != Act.BED_SLEEP && act != Act.PICKUP) {
            double startFollow = switch (act) {
                case NAP -> h.brain.isFainted() ? 999 : 11;
                case EXAMINE, CRYSTAL, PICK_FLOWER, BERRIES -> 16;
                case ASHORE -> 999;
                case NAP_NEAR -> 16;
                case SIT, GROOM, COZY, SHELTER -> 9;
                case SULK -> 20;
                case CHASE, ZOOMIES, FISH_WATCH -> 15;
                case WATCH_POS -> 12;
                case WORK -> 34;
                default -> 6.5;
            };
            if (dist > startFollow) {
                if (act == Act.NAP && RNG.nextFloat() < 0.6f) Talk.say(h, "nap.woken", Talk.P.EVENT);
                if (act != Act.SULK || dist > 20) enter(Act.FOLLOW, 0);
            }
        }

        if (actTicks > 0) actTicks--;

        // принёс добычу — отдаёт, когда подошёл к игроку
        if (!b.haul.isEmpty() && b.job == null && sameLevel && dist < 3.2 && act != Act.WORK) {
            b.deliverHaul(owner);
        } else if (!b.haul.isEmpty() && b.job == null && !b.stay && sameLevel && dist >= 3.2 && dist < 40 && act != Act.FOLLOW
                && act != Act.FLINCH && act != Act.PILLAR) {
            enter(Act.FOLLOW, 0);
        }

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
            case FLINCH, SHUFFLE -> tickFlinch();
            case SHELTER -> tickShelter();
            case COZY -> tickCozy();
            case ZOOMIES -> tickZoomies(owner, sameLevel);
            case RUB -> tickRub(owner, sameLevel, dist);
            case WATCH_POS -> tickWatchPos();
            case FISH_WATCH -> tickFishWatch();
            case HISS -> tickHiss();
            case GIFT -> tickGift(owner, sameLevel, dist);
            case WAVE -> tickWave(owner);
            case STRETCH -> tickStretch();
            case EAT_DROPPED -> tickEatDropped();
            case PICKUP -> tickPickup();
            case PILLAR -> tickPillar(owner, sameLevel);
            case BED_SLEEP -> tickBedSleep();
            case WORK -> tickWork(owner);
            case YIELD -> tickYield();
            case SURVEY -> tickSurvey();
            case LISTEN -> tickListen();
            case EXAMINE -> tickExamine();
            case CRYSTAL -> tickCrystal();
            case PICK_FLOWER -> tickPickFlower();
            case BERRIES -> tickBerries();
            case CROWD, ASHORE -> tickGoSpot();
        }

        tickStuck(owner, sameLevel, dist);
    }

    // =====================================================================
    private void enter(Act a, int duration) {
        if (a != Act.BED_SLEEP && h.isSleeping()) h.stopSleeping();
        h.setSitting(false); // каждое новое занятие начинается стоя — сидеть он садится сам, когда дошёл
        if (a != Act.NAP && a != Act.NAP_NEAR && a != Act.COZY) h.setNapping(false);
        if (a != Act.GROOM && a != Act.CROUCH_GREET && a != Act.SNIFF && a != Act.HIDE && a != Act.HISS
                && a != Act.CHASE && a != Act.FISH_WATCH) {
            h.setCrouch(false);
        }
        if (h.getAnim() != HaroldEntity.ANIM_FLINCH && h.getAnim() != HaroldEntity.ANIM_HAPPY
                && h.getAnim() != HaroldEntity.ANIM_STRETCH && h.getAnim() != HaroldEntity.ANIM_POUNCE
                && h.getAnim() != HaroldEntity.ANIM_EAT && h.getAnim() != HaroldEntity.ANIM_WAVE) {
            h.setAnim(HaroldEntity.ANIM_NONE, 0);
        }
        h.setSprinting(false);
        act = a;
        counter = 0;
        phase = 0;
        arrived = false;
        repathCd = 0;
        lookCd = 0;
        actTicks = duration >= 0 ? duration : defaultDuration(a);
        switch (a) {
            case SNIFF -> spot = findSniffSpot();
            case WANDER -> {
                if (spot == null) spot = randomSpotNear(h.getOwnerPlayer() != null ? h.getOwnerPlayer().blockPosition() : h.blockPosition(), 6);
            }
            case SULK -> spot = null;
            case CHASE -> {
                if (chaseTarget == null) chaseTarget = findPrey();
            }
            case ZOOMIES -> {
                zoomLeft = 3 + RNG.nextInt(4);
                spot = null;
            }
            case RUB -> rubAngle = RNG.nextFloat() * Mth.TWO_PI;
            case IDLE -> {
                spot = null;
                chaseTarget = null;
            }
            default -> {}
        }
    }

    private int defaultDuration(Act a) {
        return switch (a) {
            case LOOK_AROUND -> 60 + RNG.nextInt(90);
            case STARE -> 50 + RNG.nextInt(60);
            case SIT -> 60 + RNG.nextInt(80);
            case NAP -> 500 + RNG.nextInt(900);
            case NAP_NEAR -> 2400;
            case SNIFF -> 120 + RNG.nextInt(60);
            case WANDER -> 160;
            case GROOM -> 40 + RNG.nextInt(40);
            case CHASE -> 260;
            case SULK -> 1200;
            case HOP -> 60;
            case CROUCH_GREET -> 36;
            case BEG -> 300;
            case HIDE -> 160;
            case GO_TO -> 200;
            case FLINCH -> 26;
            case SHUFFLE -> 30;
            case SHELTER -> 900;
            case COZY -> 700 + RNG.nextInt(600);
            case ZOOMIES -> 200;
            case RUB -> 90 + RNG.nextInt(60);
            case WATCH_POS -> 120;
            case FISH_WATCH -> 300;
            case HISS -> 40;
            case GIFT -> 400;
            case WAVE -> 40;
            case STRETCH -> 30;
            case EAT_DROPPED -> 120;
            case PICKUP -> 140;
            case PILLAR -> 300;
            case BED_SLEEP -> 2400;
            case WORK -> 6000;
            case YIELD -> 25;
            case SURVEY -> 70;
            case LISTEN -> 60;
            case EXAMINE -> 160;
            case CRYSTAL -> 200;
            case PICK_FLOWER -> 240;
            case BERRIES -> 200;
            case CROWD -> 60;
            case ASHORE -> 200;
            default -> 40;
        };
    }

    /** Чем заняться рядом с игроком. Веса зависят от настроения, времени, погоды, скуки и того, что делает игрок. */
    private Act pickIdle(ServerPlayer owner, double dist) {
        HaroldBrain b = h.brain;
        Level level = h.level();
        if (b.job != null) return Act.WORK;
        if (b.isSulking()) return Act.SULK;
        if (owner != null && dist < 12 && (HaroldBrain.isFish(owner.getMainHandItem()) || HaroldBrain.isFish(owner.getOffhandItem()))) {
            return Act.BEG;
        }
        if (h.isInWater()) return Act.WANDER;
        long now = level.getGameTime();

        // дождь: спрятаться под крышу
        if (level.isRaining() && level.canSeeSky(h.blockPosition()) && now - lastShelterScan > 200) {
            lastShelterScan = now;
            BlockPos s = findShelter();
            if (s != null) {
                spot = s;
                if (RNG.nextFloat() < 0.4f) Talk.say(h, "shelter", Talk.P.EVENT);
                return Act.SHELTER;
            }
        }

        boolean night = level.isNight();
        boolean ownerStill = owner != null && owner.getDeltaMovement().horizontalDistanceSqr() < 0.0004;
        boolean ownerAfk = owner != null && HaroldManager.ownerAfkTicks(owner) > 600;
        Entity prey = findPrey();
        Entity fish = findFish();
        if (now - lastCozyScan > 300) {
            lastCozyScan = now;
            cozyCache = findCozy();
        }

        int wLook = 34, wStare = 10, wSit = 2, wSniff = 5, wWander = 15, wGroom = 1;
        int wChase = prey != null ? 8 + b.boredom / 4 : 0;
        int wFish = fish != null ? 14 : 0;
        int wNap = 0, wCozy = cozyCache != null ? 3 : 0;
        int wZoom = 0, wRub = 0;
        if (ownerStill && dist < 4) wRub = 6 + Math.max(0, b.affection() / 10);
        if (ownerStill) { wSit += 2; wLook += 8; }
        if (ownerAfk) { wNap += 40; wSit += 2; wGroom += 1; wCozy *= 2; }
        if (night) { wNap += 6; wSit += 1; wCozy += cozyCache != null ? 4 : 0; }
        if (b.mood == Mood.PLAYFUL || b.mood == Mood.HAPPY) { wChase *= 2; wWander += 8; wZoom = 6 + b.boredom / 10; wRub += 6; }
        if (b.boredom > 50 && !night) wZoom += 5;
        if (b.mood == Mood.GRUMPY) { wSit += 2; wStare = 4; wRub = 0; wZoom = 0; }
        if (b.mood == Mood.SLEEPY) wNap += 30;
        if (b.stay) { wWander = 0; wChase = 0; wSniff = 4; wZoom = 0; wRub = 0; wFish = 0; }
        if (b.stay && owner != null && dist > 12) wStare = 0;

        // перерывы: не садится и не умывается снова, пока не пройдёт время
        if (now - lastSitAt < 2400) wSit = 0;
        if (now - lastGroomAt < 3600) wGroom = 0;
        if (now - lastCozyAt < 6000) wCozy = 0;
        if (now - lastSniffAt < 600) wSniff = 0;

        int[] w = {wLook, wStare, wSit, wSniff, wWander, wGroom, wChase, wNap, wCozy, wZoom, wRub, wFish};
        Act[] acts = {Act.LOOK_AROUND, Act.STARE, Act.SIT, Act.SNIFF, Act.WANDER, Act.GROOM, Act.CHASE, Act.NAP,
                Act.COZY, Act.ZOOMIES, Act.RUB, Act.FISH_WATCH};
        int total = 0;
        for (int x : w) total += x;
        int r = RNG.nextInt(Math.max(1, total));
        for (int i = 0; i < w.length; i++) {
            if ((r -= w[i]) < 0) {
                Act a = acts[i];
                if (a == Act.CHASE) chaseTarget = prey;
                if (a == Act.FISH_WATCH) chaseTarget = fish;
                if (a == Act.COZY) { spot = cozyCache; lastCozyAt = now; }
                if (a == Act.SIT) lastSitAt = now;
                if (a == Act.GROOM) lastGroomAt = now;
                if (a == Act.SNIFF) lastSniffAt = now;
                return a;
            }
        }
        return Act.LOOK_AROUND;
    }

    // =====================================================================
    //   Следование
    // =====================================================================
    private void tickFollow(ServerPlayer owner, boolean sameLevel, double dist) {
        h.standUp();
        if (h.brain.job != null && dist < 30) {
            enter(Act.WORK, -1);
            return;
        }
        if (!sameLevel || h.brain.stay) {
            enter(Act.IDLE, 0);
            return;
        }
        if (dist > 7 || RNG.nextInt(30) == 0) {
            h.getLookControl().setLookAt(owner, 20f, 20f);
        } else if (lookTarget != null) {
            h.getLookControl().setLookAt(lookTarget.x, lookTarget.y, lookTarget.z, 10f, 20f);
        }
        if (--sideSwapCd <= 0) {
            sideSwapCd = 400 + RNG.nextInt(600);
            if (RNG.nextFloat() < 0.35f) followSide = -followSide;
        }
        if (--repathCd <= 0) {
            repathCd = 6;
            // подстраивается под скорость игрока
            double ownerSpeed = owner.getDeltaMovement().horizontalDistance();
            double speed;
            if (dist > 14) speed = 1.6;
            else if (dist > 8 || ownerSpeed > 0.2) speed = 1.35;
            else if (ownerSpeed > 0.08) speed = 1.1;
            else speed = 0.9;
            Vec3 target = sideSpot(owner);
            if (target != null && dist < 12) h.getNavigation().moveTo(target.x, target.y, target.z, speed);
            else h.getNavigation().moveTo(owner, speed);
            h.setSprinting(speed > 1.3);
            if (RNG.nextInt(8) == 0) lookTarget = randomLook();
        }
        trySprintJump(dist);
        checkReachable(owner, dist);
        if (dist < 2.4 + RNG.nextDouble() * 1.6 && owner.getDeltaMovement().horizontalDistanceSqr() < 0.004) {
            h.getNavigation().stop();
            h.setSprinting(false);
            enter(Act.IDLE, 0);
        }
    }

    /** Место сбоку-сзади от игрока: идёт рядом, а не упирается в спину. */
    private Vec3 sideSpot(ServerPlayer owner) {
        float yaw = owner.getYRot() * Mth.DEG_TO_RAD;
        double fx = -Mth.sin(yaw), fz = Mth.cos(yaw);       // вперёд
        double rx = -fz, rz = fx;                            // вправо
        double side = 1.7 * followSide, back = -1.3;
        Vec3 p = owner.position().add(rx * side + fx * back, 0, rz * side + fz * back);
        Vec3 safe = HaroldManager.findSafeSpot(h.level(), BlockPos.containing(p), 0, 1);
        return safe;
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

    // =====================================================================
    //   Безделье
    // =====================================================================
    private void tickLookAround(ServerPlayer owner) {
        h.getNavigation().stop();
        if (--lookCd <= 0) {
            lookCd = 12 + RNG.nextInt(28);
            int r = RNG.nextInt(12);
            if (r < 2 && owner != null) {
                lookTarget = owner.getEyePosition();
            } else if (r < 4 && owner != null) {
                // смотрит туда же, куда смотрит игрок
                Vec3 eye = owner.getEyePosition();
                Vec3 end = eye.add(owner.getViewVector(1f).scale(24));
                HitResult hit = h.level().clip(new ClipContext(eye, end, ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, owner));
                lookTarget = hit.getLocation();
            } else if (r < 6) {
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
        if (counter++ == 20 && RNG.nextFloat() < 0.3f) h.setAnim(HaroldEntity.ANIM_HAPPY, 20);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private void tickSit(ServerPlayer owner) {
        h.getNavigation().stop();
        if (!h.isSitting()) h.setSitting(true);
        if (--lookCd <= 0) {
            lookCd = 30 + RNG.nextInt(50);
            lookTarget = (owner != null && RNG.nextBoolean()) ? owner.getEyePosition() : randomLook();
            if (RNG.nextInt(12) == 0) h.setAnim(HaroldEntity.ANIM_YAWN, 25);
        }
        if (lookTarget != null) h.getLookControl().setLookAt(lookTarget.x, lookTarget.y, lookTarget.z, 5f, 20f);
        if (actTicks <= 0) {
            h.setSitting(false);
            enter(RNG.nextFloat() < 0.2f ? Act.STRETCH : Act.IDLE, -1);
        }
    }

    private void tickNap() {
        h.getNavigation().stop();
        if (!h.isNapping()) h.setNapping(true);
        if (actTicks <= 0) {
            h.setNapping(false);
            if (RNG.nextFloat() < 0.3f) Talk.say(h, "nap.wake", Talk.P.AMBIENT);
            h.setAnim(HaroldEntity.ANIM_STRETCH, 30);
            enter(Act.STRETCH, 30);
        }
    }

    private void tickStretch() {
        h.getNavigation().stop();
        if (h.getAnim() != HaroldEntity.ANIM_STRETCH && counter == 0) h.setAnim(HaroldEntity.ANIM_STRETCH, Math.max(10, actTicks));
        counter++;
        h.getLookControl().setLookAt(h.getX(), h.getEyeY() + 3, h.getZ() + 0.01, 10f, 30f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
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
                actTicks = 25 + RNG.nextInt(25);
                h.setAnim(HaroldEntity.ANIM_SNIFF, actTicks);
            }
            if (actTicks <= 0) enter(Act.IDLE, 0);
        } else {
            float wob = Mth.sin(counter++ * 0.5f) * 0.3f;
            h.getLookControl().setLookAt(c.x + wob, c.y - 0.5, c.z - wob, 10f, 40f);
            if (actTicks <= 0) {
                h.setCrouch(false);
                if (RNG.nextFloat() < 0.15f) Talk.say(h, "sniff", Talk.P.AMBIENT);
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
        if (counter == 0) {
            h.setSitting(false);
            h.setAnim(HaroldEntity.ANIM_GROOM, actTicks);
        }
        counter++;
        h.getLookControl().setLookAt(h.getX() + Mth.sin(-h.yBodyRot * Mth.DEG_TO_RAD), h.getY() + 0.2,
                h.getZ() + Mth.cos(h.yBodyRot * Mth.DEG_TO_RAD), 10f, 40f);
        if (actTicks <= 0) {
            h.setSitting(false);
            h.setAnim(HaroldEntity.ANIM_NONE, 0);
            enter(Act.IDLE, 0);
        }
    }

    /** Охота: подойти → подкрасться пригнувшись → повилять → прыжок. */
    private void tickChase() {
        if (chaseTarget == null || !chaseTarget.isAlive() || chaseTarget.distanceTo(h) > 16 || actTicks <= 0) {
            if (chaseTarget != null && actTicks <= 0 && RNG.nextFloat() < 0.5f) Talk.say(h, "chase.fail", Talk.P.EVENT);
            chaseTarget = null;
            h.setCrouch(false);
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(chaseTarget, 30f, 30f);
        double d = h.distanceTo(chaseTarget);
        switch (phase) {
            case 0 -> { // подход
                if (--repathCd <= 0) {
                    repathCd = 6;
                    h.getNavigation().moveTo(chaseTarget, d > 8 ? 1.3 : 1.0);
                }
                if (d < 4.5) {
                    phase = 1;
                    counter = 0;
                    h.setCrouch(true);
                    h.setAnim(HaroldEntity.ANIM_STALK, 200);
                    if (RNG.nextFloat() < 0.35f) Talk.say(h, "chase.stalk", Talk.P.EVENT, "mob", WorldWatcher.mobName(chaseTarget));
                }
            }
            case 1 -> { // подкрадывается
                if (--repathCd <= 0) {
                    repathCd = 8;
                    h.getNavigation().moveTo(chaseTarget, 0.45);
                }
                counter++;
                if (d < 2.4 || counter > 50) {
                    phase = 2;
                    counter = 0;
                    h.getNavigation().stop();
                }
                if (d > 7) phase = 0;
            }
            case 2 -> { // виляет попой перед прыжком
                h.getNavigation().stop();
                counter++;
                if (counter % 3 == 0) h.setCrouch(!h.isShiftKeyDown());
                if (counter > 14 && h.onGround()) {
                    h.setCrouch(false);
                    Vec3 dir = chaseTarget.position().subtract(h.position()).multiply(1, 0, 1).normalize();
                    double power = Math.min(0.55, 0.2 + d * 0.12);
                    h.setDeltaMovement(dir.x * power, 0.45, dir.z * power);
                    h.setAnim(HaroldEntity.ANIM_POUNCE, 12);
                    h.brain.boredom = Math.max(0, h.brain.boredom - 30);
                    String name = chaseTarget instanceof ItemEntity ? "штуку" : WorldWatcher.mobName(chaseTarget);
                    Talk.say(h, "chase.pounce", Talk.P.EVENT, "mob", name);
                    h.brain.setMood(Mood.PLAYFUL, 400);
                    chaseTarget = null;
                    enter(Act.LOOK_AROUND, 40);
                }
            }
            default -> phase = 0;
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
            if (spot == null) spot = h.blockPosition();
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
            // сидит спиной к игроку, иногда косится через плечо
            h.setSitting(true);
            Vec3 away = h.position().subtract(owner.position());
            float yaw = (float) (Mth.atan2(away.z, away.x) * Mth.RAD_TO_DEG) - 90f;
            h.setYRot(yaw);
            h.yBodyRot = yaw;
            counter++;
            boolean peek = (counter / 80) % 5 == 4;
            h.yHeadRot = yaw + (peek ? 70f : Mth.sin(counter * 0.03f) * 20f);
            if (counter % 400 == 399 && RNG.nextFloat() < 0.5f) Talk.say(h, "sulk.idle", Talk.P.AMBIENT);
            if (h.distanceTo(owner) < 2.5 && counter % 60 == 0) {
                spot = null; // подошёл — отсаживается
            }
        }
    }

    private void tickHop(ServerPlayer owner) {
        h.getNavigation().stop();
        if (owner != null) h.getLookControl().setLookAt(owner, 20f, 30f);
        if (counter == 0) h.setAnim(HaroldEntity.ANIM_HAPPY, actTicks);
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
        boolean ownerEating = owner != null && owner.isUsingItem()
                && owner.getUseItem().has(net.minecraft.core.component.DataComponents.FOOD);
        if (owner == null || !(ownerEating || HaroldBrain.isFish(owner.getMainHandItem()) || HaroldBrain.isFish(owner.getOffhandItem()))) {
            h.setSitting(false);
            if (owner != null && RNG.nextFloat() < 0.35f) Talk.say(h, "beg.gone", Talk.P.EVENT);
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(owner.getX(), owner.getEyeY() - 0.5, owner.getZ(), 20f, 30f);
        if (dist > 2.2) {
            h.setSitting(false);
            if (--repathCd <= 0) {
                repathCd = 10;
                h.getNavigation().moveTo(owner, 1.1);
            }
        } else {
            h.getNavigation().stop();
            if (counter == 0 && RNG.nextFloat() < 0.15f) h.setSitting(true);
            if (h.getAnim() != HaroldEntity.ANIM_BEG) h.setAnim(HaroldEntity.ANIM_BEG, 400);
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
        if (h.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 1.8 || actTicks <= 0) {
            h.getNavigation().stop();
            BlockState bs = h.level().getBlockState(spot);
            if (bs.is(BlockTags.BEDS) && !bs.getValue(net.minecraft.world.level.block.BedBlock.OCCUPIED)) {
                h.standUp();
                h.startSleeping(spot);      // ложится в свою кровать по-настоящему
                enter(Act.BED_SLEEP, 2400);
            } else {
                enter(Act.NAP_NEAR, 2400);
            }
        }
    }

    /** Отскок после удара или толчка: сразу встаёт и отпрыгивает на пару блоков. */
    private void tickFlinch() {
        Vec3 from = h.brain.threatPos != null ? h.brain.threatPos : h.position();
        if (counter == 0) {
            h.standUp();
            Vec3 away = h.position().subtract(from).multiply(1, 0, 1);
            if (away.lengthSqr() < 0.01) away = new Vec3(RNG.nextGaussian(), 0, RNG.nextGaussian());
            away = away.normalize();
            double dist = act == Act.FLINCH ? 2.5 : 1.6;
            Vec3 t = h.position().add(away.scale(dist));
            h.getNavigation().moveTo(t.x, t.y, t.z, act == Act.FLINCH ? 1.5 : 1.0);
            if (act == Act.FLINCH && h.onGround() && RNG.nextFloat() < 0.5f) {
                h.setDeltaMovement(h.getDeltaMovement().add(away.x * 0.25, 0.25, away.z * 0.25));
            }
        }
        counter++;
        h.getLookControl().setLookAt(from.x, from.y + 1.2, from.z, 30f, 30f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private void tickShelter() {
        if (spot == null || !h.level().isRaining()) {
            h.setSitting(false);
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atBottomCenterOf(spot);
        if (!arrived) {
            if (--repathCd <= 0) {
                repathCd = 20;
                h.getNavigation().moveTo(c.x, c.y, c.z, 1.25);
            }
            if (h.position().distanceTo(c) < 1.3 || h.getNavigation().isDone()) {
                arrived = true;
                h.getNavigation().stop();
            }
        } else {
            if (++counter == 120 && RNG.nextFloat() < 0.15f) h.setSitting(true);
            if (--lookCd <= 0) {
                lookCd = 40 + RNG.nextInt(40);
                lookTarget = randomLook();
            }
            if (lookTarget != null) h.getLookControl().setLookAt(lookTarget.x, lookTarget.y, lookTarget.z, 5f, 20f);
        }
        if (actTicks <= 0) {
            h.setSitting(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickCozy() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atCenterOf(spot);
        if (!arrived) {
            if (--repathCd <= 0) {
                repathCd = 20;
                h.getNavigation().moveTo(c.x, c.y, c.z, 1.0);
            }
            if (h.position().distanceTo(c) < 2.2 || (h.getNavigation().isDone() && counter++ > 10)) {
                arrived = true;
                h.getNavigation().stop();
                counter = 0;
                if (RNG.nextFloat() < 0.5f) Talk.say(h, "cozy", Talk.P.EVENT);
            }
        } else {
            counter++;
            if (counter < 200 || HaroldManager.ownerAfkTicks(h.getOwnerPlayer()) < 600) {
                h.setSitting(false);
                h.getLookControl().setLookAt(c.x, c.y, c.z, 5f, 20f);
            } else {
                h.setSitting(false);
                h.setNapping(true);
            }
        }
        if (actTicks <= 0) {
            h.setSitting(false);
            h.setNapping(false);
            enter(Act.STRETCH, 30);
        }
    }

    /** Кошачьи "зумис": носится между случайными точками. */
    private void tickZoomies(ServerPlayer owner, boolean sameLevel) {
        if (spot == null || h.getNavigation().isDone() || h.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 1.3) {
            if (zoomLeft-- <= 0) {
                h.setSprinting(false);
                enter(Act.STARE, 40);
                return;
            }
            BlockPos center = sameLevel ? owner.blockPosition() : h.blockPosition();
            spot = randomSpotNear(center, 7);
            if (spot != null) {
                h.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, 1.7);
                h.setSprinting(true);
            }
            if (counter++ == 0) Talk.say(h, "zoomies", Talk.P.EVENT);
        }
        if (h.onGround() && RNG.nextInt(12) == 0) h.getJumpControl().jump();
        if (actTicks <= 0) {
            h.setSprinting(false);
            enter(Act.IDLE, 0);
        }
    }

    /** Трётся о ноги: ходит кругами вокруг игрока. */
    private void tickRub(ServerPlayer owner, boolean sameLevel, double dist) {
        if (!sameLevel || dist > 5 || owner.getDeltaMovement().horizontalDistanceSqr() > 0.004) {
            enter(Act.IDLE, 0);
            return;
        }
        if (counter++ == 0 && RNG.nextFloat() < 0.5f) Talk.say(h, "rub", Talk.P.EVENT);
        rubAngle += 0.09f;
        Vec3 t = owner.position().add(Mth.cos(rubAngle) * 0.9, 0, Mth.sin(rubAngle) * 0.9);
        if (counter % 4 == 0) h.getNavigation().moveTo(t.x, t.y, t.z, 0.75);
        h.getLookControl().setLookAt(owner.getX(), owner.getY() + 0.6, owner.getZ(), 10f, 20f);
        if (counter % 40 == 0 && h.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            sl.sendParticles(net.minecraft.core.particles.ParticleTypes.HEART, h.getX(), h.getEyeY() + 0.3, h.getZ(), 1, 0.2, 0.1, 0.2, 0);
        }
        if (actTicks <= 0) enter(Act.STARE, 40);
    }

    /** Смотрит на точку (как игрок копает, на поплавок, на брошенную вещь). */
    private void tickWatchPos() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atCenterOf(spot);
        double d = h.position().distanceTo(c);
        if (d > 5) {
            h.setSitting(false);
            if (--repathCd <= 0) {
                repathCd = 15;
                h.getNavigation().moveTo(c.x, c.y, c.z, 1.0);
            }
        } else {
            h.getNavigation().stop();
            if (counter++ == 80 && RNG.nextFloat() < 0.1f) h.setSitting(true);
        }
        h.getLookControl().setLookAt(c.x, c.y, c.z, 15f, 40f);
        if (actTicks <= 0) {
            h.setSitting(false);
            enter(Act.IDLE, 0);
        }
    }

    /** Рыба в воде: подходит к берегу, припадает и смотрит. */
    private void tickFishWatch() {
        if (chaseTarget == null || !chaseTarget.isAlive() || chaseTarget.distanceTo(h) > 14) {
            h.setCrouch(false);
            enter(Act.IDLE, 0);
            return;
        }
        if (spot == null) {
            Vec3 s = HaroldManager.findSafeSpot(h.level(), chaseTarget.blockPosition(), 1, 4);
            spot = s != null ? BlockPos.containing(s) : null;
            if (spot == null) {
                enter(Act.IDLE, 0);
                return;
            }
        }
        Vec3 c = Vec3.atBottomCenterOf(spot);
        if (!arrived) {
            if (--repathCd <= 0) {
                repathCd = 20;
                h.getNavigation().moveTo(c.x, c.y, c.z, 1.0);
            }
            if (h.position().distanceTo(c) < 1.2 || h.getNavigation().isDone()) {
                arrived = true;
                h.getNavigation().stop();
                h.setAnim(HaroldEntity.ANIM_STALK, actTicks);
                if (RNG.nextFloat() < 0.6f) Talk.say(h, "fish.watch", Talk.P.EVENT);
            }
        } else {
            h.setCrouch(true);
            if (++counter % 70 == 0 && RNG.nextFloat() < 0.4f) h.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        }
        h.getLookControl().setLookAt(chaseTarget, 30f, 40f);
        if (actTicks <= 0) {
            h.setCrouch(false);
            if (RNG.nextFloat() < 0.4f) Talk.say(h, "fish.giveup", Talk.P.EVENT);
            enter(Act.IDLE, 0);
        }
    }

    /** Шипит на монстра: пригнулся, лапы вперёд. */
    private void tickHiss() {
        h.getNavigation().stop();
        Entity t = chaseTarget;
        if (counter++ == 0) {
            h.setAnim(HaroldEntity.ANIM_HISS, actTicks);
            h.brain.angryParticles();
        }
        h.setCrouch(true);
        if (t != null && t.isAlive()) h.getLookControl().setLookAt(t, 30f, 30f);
        if (actTicks <= 0) {
            h.setCrouch(false);
            enter(Act.IDLE, 0);
        }
    }

    /** Несёт подарок в зубах (в руке) и кладёт у ног игрока. */
    private void tickGift(ServerPlayer owner, boolean sameLevel, double dist) {
        if (!sameLevel || h.brain.giftItem.isEmpty()) {
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(owner, 20f, 30f);
        if (dist > 1.8) {
            if (--repathCd <= 0) {
                repathCd = 8;
                h.getNavigation().moveTo(owner, 1.15);
            }
        } else {
            h.getNavigation().stop();
            h.brain.deliverGift(owner);
            enter(Act.STARE, 40);
            return;
        }
        if (actTicks <= 0) {
            h.brain.deliverGift(owner);
            enter(Act.IDLE, 0);
        }
    }

    private void tickWave(ServerPlayer owner) {
        h.getNavigation().stop();
        if (counter++ == 0) h.setAnim(HaroldEntity.ANIM_WAVE, actTicks);
        if (owner != null) h.getLookControl().setLookAt(owner, 20f, 30f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private void tickEatDropped() {
        Entity e = chaseTarget;
        if (!(e instanceof ItemEntity ie) || !ie.isAlive() || actTicks <= 0) {
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(ie, 30f, 40f);
        if (h.distanceTo(ie) > 1.4) {
            if (--repathCd <= 0) {
                repathCd = 6;
                h.getNavigation().moveTo(ie, 1.3);
            }
        } else {
            h.getNavigation().stop();
            h.brain.eatDroppedFish(ie);
            enter(Act.IDLE, 0);
        }
    }

    // =====================================================================
    //   Не может дойти до игрока (яма, недоступное место)
    // =====================================================================
    private int reachTimer, unreachSecs, pillarPlaced;
    private double pillarJumpY;

    private void checkReachable(ServerPlayer owner, double dist) {
        if (++reachTimer < 20) return;
        reachTimer = 0;
        if (dist < 3.5 || owner.isFallFlying() || owner.getAbilities().flying || owner.isPassenger()) {
            unreachSecs = 0;
            return;
        }
        Path p = h.getNavigation().getPath();
        boolean reachable = p != null && p.canReach();
        unreachSecs = reachable ? 0 : unreachSecs + 1;
        if (unreachSecs >= 3) {
            unreachSecs = 0;
            handleUnreachable(owner);
        }
    }

    private void handleUnreachable(ServerPlayer owner) {
        var epr = h.brain.profile();
        if (epr != null && epr.has(com.harold.brain.Skills.ENDER)) {
            if (h.level() instanceof net.minecraft.server.level.ServerLevel sl) {
                sl.sendParticles(net.minecraft.core.particles.ParticleTypes.PORTAL, h.getX(), h.getY() + 0.5, h.getZ(), 40, 0.3, 0.5, 0.3, 0.6);
            }
            HaroldManager.teleportNear(h, owner, true);
            h.level().playSound(null, h.blockPosition(), net.minecraft.sounds.SoundEvents.ENDERMAN_TELEPORT,
                    net.minecraft.sounds.SoundSource.NEUTRAL, 0.6f, 1.6f);
            if (h.getRandom().nextFloat() < 0.4f) Talk.say(h, "skill.ender.blink", Talk.P.EVENT);
            enter(Act.IDLE, 0);
            return;
        }
        double dy = owner.getY() - h.getY();
        double hd = owner.position().subtract(h.position()).horizontalDistance();
        if (dy > 1.2 && dy < 18 && hd < 6 && h.brain.hasBuildingBlock() && headroomClear()) {
            pillarPlaced = 0;
            Talk.say(h, "unreach.build", Talk.P.EVENT);
            enter(Act.PILLAR, 300);
        } else {
            HaroldManager.teleportNear(h, owner, true);
            Talk.say(h, h.brain.hasBuildingBlock() ? "unreach.tp" : "unreach.tp.noblocks", Talk.P.EVENT);
            enter(Act.IDLE, 0);
        }
    }

    private boolean headroomClear() {
        Level level = h.level();
        BlockPos up = h.blockPosition().above(2);
        return level.getBlockState(up).getCollisionShape(level, up).isEmpty();
    }

    /** Строит столбик под собой: прыжок → в верхней точке ставит блок из сумки под лапы. */
    private void tickPillar(ServerPlayer owner, boolean sameLevel) {
        h.getNavigation().stop();
        h.setSprinting(false);
        if (!sameLevel) {
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(owner, 20f, 30f);
        h.setDeltaMovement(0, h.getDeltaMovement().y, 0);
        boolean done = h.getY() >= owner.getY() - 0.4 || pillarPlaced >= 18;
        if (h.onGround()) {
            if (done) {
                if (pillarPlaced > 0) Talk.say(h, "unreach.build.done", Talk.P.EVENT);
                enter(Act.FOLLOW, 0);
                return;
            }
            if (!h.brain.hasBuildingBlock() || !headroomClear() || actTicks <= 0) {
                HaroldManager.teleportNear(h, owner, true);
                Talk.say(h, "unreach.tp", Talk.P.EVENT);
                enter(Act.IDLE, 0);
                return;
            }
            // встать ровно по центру блока и прыгнуть
            BlockPos feet = h.blockPosition();
            h.setPos(feet.getX() + 0.5, h.getY(), feet.getZ() + 0.5);
            pillarJumpY = feet.getY();
            h.getJumpControl().jump();
        } else {
            BlockPos cell = BlockPos.containing(h.getX(), pillarJumpY, h.getZ());
            if (h.getY() > pillarJumpY + 1.0 && h.level().getBlockState(cell).canBeReplaced()) {
                if (h.brain.placeBuildingBlock(cell)) pillarPlaced++;
            }
        }
    }

    private void tickPickup() {
        Entity e = chaseTarget;
        if (!(e instanceof ItemEntity ie) || !ie.isAlive() || actTicks <= 0) {
            enter(Act.IDLE, 0);
            return;
        }
        h.getLookControl().setLookAt(ie, 30f, 40f);
        if (h.distanceTo(ie) > 1.4) {
            if (--repathCd <= 0) {
                repathCd = 6;
                h.getNavigation().moveTo(ie, 1.2);
            }
        } else {
            h.getNavigation().stop();
            h.setCrouch(true);
            h.brain.pickUp(ie);
            h.setCrouch(false);
            enter(Act.IDLE, 0);
        }
    }

    private void tickWork(ServerPlayer owner) {
        HaroldBrain b = h.brain;
        if (b.job == null) {
            enter(Act.IDLE, 0);
            return;
        }
        h.standUp();
        if (b.job.tick(h, owner)) {
            b.stopJob(true);
            enter(Act.FOLLOW, 0);
        }
    }

    // =====================================================================
    //   Новое из мода Бори: движение в мире
    // =====================================================================

    /** Уступает дорогу: игрок идёт прямо на него — отходит в сторону. */
    private void tickYield() {
        if (counter++ == 0) {
            Vec3 from = h.brain.threatPos != null ? h.brain.threatPos : h.position();
            Vec3 dir = h.position().subtract(from).multiply(1, 0, 1);
            if (dir.lengthSqr() < 0.01) dir = new Vec3(1, 0, 0);
            Vec3 side = new Vec3(-dir.z, 0, dir.x).normalize().scale(RNG.nextBoolean() ? 2.2 : -2.2);
            Vec3 t = h.position().add(side);
            BlockPos ok = randomSpotNear(BlockPos.containing(t), 1);
            if (ok != null) h.getNavigation().moveTo(ok.getX() + 0.5, ok.getY(), ok.getZ() + 0.5, 1.2);
            else h.getNavigation().moveTo(t.x, t.y, t.z, 1.2);
        }
        ServerPlayer owner = h.getOwnerPlayer();
        if (owner != null) h.getLookControl().setLookAt(owner, 20f, 30f);
        if (actTicks <= 0 || (counter > 5 && h.getNavigation().isDone())) enter(Act.IDLE, 0);
    }

    /** Новое место: останавливается и внимательно осматривается по сторонам. */
    private void tickSurvey() {
        h.getNavigation().stop();
        if (--lookCd <= 0) {
            lookCd = 14;
            float yaw = h.yBodyRot + (phase++ % 2 == 0 ? 1 : -1) * (60f + RNG.nextFloat() * 60f);
            lookTarget = h.getEyePosition().add(Vec3.directionFromRotation(-5f + RNG.nextFloat() * 10f, yaw).scale(8));
        }
        if (lookTarget != null) h.getLookControl().setLookAt(lookTarget.x, lookTarget.y, lookTarget.z, 12f, 30f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    /** Прислушивается: замирает, пригибается и смотрит туда, где кто-то шуршит. */
    private void tickListen() {
        h.getNavigation().stop();
        Vec3 t = h.brain.threatPos;
        if (counter++ == 0) h.setAnim(HaroldEntity.ANIM_SNIFF, 0);
        if (t != null) h.getLookControl().setLookAt(t.x, t.y + 0.8, t.z, 15f, 30f);
        h.setCrouch(counter > 10 && counter < 45);
        if (actTicks <= 0) {
            h.setCrouch(false);
            enter(Act.IDLE, 0);
        }
    }

    /** Разглядывает интересный блок: подходит вплотную, смотрит, обходит. */
    private void tickExamine() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atCenterOf(spot);
        double d = h.position().distanceTo(c);
        if (!arrived) {
            if (--repathCd <= 0) {
                repathCd = 15;
                h.getNavigation().moveTo(c.x, c.y - 0.5, c.z, 0.95);
            }
            if (d < 2.3 || (h.getNavigation().isDone() && counter++ > 20)) {
                arrived = true;
                counter = 0;
                h.getNavigation().stop();
                h.setAnim(HaroldEntity.ANIM_SNIFF, 50);
            }
        } else {
            counter++;
            // чуть обходит вокруг, чтобы рассмотреть с другой стороны
            if (counter == 50) {
                Vec3 around = c.add(new Vec3(h.getX() - c.x, 0, h.getZ() - c.z).normalize().yRot(1.4f).scale(1.8));
                h.getNavigation().moveTo(around.x, h.getY(), around.z, 0.7);
            }
        }
        h.getLookControl().setLookAt(c.x, c.y, c.z, 15f, 40f);
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    /** Играет с аметистовыми кристаллами: подходит и звенит по ним лапой. */
    private void tickCrystal() {
        if (spot == null || !h.level().getBlockState(spot).is(BlockTags.CRYSTAL_SOUND_BLOCKS) && !isCrystal(spot)) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atCenterOf(spot);
        if (h.position().distanceTo(c) > 1.9) {
            if (--repathCd <= 0) {
                repathCd = 12;
                h.getNavigation().moveTo(c.x, c.y - 0.5, c.z, 1.0);
            }
        } else {
            h.getNavigation().stop();
            h.getLookControl().setLookAt(c.x, c.y, c.z, 20f, 40f);
            if (++counter % 14 == 0) {
                h.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
                h.level().playSound(null, spot, net.minecraft.sounds.SoundEvents.AMETHYST_CLUSTER_HIT,
                        net.minecraft.sounds.SoundSource.BLOCKS, 0.8f, 0.8f + RNG.nextFloat() * 0.6f);
                if (counter == 14) Talk.say(h, "crystal.play", Talk.P.EVENT);
            }
            if (counter > 120) enter(Act.HOP, 30);
        }
        if (actTicks <= 0) enter(Act.IDLE, 0);
    }

    private boolean isCrystal(BlockPos p) {
        BlockState st = h.level().getBlockState(p);
        return st.is(net.minecraft.world.level.block.Blocks.AMETHYST_CLUSTER) || st.is(net.minecraft.world.level.block.Blocks.LARGE_AMETHYST_BUD)
                || st.is(net.minecraft.world.level.block.Blocks.MEDIUM_AMETHYST_BUD) || st.is(net.minecraft.world.level.block.Blocks.AMETHYST_BLOCK);
    }

    /** Срывает цветок и несёт тебе. */
    private void tickPickFlower() {
        if (spot == null || !h.level().getBlockState(spot).is(BlockTags.SMALL_FLOWERS)) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atBottomCenterOf(spot);
        if (h.position().distanceTo(c) > 1.5) {
            if (--repathCd <= 0) {
                repathCd = 12;
                h.getNavigation().moveTo(c.x, c.y, c.z, 1.05);
            }
            if (actTicks <= 0) enter(Act.IDLE, 0);
            return;
        }
        h.getNavigation().stop();
        if (h.level() instanceof net.minecraft.server.level.ServerLevel sl) {
            BlockState st = sl.getBlockState(spot);
            String path = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
            List<net.minecraft.world.item.ItemStack> drops = net.minecraft.world.level.block.Block.getDrops(st, sl, spot, null);
            sl.destroyBlock(spot, false, h);
            h.brain.haul.addAll(drops);
            h.brain.flowerGift = true;
            h.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
            if (!drops.isEmpty()) h.setItemSlot(net.minecraft.world.entity.EquipmentSlot.MAINHAND, drops.get(0).copy());
            Talk.say(h, Lines.has("flower." + path) ? "flower." + path : "flower.generic", Talk.P.EVENT);
        }
        enter(Act.FOLLOW, 0);
    }

    /** Ест ягоды с куста, когда голодный. */
    private void tickBerries() {
        BlockState st = spot == null ? null : h.level().getBlockState(spot);
        if (st == null || !(st.getBlock() instanceof net.minecraft.world.level.block.SweetBerryBushBlock)
                || st.getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE) < 2) {
            enter(Act.IDLE, 0);
            return;
        }
        Vec3 c = Vec3.atBottomCenterOf(spot);
        if (h.position().distanceTo(c) > 1.7) {
            if (--repathCd <= 0) {
                repathCd = 12;
                h.getNavigation().moveTo(c.x, c.y, c.z, 1.0);
            }
            if (actTicks <= 0) enter(Act.IDLE, 0);
            return;
        }
        h.getNavigation().stop();
        h.getLookControl().setLookAt(c.x, c.y, c.z, 20f, 40f);
        if (++counter == 10) {
            h.level().setBlock(spot, st.setValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE, 1), 2);
            h.level().playSound(null, spot, net.minecraft.sounds.SoundEvents.SWEET_BERRY_BUSH_PICK_BERRIES,
                    net.minecraft.sounds.SoundSource.BLOCKS, 1f, 1f);
            h.brain.startEating(new net.minecraft.world.item.ItemStack(net.minecraft.world.item.Items.SWEET_BERRIES), 24);
            h.brain.hunger = Math.max(0, h.brain.hunger - 30);
            Talk.say(h, "berries.eat", Talk.P.EVENT);
            enter(Act.IDLE, 0);
        }
    }

    /** Просто дойти до точки (выбраться из толкучки, вылезти из воды). */
    private void tickGoSpot() {
        if (spot == null) {
            enter(Act.IDLE, 0);
            return;
        }
        if (--repathCd <= 0) {
            repathCd = 10;
            h.getNavigation().moveTo(spot.getX() + 0.5, spot.getY(), spot.getZ() + 0.5, act == Act.ASHORE ? 1.4 : 1.0);
        }
        boolean there = h.position().distanceTo(Vec3.atBottomCenterOf(spot)) < 1.3;
        if (there || actTicks <= 0 || (act == Act.ASHORE && !h.isInWater() && counter++ > 10)) enter(Act.IDLE, 0);
    }

    private void tickBedSleep() {
        h.getNavigation().stop();
        if (!h.isSleeping() || actTicks <= 0) {
            if (h.isSleeping()) h.stopSleeping();
            enter(Act.STRETCH, 30);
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
                        && level.getBlockState(q.below()).isFaceSturdy(level, q.below(), Direction.UP)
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
                    || s.is(BlockTags.LEAVES) || s.is(BlockTags.CAMPFIRES) || s.is(BlockTags.BEDS)
                    || s.is(BlockTags.CROPS) || s.is(BlockTags.WOOL)) {
                return p;
            }
        }
        return randomSpotNear(base, 4);
    }

    /** Место без неба (под деревом, под крышей) неподалёку. */
    private BlockPos findShelter() {
        Level level = h.level();
        BlockPos base = h.blockPosition();
        for (int i = 0; i < 40; i++) {
            BlockPos p = randomSpotNear(base, 7);
            if (p != null && !level.canSeeSky(p)) return p;
        }
        return null;
    }

    /** Горящий костёр или печка рядом — погреться. */
    private BlockPos findCozy() {
        Level level = h.level();
        BlockPos base = h.blockPosition();
        for (BlockPos p : BlockPos.betweenClosed(base.offset(-7, -2, -7), base.offset(7, 2, 7))) {
            BlockState s = level.getBlockState(p);
            boolean lit = (s.getBlock() instanceof CampfireBlock && s.getValue(CampfireBlock.LIT))
                    || (s.getBlock() instanceof AbstractFurnaceBlock && s.getValue(AbstractFurnaceBlock.LIT));
            if (lit) return p.immutable();
        }
        return null;
    }

    private Entity findPrey() {
        AABB box = h.getBoundingBox().inflate(10, 3, 10);
        List<Entity> list = h.level().getEntities(h, box, e -> e.isAlive() &&
                (e instanceof Chicken || e instanceof Rabbit || e instanceof Parrot || e instanceof Bat
                        || (e instanceof ItemEntity ie && ie.getAge() > 40 && !HaroldBrain.isFish(ie.getItem()))));
        if (list.isEmpty()) return null;
        return list.get(RNG.nextInt(list.size()));
    }

    private Entity findFish() {
        AABB box = h.getBoundingBox().inflate(10, 4, 10);
        List<AbstractFish> list = h.level().getEntitiesOfClass(AbstractFish.class, box, Entity::isAlive);
        return list.isEmpty() ? null : list.get(RNG.nextInt(list.size()));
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
