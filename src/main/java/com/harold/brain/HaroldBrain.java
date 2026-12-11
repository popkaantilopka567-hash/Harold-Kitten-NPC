package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.particles.ItemParticleOption;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.Vec3;

import java.util.Random;

/**
 * Внутреннее состояние Гарольда: настроение, голод, скука, обиды,
 * реакция на удары, кормёжку и поглаживания. Движением управляет HaroldBehaviorGoal,
 * а сюда он заглядывает за "просьбами" (pendingAct).
 */
public class HaroldBrain {
    private static final Random RNG = new Random();
    private final HaroldEntity h;

    public Mood mood = Mood.CALM;
    public long moodUntil;
    public boolean stay;
    public BlockPos stayPos;
    public int hunger = 20;       // 0..100
    public int boredom = 0;       // 0..100
    public long sulkUntil;

    // речь
    public long busyUntil, nextAmbient = 600, lastHitLineTick;

    // просьбы к поведению
    public Act pendingAct;
    public int pendingDuration;
    public BlockPos pendingPos;
    public Entity pendingEntity;
    public Vec3 threatPos;

    // удары и ласка
    private int recentHits;
    private long lastHitTick = -1000, lastHurtTick = -1000;
    private int petStreak;
    private long lastPetTick = -1000;
    private boolean swipedThisSulk;

    // еда
    public int eatTicks;
    private ItemStack eating = ItemStack.EMPTY;

    private int secondCounter;
    private int bedIdle;

    public enum Act {
        FOLLOW, IDLE, LOOK_AROUND, STARE, SNIFF, SIT, NAP, WANDER, CHASE, GROOM,
        SULK, HOP, CROUCH_GREET, BEG, HIDE, NAP_NEAR, GO_TO,
        FLINCH, SHUFFLE, SHELTER, COZY, ZOOMIES, RUB, WATCH_POS, FISH_WATCH, HISS, GIFT, WAVE, STRETCH, EAT_DROPPED, PICKUP, PILLAR, BED_SLEEP, WORK,
        YIELD, SURVEY, LISTEN, EXAMINE, CRYSTAL, PICK_FLOWER, BERRIES, CROWD, ASHORE
    }

    // отключка
    private int koHits;
    private long lastKoHitTick = -1000, knockedAt, lastKoTalk;
    private boolean koByOwner;
    // толчки
    private long lastPushReact = -1000;
    // подарок
    public ItemStack giftItem = ItemStack.EMPTY;

    public HaroldBrain(HaroldEntity h) {
        this.h = h;
    }

    // ---------- доступ к памяти ----------
    public HaroldMemory.Profile profile() {
        if (h.getServer() == null || h.getOwnerId() == null) return null;
        return HaroldMemory.get(h.getServer()).profile(h.getOwnerId(), null);
    }

    public int affection() {
        HaroldMemory.Profile p = profile();
        return p == null ? 0 : p.affection;
    }

    public void addAffection(int d) {
        HaroldMemory.Profile p = profile();
        if (p != null) {
            p.addAffection(d);
            dirty();
        }
    }

    public void dirty() {
        if (h.getServer() != null) HaroldMemory.get(h.getServer()).setDirty();
    }

    public long now() {
        return h.level().getGameTime();
    }

    public long day() {
        return h.level().getDayTime() / 24000L;
    }

    // ---------- настроение ----------
    public void setMood(Mood m, int ticks) {
        if (mood == Mood.SULKING && m != Mood.SULKING && now() < sulkUntil && m != Mood.HAPPY) return;
        mood = m;
        moodUntil = now() + ticks;
        h.syncMood(m.ordinal());
    }

    public void request(Act act, int duration) {
        request(act, duration, null, null);
    }

    public void request(Act act, int duration, BlockPos pos, Entity entity) {
        pendingAct = act;
        pendingDuration = duration;
        pendingPos = pos;
        pendingEntity = entity;
    }

    public boolean isSulking() {
        return mood == Mood.SULKING && now() < sulkUntil;
    }

    public void startSulk(int ticks) {
        mood = Mood.SULKING;
        sulkUntil = now() + ticks;
        moodUntil = sulkUntil;
        swipedThisSulk = false;
        request(Act.SULK, ticks);
    }

    public void forgive() {
        sulkUntil = 0;
        mood = Mood.CALM;
        moodUntil = now() + 200;
        recentHits = 0;
    }

    // ---------- тик ----------
    public void tick() {
        if (eatTicks > 0) tickEating();

        if (++secondCounter < 20) return;
        secondCounter = 0;
        h.syncMood(isSulking() ? Mood.SULKING.ordinal() : mood.ordinal());
        long now = now();

        // настроение возвращается к базовому
        if (now > moodUntil && mood != Mood.CALM) {
            if (mood == Mood.SULKING) {
                mood = Mood.CALM;
                Talk.say(h, "sulk.end", Talk.P.EVENT);
            } else {
                mood = affection() <= -30 ? Mood.GRUMPY : Mood.CALM;
            }
        }

        if (hunting && (h.getTarget() == null || !h.getTarget().isAlive())) {
            if (h.getTarget() == null) Talk.say(h, "hunger.hunt_fail", Talk.P.EVENT);
            hunting = false;
        }
        // не гоняться за мобом на другом конце карты
        LivingEntity target = h.getTarget();
        if (target != null) {
            net.minecraft.server.level.ServerPlayer owner = h.getOwnerPlayer();
            boolean tooFar = target.distanceTo(h) > 20 || !target.isAlive()
                    || (owner != null && owner.level() == h.level() && owner.distanceTo(h) > 24);
            if (tooFar) h.setTarget(null);
        }

        tickBody(now);

        // спит в кровати, а хозяин уже встал — тоже встаёт
        if (h.isSleeping()) {
            ServerPlayer o = h.getOwnerPlayer();
            if (o == null || !o.isSleeping()) {
                if (++bedIdle > 4) {
                    h.stopSleeping();
                    h.standUp();
                    bedIdle = 0;
                }
            } else bedIdle = 0;
        }

        // голод растёт примерно на 1 в 30 секунд
        if (now % 600 < 20) hunger = Math.min(100, hunger + 1);
        // скука растёт, если с ним не играют
        if (now % 300 < 20) boredom = Math.min(100, boredom + 1);

        // лечится потихоньку
        if (h.isAlive() && h.getHealth() < h.getMaxHealth() && now - lastHurtTick > 200 && now % 80 < 20) {
            h.heal(1.0f);
        }
    }

    private void tickEating() {
        eatTicks--;
        if (!(h.level() instanceof ServerLevel level)) return;
        if (eatTicks % 5 == 0 && !eating.isEmpty()) {
            level.playSound(null, h.blockPosition(), SoundEvents.GENERIC_EAT, SoundSource.NEUTRAL, 0.5f, 1.3f + RNG.nextFloat() * 0.3f);
            level.sendParticles(new ItemParticleOption(ParticleTypes.ITEM, eating),
                    h.getX(), h.getEyeY() - 0.2, h.getZ(), 5, 0.12, 0.08, 0.12, 0.04);
        }
        if (eatTicks <= 0) {
            eating = ItemStack.EMPTY;
            restoreHand();
            level.playSound(null, h.blockPosition(), SoundEvents.PLAYER_BURP, SoundSource.NEUTRAL, 0.35f, 1.6f);
        }
    }

