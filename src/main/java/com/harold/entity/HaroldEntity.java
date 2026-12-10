package com.harold.entity;

import com.harold.brain.HaroldBrain;
import com.harold.brain.HaroldManager;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.damagesource.DamageSource;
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

import java.util.UUID;

/**
 * Гарольд. Тело — модель игрока со скином котёнка (масштаб 0.8),
 * мозги — HaroldBrain + цели движения.
 */
public class HaroldEntity extends PathfinderMob {
    private static final EntityDataAccessor<Boolean> SITTING =
            SynchedEntityData.defineId(HaroldEntity.class, EntityDataSerializers.BOOLEAN);

    @Nullable private UUID ownerId;
    public final HaroldBrain brain = new HaroldBrain(this);

    public HaroldEntity(EntityType<? extends PathfinderMob> type, Level level) {
        super(type, level);
        this.setPersistenceRequired();
        this.setCustomName(Component.literal("Гарольд"));
        this.setDropChance(EquipmentSlot.MAINHAND, 0.0f);
        if (this.getNavigation() instanceof GroundPathNavigation nav) {
            nav.setCanOpenDoors(true);
            nav.setCanFloat(true);
        }
    }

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
    }

    @Override
    protected void registerGoals() {
        this.goalSelector.addGoal(0, new FloatGoal(this));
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

    // ---------- позы ----------
    public boolean isSitting() {
        return this.entityData.get(SITTING);
    }

    public void setSitting(boolean sitting) {
        this.entityData.set(SITTING, sitting);
    }

    public void setCrouch(boolean crouch) {
        if (this.getPose() == Pose.SLEEPING) return;
        this.setPose(crouch ? Pose.CROUCHING : Pose.STANDING);
        this.setShiftKeyDown(crouch);
    }

    public void setNapping(boolean nap) {
        if (nap) {
            this.setSitting(false);
            this.setShiftKeyDown(false);
            this.setPose(Pose.SLEEPING);
        } else if (this.getPose() == Pose.SLEEPING) {
            this.setPose(Pose.STANDING);
        }
    }

    public boolean isNapping() {
        return this.getPose() == Pose.SLEEPING;
    }

    /** Встать в обычную позу. */
    public void standUp() {
        if (isSitting()) setSitting(false);
        if (getPose() != Pose.STANDING) setPose(Pose.STANDING);
        if (isShiftKeyDown()) setShiftKeyDown(false);
    }

    // ---------- жизнь ----------
    @Override
    public void tick() {
        super.tick();
        if (!this.level().isClientSide) {
            if (this.isDeadOrDying()) return;
            if (!HaroldManager.validate(this)) return;
            brain.tick();
        }
    }

    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (this.level().isClientSide) return super.hurt(source, amount);
        if (source.getEntity() instanceof Player) {
            // игрок не убьёт его с двух ударов — он котёнок, а не моб для фарма
            amount = Math.min(amount, 2.0f);
        }
        boolean wasNapping = isNapping();
        boolean result = super.hurt(source, amount);
        if (result) {
            if (wasNapping || isSitting()) standUp();
            brain.onHurt(source, amount);
        }
        return result;
    }

    @Override
    public boolean causeFallDamage(float fallDistance, float multiplier, DamageSource source) {
        return false; // коты приземляются на лапы
    }

    @Override
    public void die(DamageSource source) {
        if (!this.level().isClientSide) brain.onDeath(source);
        super.die(source);
    }

    @Override
    protected InteractionResult mobInteract(Player player, InteractionHand hand) {
        if (hand != InteractionHand.MAIN_HAND) return InteractionResult.PASS;
        if (this.level().isClientSide) return InteractionResult.SUCCESS;
        if (player instanceof ServerPlayer sp) {
            brain.onInteract(sp, player.getItemInHand(hand));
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

    @Override
    public boolean isPushedByFluid() {
        return true;
    }

    // ---------- сохранение ----------
    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        if (ownerId != null) tag.putUUID("HaroldOwner", ownerId);
        tag.putBoolean("HaroldSitting", isSitting());
        brain.save(tag);
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.hasUUID("HaroldOwner")) ownerId = tag.getUUID("HaroldOwner");
        setSitting(tag.getBoolean("HaroldSitting"));
        brain.load(tag);
    }
}
