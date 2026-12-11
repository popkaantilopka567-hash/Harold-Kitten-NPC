package com.harold.entity;

import com.harold.brain.HaroldBrain;
import com.harold.brain.HaroldManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.*;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.goal.FloatGoal;
import net.minecraft.world.entity.ai.goal.MeleeAttackGoal;
import net.minecraft.world.entity.ai.goal.OpenDoorGoal;
import net.minecraft.world.entity.ai.navigation.GroundPathNavigation;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.Level;
import org.jetbrains.annotations.Nullable;

import software.bernie.geckolib.animatable.GeoEntity;
import software.bernie.geckolib.animatable.instance.AnimatableInstanceCache;
import software.bernie.geckolib.animation.AnimatableManager;
import software.bernie.geckolib.animation.AnimationController;
import software.bernie.geckolib.util.GeckoLibUtil;

import java.util.UUID;

/**
 * Гарольд. Тело — модель игрока со скином котёнка (масштаб 0.8), без ника над головой.
 * Не умирает: при смертельном уроне падает в отключку — лежит, его нельзя толкать,
 * очнётся после трёх ударов игрока.
 */
public class HaroldEntity extends PathfinderMob implements GeoEntity {
    private static final EntityDataAccessor<Boolean> SITTING =
            SynchedEntityData.defineId(HaroldEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Boolean> KNOCKED =
            SynchedEntityData.defineId(HaroldEntity.class, EntityDataSerializers.BOOLEAN);
    private static final EntityDataAccessor<Integer> ANIM =
            SynchedEntityData.defineId(HaroldEntity.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> MOOD =
            SynchedEntityData.defineId(HaroldEntity.class, EntityDataSerializers.INT);

    /** Анимации рук/головы (рисует HaroldModel). */
    public static final int ANIM_NONE = 0, ANIM_GROOM = 1, ANIM_STRETCH = 2, ANIM_BEG = 3, ANIM_WAVE = 4,
            ANIM_HISS = 5, ANIM_STALK = 6, ANIM_HAPPY = 7, ANIM_FLINCH = 8, ANIM_SNIFF = 9, ANIM_YAWN = 10,
            ANIM_EAT = 11, ANIM_WORK = 12, ANIM_POUNCE = 13;

    private final AnimatableInstanceCache geoCache = GeckoLibUtil.createInstanceCache(this);

    @Nullable private UUID ownerId;
    public final HaroldBrain brain = new HaroldBrain(this);
    private int animTicks;

    public HaroldEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
        this.setDropChance(EquipmentSlot.MAINHAND, 0.0f);
        if (this.getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            nav.setCanFloat(true);
        }
        // кошки обходят воду и огонь стороной
        this.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.WATER, 8.0f);
        this.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.WATER_BORDER, 2.0f);
        this.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.DANGER_FIRE, 16.0f);
        this.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.DAMAGE_FIRE, -1.0f);
        this.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.POWDER_SNOW, -1.0f);
    }

    private float trackedFall;

    public static AttributeSupplier.Builder createAttributes() {
        return Mob.createMobAttributes()
                .add(Attributes.MAX_HEALTH, 30.0)
                .add(Attributes.MOVEMENT_SPEED, 0.32)
                .add(Attributes.ATTACK_DAMAGE, 3.0)
                .add(Attributes.ATTACK_KNOCKBACK, 0.2)
                .add(Attributes.FOLLOW_RANGE, 48.0)
                .add(Attributes.SCALE, 0.8);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(SITTING, false);
        builder.define(KNOCKED, false);
        builder.define(ANIM, ANIM_NONE);
        builder.define(MOOD, 0);
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
        this.goalSelector.addGoal(0, new HaroldEmergencyGoal(this));
        this.goalSelector.addGoal(1, new HaroldFleeGoal(this));
        this.goalSelector.addGoal(2, new MeleeAttackGoal(this, 1.35, true));
        this.goalSelector.addGoal(3, new HaroldBehaviorGoal(this));
        this.goalSelector.addGoal(4, new OpenDoorGoal(this, true));
        this.targetSelector.addGoal(1, new HaroldDefendGoal(this));
    }

    // ---------- хозяин ----------
    @Nullable
    public UUID getOwnerId() {
        return ownerId;
    }

    public void setOwnerId(@Nullable UUID id) {
        this.ownerId = id;
    }

    @Nullable
    public ServerPlayer getOwnerPlayer() {
        if (ownerId == null || this.level().isClientSide || this.getServer() == null) return null;
        return this.getServer().getPlayerList().getPlayer(ownerId);
    }

    // ---------- позы и анимации ----------
    public boolean isSitting() {
        return this.entityData.get(SITTING);
    }

    public void setSitting(boolean sitting) {
        if (isSitting() != sitting) this.entityData.set(SITTING, sitting);
    }

    public boolean isKnocked() {
        return this.entityData.get(KNOCKED);
    }

    public void setKnocked(boolean knocked) {
        this.entityData.set(KNOCKED, knocked);
        if (knocked) {
            setSitting(false);
            setShiftKeyDown(false);
            setPose(Pose.SLEEPING);
            setAnim(ANIM_NONE, 0);
        } else if (getPose() == Pose.SLEEPING) {
            setPose(Pose.STANDING);
        }
    }

    public int getAnim() {
        return this.entityData.get(ANIM);
    }

    public void setAnim(int anim, int ticks) {
        if (getAnim() != anim) this.entityData.set(ANIM, anim);
        this.animTicks = ticks;
    }

    public int getMoodId() {
        return this.entityData.get(MOOD);
    }

    public void syncMood(int mood) {
        if (getMoodId() != mood) this.entityData.set(MOOD, mood);
    }

    // =====================================================================
    //   GeckoLib: четыре контроллера — тело, действия, хвост, ушки
    // =====================================================================
    @Override
    public void registerControllers(AnimatableManager.ControllerRegistrar controllers) {
        controllers.add(new AnimationController<>(this, "base", 4, HaroldAnimations::base)
                .setAnimationSpeedHandler(HaroldAnimations::baseSpeed));
        controllers.add(new AnimationController<>(this, "action", 3, HaroldAnimations::action));
        controllers.add(new AnimationController<>(this, "tail", 6, HaroldAnimations::tail));
        controllers.add(new AnimationController<>(this, "ears", 4, HaroldAnimations::ears));
    }

    @Override
    public AnimatableInstanceCache getAnimatableInstanceCache() {
        return geoCache;
    }

    public void setCrouch(boolean crouch) {
        if (this.getPose() == Pose.SLEEPING) return;
        Pose want = crouch ? Pose.CROUCHING : Pose.STANDING;
        if (getPose() != want) this.setPose(want);
        this.setShiftKeyDown(crouch);
    }

    public void setNapping(boolean nap) {
        if (isKnocked()) return;
        if (nap) {
            this.setSitting(false);
            this.setShiftKeyDown(false);
            if (getPose() != Pose.SLEEPING) this.setPose(Pose.SLEEPING);
        } else if (this.getPose() == Pose.SLEEPING) {
            if (isSleeping()) stopSleeping();
            this.setPose(Pose.STANDING);
        }
    }

    public boolean isNapping() {
        return this.getPose() == Pose.SLEEPING && !isKnocked();
    }

    /** Встать в обычную позу (сразу, без задержек). */
    public void standUp() {
        if (isKnocked()) return;
        if (isSleeping()) stopSleeping();
        setSitting(false);
        if (getPose() != Pose.STANDING) setPose(Pose.STANDING);
        if (isShiftKeyDown()) setShiftKeyDown(false);
    }

    // ---------- без ника ----------
    @Override
    public boolean shouldShowName() {
        return false;
    }

    // ---------- жизнь ----------
    @Override
    public void tick() {
        super.tick();
        if (this.level().isClientSide) return;
        if (this.isDeadOrDying()) return;
        if (!HaroldManager.validate(this)) return;
        if (animTicks > 0 && --animTicks == 0) setAnim(ANIM_NONE, 0);
        // защита от "ходьбы сидя": если двигается — сразу встаёт
        if (isSitting() && (!getNavigation().isDone() || getDeltaMovement().horizontalDistanceSqr() > 0.0025)) {
            setSitting(false);
        }
        if (getAnim() == ANIM_GROOM && !getNavigation().isDone()) setAnim(ANIM_NONE, 0);
        // падение: запоминаем высоту и реагируем на приземление
        if (!onGround() && this.fallDistance > trackedFall) trackedFall = this.fallDistance;
        if (onGround() && trackedFall > 0) {
            float f = trackedFall;
            trackedFall = 0;
            if (!isKnocked()) brain.onLanded(f);
        }
        if (isKnocked()) {
            clearFire();
            if (getY() < level().getMinBuildHeight() - 8) {
                // упал в пустоту в отключке — переносим к хозяину, там и будет лежать
                ServerPlayer owner = getOwnerPlayer();
                if (owner != null && owner.level() == level()) {
                    var spot = HaroldManager.findSafeSpot(level(), owner.blockPosition(), 1, 3);
                    var pos = spot != null ? spot : owner.position();
                    teleportTo(pos.x, pos.y, pos.z);
                }
            }
            setDeltaMovement(0, Math.min(0, getDeltaMovement().y), 0);
            getNavigation().stop();
            setTarget(null);
            if (getPose() != Pose.SLEEPING) setPose(Pose.SLEEPING);
            brain.tickKnocked();
            return;
        }
        brain.tick();
    }

    /** В отключке ИИ не работает вообще. */
    @Override
    protected boolean isImmobile() {
        return isKnocked() || isSleeping() || super.isImmobile();
    }

    /** Монстры не трогают его, пока он в отключке. */
    @Override
    public boolean canBeSeenAsEnemy() {
        return !isKnocked() && super.canBeSeenAsEnemy();
    }

    @Override
    public boolean isPushable() {
        return !isKnocked() && super.isPushable();
    }

    @Override
    public boolean isPushedByFluid() {
        return !isKnocked();
    }

    @Override
    public void push(Entity entity) {
        if (isKnocked()) return;
        super.push(entity);
        if (!this.level().isClientSide && entity instanceof Player p) brain.onPushed(p);
    }

    @Override
    protected void doPush(Entity entity) {
        if (isKnocked()) return;
        super.doPush(entity);
        if (!this.level().isClientSide && entity instanceof Player p) brain.onPushed(p);
    }

    @Override
    public void knockback(double strength, double x, double z) {
        if (isKnocked()) return;
        super.knockback(strength, x, z);
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide) return super.hurt(source, amount);

        if (isKnocked()) {
            if (source.is(DamageTypes.GENERIC_KILL)) {
                setKnocked(false);
                return super.hurt(source, amount);
            }
            if (source.getEntity() instanceof ServerPlayer p) {
                brain.onKnockedHit(p, source);
            }
            return false;
        }

        if (source.getEntity() instanceof Player) {
            // игрок не "убьёт" его с двух ударов — он котёнок, а не моб для фарма
            amount = Math.min(amount, 2.0f);
        }
        boolean result = super.hurt(source, amount);
        if (result && !isKnocked() && isAlive()) {
            standUp();
            brain.onHurt(source, amount);
        }
        return result;
    }

    @Override
    public boolean causeFallDamage(float fallDistance, float multiplier, DamageSource source) {
        return false; // коты приземляются на лапы
    }

    /** Вместо смерти — отключка. По-настоящему умирает только от /kill. */
    @Override
    public void die(DamageSource source) {
        if (!this.level().isClientSide && !source.is(DamageTypes.GENERIC_KILL)) {
            this.setHealth(1.0f);
            this.deathTime = 0;
            if (source.is(DamageTypes.FELL_OUT_OF_WORLD)) {
                ServerPlayer owner = getOwnerPlayer();
                if (owner != null) HaroldManager.teleportNear(this, owner, true);
            }
            brain.onKnockedOut(source);
            return;
        }
        if (!this.level().isClientSide) brain.onDeath(source);
        super.die(source);
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (this.level().isClientSide) return InteractionResult.SUCCESS;
        if (player instanceof ServerPlayer sp) {
            if (isKnocked()) brain.onKnockedInteract(sp);
            else brain.onInteract(sp, player.getItemInHand(hand));
        }
        return InteractionResult.SUCCESS;
    }

    @Nullable
    @Override
    protected SoundEvent getHurtSound(DamageSource source) {
        return null; // злое мяу играет через субтитры
    }

    @Nullable
    @Override
    protected SoundEvent getDeathSound() {
        return null;
    }

    @Override
    public boolean removeWhenFarAway(double distance) {
        return false;
    }

    // ---------- сохранение ----------
    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) tag.putUUID("HaroldOwner", ownerId);
        tag.putBoolean("HaroldSitting", isSitting());
        tag.putBoolean("HaroldKnocked", isKnocked());
        brain.save(tag);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        this.setCustomName(null); // старые сохранения могли быть с ником
        if (tag.hasUUID("HaroldOwner")) ownerId = tag.getUUID("HaroldOwner");
        setSitting(tag.getBoolean("HaroldSitting"));
        if (tag.getBoolean("HaroldKnocked")) setKnocked(true);
        brain.load(tag);
        brain.restoreHand();
    }
}