    // ---------- удары ----------
    public void onHurt(DamageSource source, float amount) {
        long now = now();
        lastHurtTick = now;
        Entity att = source.getEntity();
        // сразу встаёт и отскакивает — даже если сидел, лежал или умывался
        h.standUp();
        threatPos = att != null ? att.position() : h.position().add(RNG.nextGaussian(), 0, RNG.nextGaussian());
        h.setAnim(HaroldEntity.ANIM_FLINCH, 10);
        request(Act.FLINCH, 26);

        if (att instanceof ServerPlayer p) {
            recentHits = (now - lastHitTick < 200) ? recentHits + 1 : 1;
            lastHitTick = now;
            boolean isOwner = p.getUUID().equals(h.getOwnerId());
            HaroldMemory.Profile pr = profile();
            boolean firstEver = false;
            if (pr != null && isOwner) {
                pr.totalHits++;
                pr.sessionHits++;
                firstEver = pr.totalHits == 1;
                pr.addAffection(-5);
                if (recentHits == 4) pr.remember("hit_many", "", day());
                dirty();
            }
            setMood(Mood.ANGRY, 600);

            String group;
            if (!isOwner) group = "hit.stranger";
            else if (recentHits == 1) group = firstEver ? "hit.first_ever" : "hit.first";
            else if (recentHits <= 3) group = "hit.few";
            else group = "hit.many";

            if (now - lastHitLineTick >= 14) {
                lastHitLineTick = now;
                Talk.sayAngry(h, group, Talk.P.URGENT);
            } else {
                Talk.soundOnly(h, true);
            }

            if (recentHits >= 4 && isOwner) {
                if (!isSulking()) startSulk(1400 + RNG.nextInt(800));
                else request(Act.SULK, 1200);
                // царапнуть в ответ — один раз за обиду, и совсем легонько
                if (!swipedThisSulk && RNG.nextFloat() < 0.6f && h.distanceTo(p) < 3.0f) {
                    swipedThisSulk = true;
                    h.swing(InteractionHand.MAIN_HAND);
                    p.hurt(h.damageSources().mobAttack(h), 1.0f);
                    HaroldManager.schedule(12, () -> Talk.sayAngry(h, "hit.swipe", Talk.P.URGENT));
                }
            }
            return;
        }

        if (att instanceof LivingEntity mob) {
            setMood(Mood.ANGRY, 300);
            if (h.getTarget() == null && mob instanceof net.minecraft.world.entity.monster.Enemy
                    && !(mob instanceof net.minecraft.world.entity.monster.Creeper) && canFight()) h.setTarget(mob);
            Talk.sayAngry(h, "hit.mob", Talk.P.EVENT, "mob", WorldWatcher.mobName(mob));
        } else if (source.is(DamageTypeTags.IS_FIRE)) {
            Talk.sayAngry(h, "hurt.fire", Talk.P.EVENT);
        } else if (source.is(DamageTypeTags.IS_DROWNING)) {
            Talk.sayAngry(h, "hurt.drown", Talk.P.EVENT);
        } else if (source.is(DamageTypeTags.IS_EXPLOSION)) {
            Talk.sayAngry(h, "hurt.explosion", Talk.P.URGENT);
        } else {
            Talk.soundOnly(h, true);
        }

        if (h.getHealth() <= 8.0f && now - lastHurtLowTick > 400) {
            lastHurtLowTick = now;
            HaroldManager.schedule(25, () -> Talk.sayAngry(h, "hurt.low", Talk.P.URGENT));
        }
    }

    private long lastHurtLowTick = -1000;

    public void onDeath(DamageSource source) {
        HaroldMemory.Profile pr = profile();
        boolean byOwner = source.getEntity() instanceof ServerPlayer sp && sp.getUUID().equals(h.getOwnerId());
        if (pr != null) {
            pr.haroldDeaths++;
            pr.sessionHaroldDied = true;
            if (byOwner) {
                pr.sessionKilledByOwner = true;
                pr.addAffection(-25);
            }
            pr.remember(byOwner ? "harold_killed_by_owner" : "harold_died", WorldWatcher.causeKey(source), day());
            dirty();
        }
        Talk.sayAngry(h, byOwner ? "death.by_owner" : "death", Talk.P.URGENT);
        HaroldManager.onHaroldDied(h);
    }

    // ---------- руки игрока ----------
    public void onInteract(ServerPlayer p, ItemStack stack) {
        long now = now();
        if (eatTicks > 0) return;
        boolean isOwner = p.getUUID().equals(h.getOwnerId());
        boredom = Math.max(0, boredom - 15);

        if (isFish(stack)) {
            feedFish(p, stack, isOwner);
            return;
        }
        if (stack.is(Items.PUFFERFISH)) {
            setMood(Mood.GRUMPY, 600);
            addAffection(-3);
            Talk.sayAngry(h, "eat.puffer", Talk.P.REPLY);
            return;
        }
        if (stack.is(Items.MILK_BUCKET)) {
            if (!p.getAbilities().instabuild) p.setItemInHand(InteractionHand.MAIN_HAND, new ItemStack(Items.BUCKET));
            startEating(new ItemStack(Items.MILK_BUCKET), 30);
            hunger = Math.max(0, hunger - 25);
            addAffection(3);
            setMood(Mood.HAPPY, 600);
            Talk.say(h, "eat.milk", Talk.P.REPLY);
            return;
        }
        if (stack.has(DataComponents.FOOD)) {
            boolean meat = stack.is(Items.COOKED_CHICKEN) || stack.is(Items.COOKED_BEEF) || stack.is(Items.COOKED_PORKCHOP)
                    || stack.is(Items.COOKED_MUTTON) || stack.is(Items.COOKED_RABBIT) || stack.is(Items.CHICKEN);
            if (meat && hunger > 45 && RNG.nextFloat() < 0.6f) {
                ItemStack one = stack.copyWithCount(1);
                if (!p.getAbilities().instabuild) stack.shrink(1);
                startEating(one, 30);
                hunger = Math.max(0, hunger - 40);
                addAffection(2);
                Talk.say(h, "eat.meat_ok", Talk.P.REPLY);
            } else {
                setMood(Mood.GRUMPY, 200);
                Talk.say(h, "eat.refuse", Talk.P.REPLY, "item", stack.getHoverName().getString().toLowerCase());
            }
            return;
        }
        if (stack.isEmpty() && p.isShiftKeyDown()) {
            toggleStay(p);
            return;
        }
        if (p.isShiftKeyDown() && isOwner && !stack.isEmpty()) {
            enchant(p, false);
            return;
        }
        if (stack.isEmpty()) {
            pet(p, now, isOwner);
            return;
        }
        if (stack.is(Items.NAME_TAG)) {
            Talk.say(h, "interact.nametag", Talk.P.REPLY);
            return;
        }
        Talk.say(h, "interact.item", Talk.P.REPLY, "item", stack.getHoverName().getString().toLowerCase());
    }

    public static boolean isFish(ItemStack s) {
        return s.is(Items.COD) || s.is(Items.SALMON) || s.is(Items.COOKED_COD) || s.is(Items.COOKED_SALMON) || s.is(Items.TROPICAL_FISH);
    }

