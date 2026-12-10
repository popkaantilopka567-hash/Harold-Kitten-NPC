package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.minecraft.core.BlockPos;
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

    public enum Act {
        FOLLOW, IDLE, LOOK_AROUND, STARE, SNIFF, SIT, NAP, WANDER, CHASE, GROOM,
        SULK, HOP, CROUCH_GREET, BEG, HIDE, NAP_NEAR, GO_TO,
        FLINCH, SHUFFLE, SHELTER, COZY, ZOOMIES, RUB, WATCH_POS, FISH_WATCH, HISS, GIFT, WAVE, STRETCH, EAT_DROPPED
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

        // не гоняться за мобом на другом конце карты
        LivingEntity target = h.getTarget();
        if (target != null) {
            net.minecraft.server.level.ServerPlayer owner = h.getOwnerPlayer();
            boolean tooFar = target.distanceTo(h) > 20 || !target.isAlive()
                    || (owner != null && owner.level() == h.level() && owner.distanceTo(h) > 24);
            if (tooFar) h.setTarget(null);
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
            h.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
            eating = ItemStack.EMPTY;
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
                    && !(mob instanceof net.minecraft.world.entity.monster.Creeper)) h.setTarget(mob);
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

    void startEating(ItemStack stack, int ticks) {
        eating = stack;
        eatTicks = ticks;
        h.getNavigation().stop();
        h.standUp();
        h.setItemSlot(EquipmentSlot.MAINHAND, stack.copy());
        h.setAnim(HaroldEntity.ANIM_HAPPY, ticks);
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
        h.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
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
        h.setItemSlot(EquipmentSlot.MAINHAND, ItemStack.EMPTY);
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

    // ---------- сохранение ----------
    public void save(CompoundTag tag) {
        CompoundTag b = new CompoundTag();
        b.putBoolean("Stay", stay);
        if (stayPos != null) b.putLong("StayPos", stayPos.asLong());
        b.putInt("Hunger", hunger);
        b.putInt("Boredom", boredom);
        b.putString("Mood", mood.name());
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
    }
}