    private void feedFish(ServerPlayer p, ItemStack stack, boolean isOwner) {
        if (hunger < 8 && RNG.nextFloat() < 0.7f) {
            Talk.say(h, "eat.full", Talk.P.REPLY);
            return;
        }
        boolean cooked = stack.is(Items.COOKED_COD) || stack.is(Items.COOKED_SALMON);
        ItemStack one = stack.copyWithCount(1);
        if (!p.getAbilities().instabuild) stack.shrink(1);
        startEating(one, 32);
        hunger = 0;
        boolean wasSulking = isSulking();
        HaroldMemory.Profile pr = profile();
        if (pr != null && isOwner) {
            pr.fishEaten++;
            pr.sessionFish++;
            pr.pendingXp += 2;
            pr.addAffection(wasSulking ? 10 : 6);
            if (pr.fishEaten == 1) pr.remember("first_fish", "", day());
            else if (pr.fishEaten % 15 == 0) pr.remember("fish_feast", String.valueOf(pr.fishEaten), day());
            dirty();
        }
        if (wasSulking) {
            forgive();
            setMood(Mood.HAPPY, 1200);
            Talk.say(h, "eat.forgive", Talk.P.URGENT);
        } else {
            setMood(Mood.HAPPY, 1200);
            String g = (pr != null && pr.fishEaten == 1) ? "eat.fish.first" : cooked ? "eat.cooked" : "eat.fish";
            Talk.say(h, g, Talk.P.REPLY);
        }
        hearts(4);
    }

    public void startEating(ItemStack stack, int ticks) {
        eating = stack;
        eatTicks = ticks;
        h.getNavigation().stop();
        h.standUp();
        h.setItemSlot(EquipmentSlot.MAINHAND, stack.copy());
        h.setAnim(HaroldEntity.ANIM_EAT, ticks);
    }

    private void pet(ServerPlayer p, long now, boolean isOwner) {
        if (now - lastPetTick < 8) return;
        petStreak = (now - lastPetTick < 140) ? petStreak + 1 : 1;
        lastPetTick = now;
        HaroldMemory.Profile pr = profile();
        if (isSulking()) {
            if (RNG.nextFloat() < 0.25f) {
                sulkUntil -= 300;
                Talk.say(h, "pet.sulk_soften", Talk.P.REPLY);
            } else {
                Talk.say(h, "pet.sulk", Talk.P.REPLY);
            }
            return;
        }
        if (petStreak >= 6) {
            setMood(Mood.GRUMPY, 300);
            Talk.say(h, "pet.too_much", Talk.P.REPLY);
            threatPos = p.position();
            request(Act.SHUFFLE, 40);
            petStreak = 0;
            return;
        }
        if (pr != null && isOwner) {
            pr.pets++;
            if (petStreak == 1) pr.addAffection(1);
            dirty();
        }
        setMood(Mood.HAPPY, 400);
        h.setAnim(HaroldEntity.ANIM_HAPPY, 25);
        hearts(1 + RNG.nextInt(2));
        if (petStreak == 1 || RNG.nextFloat() < 0.4f) {
            Talk.say(h, "pet", Talk.P.REPLY);
        } else {
            Talk.soundOnly(h, false);
        }
        if (isOwner && pr != null && pr.has(Skills.PURR) && now - lastPurrBuff > 600) {
            lastPurrBuff = now;
            p.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.REGENERATION, 120, 0));
            HaroldManager.schedule(40, () -> Talk.say(h, "skill.purr", Talk.P.EVENT));
        }
    }

    public void toggleStay(ServerPlayer p) {
        stay = !stay;
        if (stay) {
            stayPos = h.blockPosition();
            Talk.say(h, "cmd.stay", Talk.P.REPLY);
        } else {
            Talk.say(h, "cmd.follow", Talk.P.REPLY);
        }
    }

    public void hearts(int n) {
        if (h.level() instanceof ServerLevel level) {
            level.sendParticles(ParticleTypes.HEART, h.getX(), h.getEyeY() + 0.3, h.getZ(), n, 0.3, 0.2, 0.3, 0.02);
        }
    }

    public void angryParticles() {
        if (h.level() instanceof ServerLevel level) {
            level.sendParticles(ParticleTypes.ANGRY_VILLAGER, h.getX(), h.getEyeY() + 0.3, h.getZ(), 2, 0.3, 0.2, 0.3, 0.02);
        }
    }

    // ---------- толчки ----------
    public void onPushed(Player p) {
        long now = now();
        notePush();
        if (now - lastPushReact < 15 || eatTicks > 0) return;
        boolean lounging = h.isSitting() || h.isNapping() || h.isShiftKeyDown();
        if (!lounging) {
            if (now - lastPushReact > 2400 && RNG.nextFloat() < 0.02f) {
                lastPushReact = now;
                Talk.say(h, "push.walk", Talk.P.EVENT);
            }
            return;
        }
        lastPushReact = now;
        h.standUp();
        threatPos = p.position();
        request(Act.SHUFFLE, 30);
        if (RNG.nextFloat() < 0.7f) Talk.say(h, isSulking() ? "push.sulk" : "push", Talk.P.REPLY);
    }

    // ---------- отключка ----------
    public void onKnockedOut(DamageSource source) {
        HaroldMemory.Profile pr = profile();
        koByOwner = source.getEntity() instanceof ServerPlayer sp && sp.getUUID().equals(h.getOwnerId());
        if (pr != null) {
            pr.haroldDeaths++;
            pr.sessionHaroldDied = true;
            if (koByOwner) {
                pr.sessionKilledByOwner = true;
                pr.addAffection(-20);
            }
            pr.remember(koByOwner ? "harold_killed_by_owner" : "harold_died", WorldWatcher.causeKey(source), day());
            dirty();
        }
        eatTicks = 0;
        if (job != null) stopJob(false);
        if (!giftItem.isEmpty()) { bagAdd(giftItem); giftItem = ItemStack.EMPTY; }
        restoreHand();
        h.getNavigation().stop();
        h.setTarget(null);
        h.setSprinting(false);
        h.setKnocked(true);
        h.setDeltaMovement(0, Math.min(0, h.getDeltaMovement().y), 0);
        koHits = 0;
        knockedAt = now();
        lastKoTalk = now();
        mood = Mood.CALM;
        sulkUntil = 0;
        Talk.sayAngry(h, koByOwner ? "ko.down.by_owner" : "ko.down", Talk.P.URGENT);
        if (h.level() instanceof ServerLevel level) {
            level.sendParticles(ParticleTypes.POOF, h.getX(), h.getY() + 0.3, h.getZ(), 8, 0.3, 0.1, 0.3, 0.02);
        }
    }

    public void tickKnocked() {
        long now = now();
        if (now - knockedAt > 100 && koHits > 0 && now - lastKoHitTick > 200) koHits = 0; // будить надо подряд
        if (now % 30 == 0 && h.level() instanceof ServerLevel level) {
            // "звёздочки" над головой
            level.sendParticles(ParticleTypes.CRIT, h.getX(), h.getY() + 0.5, h.getZ(), 2, 0.25, 0.05, 0.25, 0.0);
        }
        if (now - lastKoTalk > 900 + RNG.nextInt(600)) {
            lastKoTalk = now;
            ServerPlayer owner = h.getOwnerPlayer();
            if (owner != null && owner.level() == h.level() && owner.distanceTo(h) < 16) {
                Talk.say(h, "ko.idle", Talk.P.EVENT);
            }
        }
    }

    public void onKnockedHit(ServerPlayer p, DamageSource source) {
        long now = now();
        if (now - lastKoHitTick < 6) return;
        lastKoHitTick = now;
        koHits++;
        h.level().broadcastDamageEvent(h, source);
        if (koHits < 3) {
            Talk.say(h, koHits == 1 ? "ko.hit1" : "ko.hit2", Talk.P.URGENT);
            return;
        }
        wakeFromKnockout(p);
    }

    public void onKnockedInteract(ServerPlayer p) {
        long now = now();
        if (now - lastPetTick < 20) return;
        lastPetTick = now;
        Talk.say(h, "ko.pet", Talk.P.REPLY);
    }

    public void wakeFromKnockout(ServerPlayer waker) {
        koHits = 0;
        h.setKnocked(false);
        h.standUp();
        h.setHealth(Math.max(h.getHealth(), 12.0f));
        h.setAnim(HaroldEntity.ANIM_STRETCH, 30);
        request(Act.STRETCH, 30);
        lastHurtTick = now();
        boolean ownerWoke = waker != null && waker.getUUID().equals(h.getOwnerId());
        if (koByOwner) {
            setMood(Mood.GRUMPY, 2400);
            Talk.sayAngry(h, "ko.wake.by_owner", Talk.P.URGENT);
        } else {
            setMood(Mood.CALM, 600);
            Talk.say(h, ownerWoke ? "ko.wake" : "ko.wake.stranger", Talk.P.URGENT);
            if (ownerWoke) addAffection(2);
        }
        koByOwner = false;
    }

    /** Котик приносит подарок (как ванильные кошки по утрам). */
    public void prepareGift() {
        String[] pool = {"string", "feather", "rabbit_hide", "rotten_flesh", "cod", "salmon", "rabbit_foot", "phantom_membrane", "chicken"};
        int[] weights = {22, 22, 12, 14, 10, 6, 3, 3, 8};
        int total = 0;
        for (int w : weights) total += w;
        int r = RNG.nextInt(total);
        String pick = pool[0];
        for (int i = 0; i < pool.length; i++) {
            if ((r -= weights[i]) < 0) {
                pick = pool[i];
                break;
            }
        }
        net.minecraft.world.item.Item item = net.minecraft.core.registries.BuiltInRegistries.ITEM.get(
                net.minecraft.resources.ResourceLocation.withDefaultNamespace(pick));
        giftItem = new ItemStack(item);
        h.setItemSlot(EquipmentSlot.MAINHAND, giftItem.copy());
        request(Act.GIFT, 400);
    }

    public void deliverGift(ServerPlayer owner) {
        if (giftItem.isEmpty() || !(h.level() instanceof ServerLevel level)) return;
        restoreHand();
        net.minecraft.world.entity.item.ItemEntity ie = new net.minecraft.world.entity.item.ItemEntity(
                level, h.getX(), h.getEyeY() - 0.3, h.getZ(), giftItem.copy());
        Vec3 dir = owner.position().subtract(h.position()).normalize().scale(0.18);
        ie.setDeltaMovement(dir.x, 0.2, dir.z);
        ie.setPickUpDelay(10);
        level.addFreshEntity(ie);
        String path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(giftItem.getItem()).getPath();
        giftItem = ItemStack.EMPTY;
        h.setAnim(HaroldEntity.ANIM_HAPPY, 30);
        Talk.say(h, Lines.has("gift." + path) ? "gift." + path : "gift", Talk.P.REPLY);
        HaroldMemory.Profile pr = profile();
        if (pr != null && !pr.rememberedEver("first_gift")) {
            pr.remember("first_gift", path, day());
            dirty();
        }
    }

    /** Подобрать рыбу, которую игрок бросил на землю. */
    public void eatDroppedFish(net.minecraft.world.entity.item.ItemEntity ie) {
        if (eatTicks > 0 || !ie.isAlive()) return;
        ItemStack st = ie.getItem();
        ItemStack one = st.copyWithCount(1);
        st.shrink(1);
        if (st.isEmpty()) ie.discard();
        else ie.setItem(st);
        startEating(one, 32);
        hunger = 0;
        setMood(Mood.HAPPY, 1200);
        boolean wasSulking = isSulking();
        if (wasSulking) forgive();
        HaroldMemory.Profile pr = profile();
        if (pr != null) {
            pr.fishEaten++;
            pr.sessionFish++;
            pr.addAffection(wasSulking ? 8 : 4);
            dirty();
        }
        Talk.say(h, wasSulking ? "eat.forgive" : "eat.floor", Talk.P.REPLY);
        hearts(3);
    }

    // =====================================================================
    //   Тело: усталость, вода, падения, замуровали (по мотивам мода Бори)
    // =====================================================================
    public float energy = 100f;
    private boolean tiredMod, wasInWater;
    private long faintUntil, lastPushTick = -1000, lastWaterLine = -10000, lastWalledCheck;
    private int walledSecs, walledBreaks;
    public boolean hunting, huntAllowed = true;
    public long lastHuntDay = -10;

    public boolean isFainted() {
        return now() < faintUntil;
    }

    private void tickBody(long now) {
        ServerPlayer owner = h.getOwnerPlayer();
        // --- усталость ---
        boolean resting = h.isNapping() || h.isSleeping() || h.isSitting();
        if (resting) energy += h.isSleeping() || h.isNapping() ? 1.5f : 0.6f;
        else if (h.isSprinting()) energy -= 0.35f;
        else if (job != null) energy -= 0.25f;
        else if (h.getNavigation().isInProgress()) energy -= 0.05f;
        else energy += 0.15f;
        if (h.level().isNight() && !resting) energy -= 0.03f;
        energy = Math.max(0f, Math.min(100f, energy));
        if (energy < 30f && !tiredMod) {
            tiredMod = true;
            speedMod(-0.15);
            Talk.say(h, "tired", Talk.P.EVENT);
        } else if (energy > 60f && tiredMod) {
            tiredMod = false;
            speedMod(0);
            Talk.say(h, "tired.rested", Talk.P.EVENT);
        }
        if (energy < 6f && !isFainted() && !h.isNapping() && h.getTarget() == null) {
            faintUntil = now + 500;
            energy = 15f;
            if (job != null) stopJob(false);
            Talk.say(h, "faint", Talk.P.URGENT);
            request(Act.NAP, 500);
        }
        if (tiredMod && !isFainted() && owner != null && WorldWatcher.afkTicks(owner) > 200 && !h.isNapping() && RNG.nextInt(30) == 0) {
            Talk.say(h, "tired.rest", Talk.P.EVENT);
            request(Act.NAP, 600);
        }

        // --- вода: кошки не любят ---
        boolean inWater = h.isInWater();
        if (inWater && !wasInWater && now - lastWaterLine > 600) {
            lastWaterLine = now;
            if (now - lastPushTick < 60) {
                addAffection(-2);
                setMood(Mood.GRUMPY, 1200);
                Talk.sayAngry(h, "push.water", Talk.P.URGENT);
            } else {
                Talk.sayAngry(h, "water.in", Talk.P.EVENT);
            }
        }
        if (!inWater && wasInWater && now - lastWaterLine > 100) {
            lastWaterLine = now;
            HaroldManager.schedule(10, () -> Talk.say(h, "water.out", Talk.P.EVENT));
            h.level().playSound(null, h.blockPosition(), SoundEvents.WOLF_SHAKE, SoundSource.NEUTRAL, 0.6f, 1.5f);
        }
        if (inWater && (owner == null || !owner.isInWater()) && !(pendingAct == Act.ASHORE)) {
            Vec3 land = HaroldManager.findSafeSpot(h.level(), h.blockPosition(), 1, 7);
            if (land != null) request(Act.ASHORE, 200, BlockPos.containing(land), null);
        }
        wasInWater = inWater;

        // --- замуровали: вокруг нет прохода ---
        if (now - lastWalledCheck >= 20) {
            lastWalledCheck = now;
            if (isWalled()) {
                walledSecs++;
                if (walledSecs == 3) {
                    boolean ownerNear = owner != null && owner.level() == h.level() && owner.distanceTo(h) < 8;
                    Talk.sayAngry(h, ownerNear ? "walled.why" : "walled", Talk.P.URGENT);
                }
                if (walledSecs == 6) breakOut(owner);
            } else {
                walledSecs = 0;
            }
        }
    }

    private void speedMod(double v) {
        var inst = h.getAttribute(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED);
        if (inst == null) return;
        var id = com.harold.HaroldMod.id("tired");
        inst.removeModifier(id);
        if (v != 0) inst.addTransientModifier(new net.minecraft.world.entity.ai.attributes.AttributeModifier(id, v,
                net.minecraft.world.entity.ai.attributes.AttributeModifier.Operation.ADD_MULTIPLIED_BASE));
    }

    private boolean isWalled() {
        if (h.isKnocked() || h.isSleeping() || h.isInWater() || !h.onGround()) return false;
        var level = h.level();
        BlockPos p = h.blockPosition();
        for (Direction d : Direction.Plane.HORIZONTAL) {
            BlockPos q = p.relative(d);
            if (level.getBlockState(q).getCollisionShape(level, q).isEmpty()
                    && level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()) return false;
            BlockPos up = q.above(); // ступенька вверх
            if (level.getBlockState(up).getCollisionShape(level, up).isEmpty()
                    && level.getBlockState(up.above()).getCollisionShape(level, up.above()).isEmpty()
                    && level.getBlockState(p.above(2)).getCollisionShape(level, p.above(2)).isEmpty()) return false;
        }
        return true;
    }

    /** Выбирается: ломает самый мягкий блок рядом (лапами или инструментом), а если никак — телепорт к хозяину. */
    private void breakOut(ServerPlayer owner) {
        if (!(h.level() instanceof ServerLevel level)) return;
        walledBreaks++;
        if (walledBreaks > 3 && owner != null) {
            HaroldManager.teleportNear(h, owner, true);
            Talk.say(h, "walled.tp", Talk.P.URGENT);
            walledBreaks = 0;
            return;
        }
        BlockPos p = h.blockPosition();
        BlockPos best = null;
        float bestHard = 999;
        for (Direction d : Direction.Plane.HORIZONTAL) {
            for (int dy = 0; dy <= 1; dy++) {
                BlockPos q = p.relative(d).above(dy);
                var st = level.getBlockState(q);
                float hard = st.getDestroySpeed(level, q);
                if (st.isAir() || hard < 0 || hard > 3f) continue;
                if (hard < bestHard) {
                    bestHard = hard;
                    best = q;
                }
            }
        }
        if (best == null) {
            if (owner != null) {
                HaroldManager.teleportNear(h, owner, true);
                Talk.say(h, "walled.tp", Talk.P.URGENT);
            }
            return;
        }
        BlockPos other = best.getY() == p.getY() ? best.above() : best.below();
        level.destroyBlock(best, true, h);
        var st2 = level.getBlockState(other);
        if (!st2.isAir() && st2.getDestroySpeed(level, other) >= 0 && st2.getDestroySpeed(level, other) <= 3f) level.destroyBlock(other, true, h);
        h.swing(InteractionHand.MAIN_HAND);
        Talk.say(h, "walled.break", Talk.P.URGENT);
        walledSecs = 0;
    }

    /** Приземлился после падения — на лапы, как и положено коту. */
    public void onLanded(float fallDistance) {
        if (h.isKnocked() || fallDistance < 4f) return;
        h.getNavigation().stop();
        request(Act.LOOK_AROUND, 25);
        h.setAnim(HaroldEntity.ANIM_FLINCH, 8);
        Talk.say(h, fallDistance > 12 ? "fall.land.big" : "fall.land", Talk.P.EVENT);
    }

    /** Взрыв рядом: пугается, прячется за хозяина, ушки прижаты. */
    public void onBoom(Vec3 pos) {
        if (h.isKnocked() || isFainted()) return;
        threatPos = pos;
        setMood(Mood.SCARED, 400);
        h.standUp();
        request(Act.HIDE, 140);
        Talk.sayAngry(h, "boom", Talk.P.URGENT);
    }

    public void notePush() {
        lastPushTick = now();
    }

    // ---------- снаряжение и сумка ----------
    public ItemStack weapon = ItemStack.EMPTY;
    public final java.util.List<ItemStack> bag = new java.util.ArrayList<>();
    private long lastPurrBuff = -10000;

    /** Вооружён ли: оружие в лапе или хоть какая-то броня. */
    public boolean isArmed() {
        if (!weapon.isEmpty()) return true;
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            if (!h.getItemBySlot(slot).isEmpty()) return true;
        }
        return false;
    }

    /** Будет ли драться с монстрами (а не убегать). */
    public boolean canFight() {
        HaroldMemory.Profile pr = profile();
        if (pr != null && pr.has(Skills.RECKLESS)) return true; // безбашенный — дерётся всегда
        boolean brave = pr != null && pr.has(Skills.BRAVE);
        return (isArmed() || brave) && h.getHealth() > h.getMaxHealth() * 0.33f;
    }

    /** Вернуть в лапу оружие (после еды/подарка). */
    public void restoreHand() {
        h.setItemSlot(EquipmentSlot.MAINHAND, weapon.isEmpty() ? ItemStack.EMPTY : weapon.copy());
    }

    public static boolean isWeapon(ItemStack s) {
        net.minecraft.world.item.Item i = s.getItem();
        return i instanceof net.minecraft.world.item.SwordItem || i instanceof net.minecraft.world.item.AxeItem
                || i instanceof net.minecraft.world.item.TridentItem || i instanceof net.minecraft.world.item.MaceItem;
    }

    private static float weaponScore(ItemStack s) {
        net.minecraft.world.item.Item i = s.getItem();
        if (i instanceof net.minecraft.world.item.TridentItem) return 8;
        if (i instanceof net.minecraft.world.item.MaceItem) return 7;
        if (i instanceof net.minecraft.world.item.TieredItem t) {
            return t.getTier().getAttackDamageBonus() + (i instanceof net.minecraft.world.item.SwordItem ? 4 : 3);
        }
        return 1;
    }

    public int bagCount() {
        return bag.size();
    }

    /** Положить в сумку (с объединением стопок). Возвращает остаток. */
    public ItemStack bagAdd(ItemStack stack) {
        ItemStack rest = stack.copy();
        for (ItemStack b : bag) {
            if (rest.isEmpty()) break;
            if (ItemStack.isSameItemSameComponents(b, rest) && b.getCount() < b.getMaxStackSize()) {
                int move = Math.min(rest.getCount(), b.getMaxStackSize() - b.getCount());
                b.grow(move);
                rest.shrink(move);
            }
        }
        int size = Skills.bagSize(profile());
        while (!rest.isEmpty() && bag.size() < size) {
            int move = Math.min(rest.getCount(), rest.getMaxStackSize());
            bag.add(rest.split(move));
        }
        return rest;
    }

    /** Подобрать вещь, которую бросил игрок: броню надеть, оружие взять в лапу, остальное — в сумку. */
    public boolean pickUp(net.minecraft.world.entity.item.ItemEntity ie) {
        if (!ie.isAlive()) return false;
        ItemStack st = ie.getItem();
        if (st.getItem() instanceof net.minecraft.world.item.ArmorItem armor) {
            EquipmentSlot slot = armor.getEquipmentSlot();
            ItemStack cur = h.getItemBySlot(slot);
            int curDef = cur.getItem() instanceof net.minecraft.world.item.ArmorItem ca ? ca.getDefense() : -1;
            if (cur.isEmpty() || armor.getDefense() > curDef) {
                if (!cur.isEmpty()) h.spawnAtLocation(cur);
                h.setItemSlot(slot, st.split(1));
                h.setDropChance(slot, 1.0f);
                finishPickup(ie, st);
                Talk.say(h, cur.isEmpty() ? "pickup.armor" : "pickup.armor.better", Talk.P.REPLY,
                        "item", h.getItemBySlot(slot).getHoverName().getString().toLowerCase());
                pickupSound();
                return true;
            }
        } else if (isWeapon(st)) {
            if (weapon.isEmpty() || weaponScore(st) > weaponScore(weapon)) {
                if (!weapon.isEmpty()) h.spawnAtLocation(weapon);
                weapon = st.split(1);
                if (eatTicks <= 0 && giftItem.isEmpty()) restoreHand();
                finishPickup(ie, st);
                Talk.say(h, "pickup.weapon", Talk.P.REPLY, "item", weapon.getHoverName().getString().toLowerCase());
                pickupSound();
                return true;
            }
        }
        String name = st.getHoverName().getString().toLowerCase();
        ItemStack rest = bagAdd(st);
        if (rest.getCount() == st.getCount()) {
            Talk.say(h, "pickup.full", Talk.P.REPLY);
            return false;
        }
        if (rest.isEmpty()) ie.discard();
        else ie.setItem(rest);
        Talk.say(h, "pickup.item", Talk.P.REPLY, "item", name);
        pickupSound();
        return true;
    }

    private void finishPickup(net.minecraft.world.entity.item.ItemEntity ie, ItemStack st) {
        if (st.isEmpty()) ie.discard();
        else ie.setItem(st);
    }

    private void pickupSound() {
        h.level().playSound(null, h.blockPosition(), SoundEvents.ITEM_PICKUP, SoundSource.NEUTRAL, 0.3f, 1.4f);
        h.setAnim(HaroldEntity.ANIM_HAPPY, 20);
    }

    /** Отдать всё из сумки хозяину. */
    public void giveBack(ServerPlayer owner) {
        if (bag.isEmpty()) {
            Talk.say(h, "give.empty", Talk.P.REPLY);
            return;
        }
        for (ItemStack st : bag) tossTo(owner, st);
        bag.clear();
        Talk.say(h, "give.back", Talk.P.REPLY);
    }

    /** Снять броню и оружие. */
    public void dropGear(ServerPlayer owner) {
        boolean any = false;
        for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
            ItemStack cur = h.getItemBySlot(slot);
            if (!cur.isEmpty()) {
                tossTo(owner, cur.copy());
                h.setItemSlot(slot, ItemStack.EMPTY);
                any = true;
            }
        }
        if (!weapon.isEmpty()) {
            tossTo(owner, weapon);
            weapon = ItemStack.EMPTY;
            restoreHand();
            any = true;
        }
        Talk.say(h, any ? "gear.off" : "gear.none", Talk.P.REPLY);
    }

    public void giveTo(ServerPlayer owner, ItemStack st) {
        tossTo(owner, st);
        h.swing(InteractionHand.MAIN_HAND);
    }

    /** Достаёт из сумки один кусок нормальной еды для хозяина (без гнили, яда и сырой рыбы-фугу). */
    public ItemStack takeSnackForOwner() {
        int best = -1, bestNut = -1;
        for (int i = 0; i < bag.size(); i++) {
            ItemStack st = bag.get(i);
            var food = st.get(net.minecraft.core.component.DataComponents.FOOD);
            if (food == null || !food.effects().isEmpty()) continue;
            String path = net.minecraft.core.registries.BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
            if (path.equals("rotten_flesh") || path.equals("spider_eye") || path.equals("poisonous_potato") || path.equals("pufferfish")
                    || path.equals("chorus_fruit") || path.equals("suspicious_stew")) continue;
            if (food.nutrition() > bestNut) {
                bestNut = food.nutrition();
                best = i;
            }
        }
        if (best < 0) return ItemStack.EMPTY;
        ItemStack st = bag.get(best);
        ItemStack one = st.split(1);
        if (st.isEmpty()) bag.remove(best);
        return one;
    }

    private void tossTo(ServerPlayer owner, ItemStack st) {
        if (!(h.level() instanceof ServerLevel level) || st.isEmpty()) return;
        net.minecraft.world.entity.item.ItemEntity ie = new net.minecraft.world.entity.item.ItemEntity(
                level, h.getX(), h.getEyeY() - 0.3, h.getZ(), st.copy());
        Vec3 dir = owner.position().subtract(h.position()).normalize().scale(0.2);
        ie.setDeltaMovement(dir.x, 0.25, dir.z);
        ie.setPickUpDelay(15);
        level.addFreshEntity(ie);
    }

    /** Есть ли в сумке блок, из которого можно строиться вверх. */
    public boolean hasBuildingBlock() {
        return findBuildingBlock() >= 0;
    }

    private int findBuildingBlock() {
        for (int i = 0; i < bag.size(); i++) {
            ItemStack st = bag.get(i);
            if (st.getItem() instanceof net.minecraft.world.item.BlockItem bi) {
                net.minecraft.world.level.block.Block b = bi.getBlock();
                if (b instanceof net.minecraft.world.level.block.EntityBlock || b instanceof net.minecraft.world.level.block.FallingBlock) continue;
                if (b.defaultBlockState().isCollisionShapeFullBlock(h.level(), h.blockPosition())) return i;
            }
        }
        return -1;
    }

    /** Поставить блок из сумки в клетку. */
    public boolean placeBuildingBlock(BlockPos pos) {
        int i = findBuildingBlock();
        if (i < 0) return false;
        ItemStack st = bag.get(i);
        net.minecraft.world.level.block.state.BlockState state = ((net.minecraft.world.item.BlockItem) st.getItem()).getBlock().defaultBlockState();
        if (!h.level().getBlockState(pos).canBeReplaced()) return false;
        h.level().setBlock(pos, state, 3);
        h.level().playSound(null, pos, state.getSoundType().getPlaceSound(), SoundSource.BLOCKS, 1.0f, 0.9f);
        h.swing(InteractionHand.MAIN_HAND);
        st.shrink(1);
        if (st.isEmpty()) bag.remove(i);
        return true;
    }

    /** Ангел-хранитель: принял смертельный удар на себя. */
    public void sacrificeForOwner() {
        HaroldMemory.Profile pr = profile();
        if (pr != null) {
            pr.remember("angel", "", day());
            pr.addAffection(10);
            dirty();
        }
        eatTicks = 0;
        restoreHand();
        h.getNavigation().stop();
        h.setTarget(null);
        h.setKnocked(true);
        koHits = 0;
        knockedAt = now();
        lastKoTalk = now();
        koByOwner = false;
        if (h.level() instanceof ServerLevel level) {
            level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, h.getX(), h.getY() + 0.8, h.getZ(), 40, 0.5, 0.8, 0.5, 0.4);
        }
        Talk.say(h, "skill.angel", Talk.P.URGENT);
    }

    // ---------- работа (Добытчик / Копатель) ----------
    public WorkJob job;
    public boolean autoMine = true;
    public final java.util.List<ItemStack> haul = new java.util.ArrayList<>();
    public long jobCooldownUntil;

    public ItemStack findPickaxe() {
        if (weapon.getItem() instanceof net.minecraft.world.item.PickaxeItem) return weapon;
        ItemStack best = ItemStack.EMPTY;
        float bs = -1;
        for (ItemStack st : bag) {
            if (st.getItem() instanceof net.minecraft.world.item.PickaxeItem pi && pi.getTier().getSpeed() > bs) {
                bs = pi.getTier().getSpeed();
                best = st;
            }
        }
        return best;
    }

    /** Начать работу. Возвращает группу реплики-ответа. */
    public String startJob(WorkJob.Kind kind, String oreFilter, int want, boolean auto) {
        HaroldMemory.Profile pr = profile();
        if (pr == null || !pr.has(Skills.GATHERER)) return "work.noskill";
        if (kind.needsPickaxe() && !pr.has(Skills.MINER)) return "work.noskill.miner";
        if (h.isKnocked()) return null;
        if (job != null) stopJob(false);
        WorkJob j = new WorkJob(kind, oreFilter, want, auto, h.blockPosition());
        if (!j.equipTool(h)) return "work.nopick";
        job = j;
        h.standUp();
        stay = false;
        return auto ? "work.auto_ore" : "work.start";
    }

    /** Закончить работу: инструмент обратно в сумку, добычу — нести игроку. */
    public void stopJob(boolean announce) {
        if (job == null) return;
        WorkJob j = job;
        job = null;
        j.releaseTool(h);
        haul.addAll(j.haul);
        jobCooldownUntil = now() + (j.auto ? 600 : 100);
        if (!announce) return;
        if (j.haul.isEmpty()) {
            if (j.kind.needsPickaxe() && j.rejectedByTool > 0) Talk.say(h, "work.weakpick", Talk.P.EVENT);
            else if (!j.auto) Talk.say(h, "work.nothing", Talk.P.EVENT, "what", j.kind.gen);
        } else {
            Talk.say(h, j.auto ? "work.auto_done" : "work.done", Talk.P.EVENT, "n", String.valueOf(j.got), "what", j.kind.gen);
        }
    }

    public boolean flowerGift;

    public void deliverHaul(ServerPlayer owner) {
        if (haul.isEmpty()) return;
        for (ItemStack st : haul) tossTo(owner, st);
        haul.clear();
        h.setAnim(HaroldEntity.ANIM_HAPPY, 25);
        if (flowerGift) {
            restoreHand();
            addAffection(2);
            Talk.say(h, "flower.give", Talk.P.REPLY);
        } else {
            Talk.say(h, "work.deliver", Talk.P.REPLY);
        }
        flowerGift = false;
    }

    // ---------- Кузнец ----------
    private long lastRepair = -10000;
    public static final int REPAIR_COST = 3;
    public boolean farmAllowed = true;

    /** Починить предмет в руке игрока на треть прочности или всё своё снаряжение — за опыт. */
    public void repair(ServerPlayer p, boolean ownGear) {
        HaroldMemory.Profile pr = profile();
        if (pr == null || !pr.has(Skills.SMITH)) {
            Talk.say(h, "repair.noskill", Talk.P.REPLY);
            return;
        }
        long now = now();
        if (now - lastRepair < 200) {
            Talk.say(h, "repair.cooldown", Talk.P.REPLY);
            return;
        }
        boolean creative = p.getAbilities().instabuild;
        java.util.List<ItemStack> targets = new java.util.ArrayList<>();
        if (ownGear) {
            if (weapon.isDamaged()) targets.add(weapon);
            for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                ItemStack st = h.getItemBySlot(slot);
                if (st.isDamaged()) targets.add(st);
            }
            for (ItemStack st : bag) if (st.isDamaged()) targets.add(st);
            if (targets.isEmpty()) {
                Talk.say(h, "repair.nothing_own", Talk.P.REPLY);
                return;
            }
        } else {
            ItemStack st = p.getMainHandItem();
            if (st.isEmpty()) {
                Talk.say(h, "repair.empty", Talk.P.REPLY);
                return;
            }
            if (!st.isDamageableItem()) {
                Talk.say(h, "repair.cant", Talk.P.REPLY, "item", st.getHoverName().getString().toLowerCase());
                return;
            }
            if (!st.isDamaged()) {
                Talk.say(h, "repair.full", Talk.P.REPLY);
                return;
            }
            targets.add(st);
        }
        if (!creative && p.experienceLevel < REPAIR_COST) {
            Talk.say(h, "repair.no_xp", Talk.P.REPLY, "n", String.valueOf(REPAIR_COST), "val", String.valueOf(p.experienceLevel));
            return;
        }
        lastRepair = now;
        if (!creative) p.giveExperienceLevels(-REPAIR_COST);
        for (ItemStack st : targets) {
            int fix = ownGear ? st.getMaxDamage() : Math.max(1, st.getMaxDamage() / 3);
            st.setDamageValue(Math.max(0, st.getDamageValue() - fix));
        }
        if (ownGear) restoreHand();
        h.swing(InteractionHand.MAIN_HAND);
        h.setAnim(HaroldEntity.ANIM_WAVE, 30);
        if (h.level() instanceof ServerLevel level) {
            level.playSound(null, h.blockPosition(), net.minecraft.sounds.SoundEvents.ANVIL_USE, net.minecraft.sounds.SoundSource.NEUTRAL, 0.6f, 1.3f);
            level.sendParticles(ParticleTypes.CRIT, p.getX(), p.getY() + 1, p.getZ(), 20, 0.3, 0.4, 0.3, 0.2);
        }
        Talk.say(h, ownGear ? "repair.done_own" : "repair.done", Talk.P.REPLY,
                "item", targets.get(0).getHoverName().getString().toLowerCase());
        Skills.addXp(h, pr, 2);
    }

    // ---------- Чародей ----------
    private long lastEnchant = -10000;
    public static final int ENCHANT_COST = 5;

    /** Зачаровать предмет игрока (в руке) или своё снаряжение — за опыт игрока. */
    public void enchant(ServerPlayer p, boolean ownGear) {
        HaroldMemory.Profile pr = profile();
        if (pr == null || !pr.has(Skills.ENCHANTER)) {
            Talk.say(h, "enchant.noskill", Talk.P.REPLY);
            return;
        }
        long now = now();
        if (now - lastEnchant < 300) {
            Talk.say(h, "enchant.cooldown", Talk.P.REPLY);
            return;
        }
        ItemStack target = ItemStack.EMPTY;
        EquipmentSlot gearSlot = null;
        if (ownGear) {
            for (EquipmentSlot slot : new EquipmentSlot[]{EquipmentSlot.MAINHAND, EquipmentSlot.CHEST, EquipmentSlot.HEAD, EquipmentSlot.LEGS, EquipmentSlot.FEET}) {
                ItemStack st = slot == EquipmentSlot.MAINHAND ? weapon : h.getItemBySlot(slot);
                if (!st.isEmpty() && st.isEnchantable() && !st.isEnchanted()) {
                    target = st;
                    gearSlot = slot;
                    break;
                }
            }
            if (target.isEmpty()) {
                Talk.say(h, "enchant.nothing_own", Talk.P.REPLY);
                return;
            }
        } else {
            target = p.getMainHandItem();
            if (target.isEmpty()) {
                Talk.say(h, "enchant.empty", Talk.P.REPLY);
                return;
            }
            if (!target.isEnchantable() || target.isEnchanted()) {
                Talk.say(h, "enchant.cant", Talk.P.REPLY, "item", target.getHoverName().getString().toLowerCase());
                return;
            }
        }
        boolean creative = p.getAbilities().instabuild;
        if (!creative && p.experienceLevel < ENCHANT_COST) {
            Talk.say(h, "enchant.no_xp", Talk.P.REPLY, "n", String.valueOf(ENCHANT_COST), "val", String.valueOf(p.experienceLevel));
            return;
        }
        var reg = p.server.registryAccess();
        var set = reg.registryOrThrow(net.minecraft.core.registries.Registries.ENCHANTMENT)
                .getTag(net.minecraft.tags.EnchantmentTags.IN_ENCHANTING_TABLE);
        int power = 4 + RNG.nextInt(7); // слабые чары, как на столе 1-го уровня
        boolean split = !ownGear && target.getCount() > 1;
        ItemStack toEnchant = split ? target.copyWithCount(1) : target;
        ItemStack result = net.minecraft.world.item.enchantment.EnchantmentHelper.enchantItem(h.getRandom(), toEnchant, power, reg, set);
        if (!result.isEnchanted() && !result.is(Items.ENCHANTED_BOOK)) {
            Talk.say(h, "enchant.fail", Talk.P.REPLY);
            return;
        }
        lastEnchant = now;
        if (!creative) p.giveExperienceLevels(-ENCHANT_COST);
        if (ownGear) {
            if (gearSlot == EquipmentSlot.MAINHAND) {
                weapon = result;
                restoreHand();
            } else {
                h.setItemSlot(gearSlot, result);
            }
        } else if (split) {
            target.shrink(1);
            if (!p.getInventory().add(result)) p.drop(result, false);
        } else {
            p.setItemInHand(InteractionHand.MAIN_HAND, result);
        }
        h.swing(InteractionHand.MAIN_HAND);
        h.setAnim(HaroldEntity.ANIM_WAVE, 30);
        if (h.level() instanceof ServerLevel level) {
            level.sendParticles(ParticleTypes.ENCHANT, p.getX(), p.getY() + 1.2, p.getZ(), 60, 0.6, 0.8, 0.6, 0.6);
            level.sendParticles(ParticleTypes.ENCHANT, h.getX(), h.getY() + 0.8, h.getZ(), 30, 0.3, 0.5, 0.3, 0.6);
            level.playSound(null, h.blockPosition(), SoundEvents.ENCHANTMENT_TABLE_USE, SoundSource.PLAYERS, 1.0f, 1.2f);
        }
        if (pr != null) pr.pendingXp += 2;
        Talk.say(h, ownGear ? "enchant.done_own" : "enchant.done", Talk.P.REPLY,
                "item", result.getHoverName().getString().toLowerCase(), "n", String.valueOf(ENCHANT_COST));
    }

    // ---------- сохранение ----------
    public void save(CompoundTag tag) {
        CompoundTag b = new CompoundTag();
        b.putBoolean("Stay", stay);
        if (stayPos != null) b.putLong("StayPos", stayPos.asLong());
        b.putInt("Hunger", hunger);
        b.putInt("Boredom", boredom);
        b.putString("Mood", mood.name());
        try {
            var reg = h.registryAccess();
            if (!weapon.isEmpty()) b.put("Weapon", weapon.save(reg));
            net.minecraft.nbt.ListTag list = new net.minecraft.nbt.ListTag();
            for (ItemStack st : bag) if (!st.isEmpty()) list.add(st.save(reg));
            if (job != null && !job.bagTool().isEmpty()) list.add(job.bagTool().save(reg));
            b.put("Bag", list);
            net.minecraft.nbt.ListTag hl = new net.minecraft.nbt.ListTag();
            for (ItemStack st : haul) if (!st.isEmpty()) hl.add(st.save(reg));
            if (job != null) for (ItemStack st : job.haul) if (!st.isEmpty()) hl.add(st.save(reg));
            b.put("Haul", hl);
            b.putBoolean("AutoMine", autoMine);
        } catch (Exception ignored) {
        }
        tag.put("HaroldBrain", b);
    }

    public void load(CompoundTag tag) {
        CompoundTag b = tag.getCompound("HaroldBrain");
        stay = b.getBoolean("Stay");
        stayPos = b.contains("StayPos") ? BlockPos.of(b.getLong("StayPos")) : null;
        hunger = b.getInt("Hunger");
        boredom = b.getInt("Boredom");
        try {
            mood = Mood.valueOf(b.getString("Mood"));
        } catch (Exception ignored) {
            mood = Mood.CALM;
        }
        if (mood == Mood.SULKING || mood == Mood.ANGRY) mood = Mood.GRUMPY;
        moodUntil = 0;
        try {
            var reg = h.registryAccess();
            weapon = b.contains("Weapon") ? ItemStack.parse(reg, b.get("Weapon")).orElse(ItemStack.EMPTY) : ItemStack.EMPTY;
            bag.clear();
            net.minecraft.nbt.ListTag list = b.getList("Bag", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < list.size(); i++) ItemStack.parse(reg, list.get(i)).ifPresent(bag::add);
            haul.clear();
            net.minecraft.nbt.ListTag hl = b.getList("Haul", net.minecraft.nbt.Tag.TAG_COMPOUND);
            for (int i = 0; i < hl.size(); i++) ItemStack.parse(reg, hl.get(i)).ifPresent(haul::add);
            autoMine = !b.contains("AutoMine") || b.getBoolean("AutoMine");
        } catch (Exception ignored) {
        }
    }
}
