package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageTypes;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.animal.Cat;
import net.minecraft.world.entity.animal.Ocelot;
import net.minecraft.world.entity.animal.horse.AbstractHorse;
import net.minecraft.world.entity.monster.Creeper;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.vehicle.AbstractMinecart;
import net.minecraft.world.entity.vehicle.Boat;
import net.minecraft.world.item.BlockItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.biome.Biome;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Глаза и уши Гарольда. Раз в секунду смотрит на мир вокруг игрока и на самого игрока,
 * реагирует на события и постепенно "узнаёт" мир: первое знакомство с мобом, биомом,
 * рудой, измерением — отдельная реплика, дальше — уже как о знакомом.
 */
public final class WorldWatcher {
    private static final Random RNG = new Random();
    private static final Map<UUID, State> STATES = new HashMap<>();

    private static final class State {
        final Map<String, Long> cd = new HashMap<>();
        final Set<String> effects = new HashSet<>();
        final Set<UUID> seenBolts = new HashSet<>();
        final Deque<Long> kills = new ArrayDeque<>();
        String lastStructure;
        final Set<Long> visitedCells = new HashSet<>();
        final Set<Long> examined = new HashSet<>();
        int runSecs, behindSecs;
        double lastDist;
        long nextIdleScan;
        boolean ownerEatingSeen;
        int lastTotems = -1, lastSpecialTime = -1;
        boolean raidSeen, raidWonSeen;
        Vec3 lastPos;
        Vec3 lastSafe;
        final Map<String, Long> warnedWear = new HashMap<>();
        float lastYaw, lastPitch;
        int afkTicks;
        boolean afkAnnounced;
        int stareTicks;
        String lastBiomeCat;
        int lastPhase = -1;
        long lastDay = -1;
        boolean wasRaining, wasThundering, weatherInit;
        float lastHp = 20f;
        String lastHeld = "";
        int secondCount;
        // быстрые проверки
        boolean wasSneaking, wasOnGround = true;
        final Deque<Long> crouchToggles = new ArrayDeque<>();
        final Deque<Long> jumps = new ArrayDeque<>();
        // стройка/копание
        final Deque<Long> breaks = new ArrayDeque<>();
        final Deque<Long> places = new ArrayDeque<>();
        String pendingDeathCause;
        // действия игрока
        int lastFood = -1, lastFishCount = -1, lastLevel = -1;
        int sprintSecs, lookUpSecs;
        long lastGiftDay = -1;
        final Set<UUID> seenDrops = new HashSet<>();

        boolean ready(String key, long now, int ticks) {
            Long until = cd.get(key);
            if (until != null && now < until) return false;
            cd.put(key, now + ticks);
            return true;
        }

        boolean isReady(String key, long now) {
            Long until = cd.get(key);
            return until == null || now >= until;
        }

        void set(String key, long now, int ticks) {
            cd.put(key, now + ticks);
        }
    }

    private WorldWatcher() {}

    public static void clear() {
        STATES.clear();
    }

    public static void forget(UUID id) {
        STATES.remove(id);
    }

    private static State st(ServerPlayer p) {
        return STATES.computeIfAbsent(p.getUUID(), k -> new State());
    }

    public static int afkTicks(ServerPlayer p) {
        State s = STATES.get(p.getUUID());
        return s == null ? 0 : s.afkTicks;
    }

    // =====================================================================
    //   Быстрая проверка каждый тик: приседания и прыжки игрока
    // =====================================================================
    public static void tickFast(ServerPlayer p, HaroldEntity h, long now) {
        State s = st(p);
        boolean sneak = p.isShiftKeyDown();
        if (sneak != s.wasSneaking) {
            s.wasSneaking = sneak;
            s.crouchToggles.add(now);
        }
        while (!s.crouchToggles.isEmpty() && now - s.crouchToggles.peekFirst() > 40) s.crouchToggles.pollFirst();
        if (s.crouchToggles.size() >= 6 && h.level() == p.level() && h.distanceTo(p) < 6 && facing(p, h) > 0.6) {
            s.crouchToggles.clear();
            if (s.ready("crouch", now, 300) && !h.brain.isSulking()) {
                h.brain.request(HaroldBrain.Act.CROUCH_GREET, 40);
                Talk.say(h, "owner.crouch", Talk.P.REPLY);
                h.brain.addAffection(1);
            } else if (h.brain.isSulking() && s.ready("crouch_sulk", now, 400)) {
                Talk.say(h, "owner.crouch.sulk", Talk.P.REPLY);
            }
        }

        // Страж бездны: запоминаем твёрдую землю и вытаскиваем из пустоты
        if (now % 5 == 0) voidGuard(p, h, s, now);
        // уступает дорогу: игрок идёт прямо на него
        if (h.level() == p.level() && !h.isSitting() && !h.isNapping() && h.brain.job == null && now % 5 == 0) {
            Vec3 v = p.getDeltaMovement().multiply(1, 0, 1);
            double d = h.distanceTo(p);
            if (v.lengthSqr() > 0.004 && d < 2.4) {
                Vec3 to = h.position().subtract(p.position()).multiply(1, 0, 1);
                if (to.lengthSqr() > 1e-4 && v.normalize().dot(to.normalize()) > 0.85 && s.ready("yield", now, 60)) {
                    h.brain.threatPos = p.position();
                    h.brain.request(HaroldBrain.Act.YIELD, 25);
                    if (RNG.nextFloat() < 0.25f && s.ready("yield_line", now, 1200)) Talk.say(h, "yield", Talk.P.EVENT);
                }
            }
        }
        // просит кусочек, пока ты ешь
        boolean eating = p.isUsingItem() && p.getUseItem().has(net.minecraft.core.component.DataComponents.FOOD);
        if (eating && !s.ownerEatingSeen && h.level() == p.level() && h.distanceTo(p) < 12 && !h.brain.isSulking()) {
            s.ownerEatingSeen = true;
            if (s.ready("beg_bite", now, 600)) {
                h.brain.request(HaroldBrain.Act.BEG, 120);
                Talk.say(h, "beg.bite", Talk.P.REPLY);
            }
        }
        if (!eating) s.ownerEatingSeen = false;

        boolean onGround = p.onGround();
        if (s.wasOnGround && !onGround && p.getDeltaMovement().y > 0.3 && !p.isInWater() && !p.isFallFlying()) {
            s.jumps.add(now);
        }
        s.wasOnGround = onGround;
        while (!s.jumps.isEmpty() && now - s.jumps.peekFirst() > 70) s.jumps.pollFirst();
        if (s.jumps.size() >= 4 && h.level() == p.level() && h.distanceTo(p) < 8
                && p.getDeltaMovement().horizontalDistanceSqr() < 0.01) {
            s.jumps.clear();
            if (s.ready("jump", now, 600) && !h.brain.isSulking()) {
                h.brain.request(HaroldBrain.Act.HOP, 50);
                Talk.say(h, "owner.jump", Talk.P.REPLY);
            }
        }
    }

    // =====================================================================
    //   Раз в секунду
    // =====================================================================
    public static void tickSecond(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr) {
        State s = st(p);
        ServerLevel level = p.serverLevel();
        long now = level.getGameTime();
        s.secondCount++;
        boolean near = h.level() == level && h.distanceTo(p) < 20;

        watchAfkAndStare(p, h, s, now, near);
        if (!near) return;

        watchOwnerState(p, h, pr, s, now);
        watchHarold(h, s, now);
        if (s.secondCount % 2 == 0) watchMobs(p, h, pr, s, now);
        if (s.secondCount % 3 == 0) {
            watchBiome(p, h, pr, s, now);
            watchInventory(p, h, pr, s, now);
        }
        watchTimeAndWeather(p, h, pr, s, now, level);
        watchHeld(p, h, pr, s, now);
        watchOwnerActions(p, h, pr, s, now);
        watchWorldExtra(p, h, pr, s, now);
        watchMovement(p, h, pr, s, now);
        skillEffects(p, h, pr, s, now);
        watchDrops(p, h, s, now);
        growth(h, pr, s, now);
        ambient(p, h, pr, s, now, level);
    }

    private static void watchAfkAndStare(ServerPlayer p, HaroldEntity h, State s, long now, boolean near) {
        Vec3 pos = p.position();
        boolean still = s.lastPos != null && pos.distanceToSqr(s.lastPos) < 0.01
                && Math.abs(p.getYRot() - s.lastYaw) < 1f && Math.abs(p.getXRot() - s.lastPitch) < 1f;
        s.lastPos = pos;
        s.lastYaw = p.getYRot();
        s.lastPitch = p.getXRot();
        if (still && !p.isSleeping()) {
            s.afkTicks += 20;
            if (s.afkTicks >= 1400 && !s.afkAnnounced && near) {
                s.afkAnnounced = true;
                Talk.say(h, "owner.afk", Talk.P.EVENT);
            }
        } else {
            if (s.afkAnnounced && near && s.afkTicks >= 1400) {
                HaroldManager.schedule(15, () -> Talk.say(h, "owner.afk_back", Talk.P.EVENT));
            }
            s.afkTicks = 0;
            s.afkAnnounced = false;
        }

        if (near && h.distanceTo(p) < 9 && facing(p, h) > 0.985 && p.hasLineOfSight(h)) {
            s.stareTicks += 20;
            if (s.stareTicks >= 80 && s.ready("stare", now, 3000)) {
                s.stareTicks = 0;
                Talk.say(h, "owner.stare", Talk.P.EVENT);
            }
        } else {
            s.stareTicks = 0;
        }
    }

    /** Насколько игрок смотрит на Гарольда: 1 — прямо в глаза. */
    private static double facing(ServerPlayer p, HaroldEntity h) {
        Vec3 look = p.getViewVector(1f).normalize();
        Vec3 to = h.getEyePosition().subtract(p.getEyePosition());
        if (to.lengthSqr() < 1e-4) return 0;
        return look.dot(to.normalize());
    }

    private static void watchOwnerState(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        float hp = p.getHealth();
        if (hp <= 6f && s.lastHp > 6f && p.isAlive() && s.ready("lowhp", now, 600)) {
            Talk.say(h, "owner.lowhp", Talk.P.EVENT);
        }
        s.lastHp = hp;

        if (p.getFoodData().getFoodLevel() <= 6 && s.ready("hungry_owner", now, 4800)) {
            Talk.say(h, "owner.hungry", Talk.P.EVENT);
        }
        if (p.isInLava() && s.ready("lava", now, 200)) {
            Talk.sayAngry(h, "owner.lava", Talk.P.URGENT);
        } else if (p.isOnFire() && !p.isInLava() && !p.hasEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE) && s.ready("fire", now, 500)) {
            Talk.say(h, "owner.fire", Talk.P.EVENT);
        }
        if (p.isUnderWater() && p.getAirSupply() < 90 && s.ready("drown", now, 400)) {
            Talk.sayAngry(h, "owner.drowning", Talk.P.URGENT);
        }
        if (p.isFallFlying()) {
            if (!pr.knows("act:elytra")) {
                if (Talk.say(h, "owner.elytra.first", Talk.P.EVENT)) {
                    pr.learn("act:elytra");
                    pr.remember("first_elytra", "", h.brain.day());
                }
            } else if (s.ready("elytra", now, 6000)) {
                Talk.say(h, "owner.elytra", Talk.P.EVENT);
            }
        }
        Entity v = p.getVehicle();
        if (v != null) {
            String kind = v instanceof Boat ? "boat" : v instanceof AbstractHorse ? "horse" : v instanceof AbstractMinecart ? "minecart" : null;
            if (kind != null) firstOr(h, pr, s, now, "act:" + kind, "owner." + kind + ".first", "owner." + kind, 6000);
        }
        if (p.isSwimming() && s.ready("swim", now, 6000)) {
            Talk.say(h, "owner.swim", Talk.P.EVENT);
        }
        if (p.level().dimension() == Level.OVERWORLD && !p.level().canSeeSky(p.blockPosition())) {
            if (p.getBlockY() < 40) firstOr(h, pr, s, now, "place:cave", "owner.cave.first", "owner.cave", 9000);
            if (p.getBlockY() < -20 && !pr.knows("place:deep")) {
                if (Talk.say(h, "owner.deep.first", Talk.P.EVENT)) pr.learn("place:deep");
            }
        }
        int lvl = p.experienceLevel;
        if (lvl >= 30 && !pr.knows("lvl:30")) {
            if (Talk.say(h, "owner.level30", Talk.P.EVENT)) pr.learn("lvl:30");
        }
    }

    private static void watchHarold(HaroldEntity h, State s, long now) {
        HaroldBrain b = h.brain;
        if (h.isInWater() && s.ready("wet", now, 2400)) {
            Talk.sayAngry(h, "harold.wet", Talk.P.EVENT);
        }
        if (b.hunger >= 65 && s.ready("hungry", now, 3600)) {
            Talk.say(h, b.hunger >= 90 ? "hungry.very" : "hungry", Talk.P.EVENT);
        }
        if (b.boredom >= 80 && s.ready("bored", now, 4800)) {
            if (Talk.say(h, "bored", Talk.P.EVENT)) b.request(HaroldBrain.Act.CHASE, 200);
        }
    }

    private static void watchMobs(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        List<LivingEntity> list = p.level().getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(14, 6, 14),
                e -> e.isAlive() && !(e instanceof Player) && !(e instanceof HaroldEntity) && !e.isInvisible());
        int hostiles = 0;
        LivingEntity firstNew = null;
        LivingEntity familiar = null;
        for (LivingEntity e : list) {
            if (e instanceof Enemy) hostiles++;
            String path = typePath(e);
            if (e instanceof Creeper && e.distanceTo(p) < 7 && s.ready("creeper_warn", now, 300)) {
                h.brain.threatPos = e.position();
                if (e.distanceTo(h) < 7) Talk.say(h, "creeper.scared", Talk.P.EVENT);
                else Talk.sayAngry(h, "creeper.warn", Talk.P.URGENT);
            }
            if ((e instanceof Cat || e instanceof Ocelot) && e.distanceTo(h) < 8 && s.ready("jealous", now, 4800)) {
                Talk.say(h, "jealous.cat", Talk.P.EVENT);
                if (!h.brain.isSulking()) h.brain.request(HaroldBrain.Act.HISS, 40, null, e);
            }
            if (e instanceof Enemy && !(e instanceof Creeper) && e.distanceTo(h) < 7 && h.getTarget() == null && !h.brain.canFight()
                    && !h.brain.isSulking() && h.hasLineOfSight(e) && s.ready("hiss", now, 700)) {
                h.brain.request(HaroldBrain.Act.HISS, 40, null, e);
                Talk.sayAngry(h, "hiss", Talk.P.EVENT, "mob", mobName(e));
            }
            if (e instanceof net.minecraft.world.entity.animal.Wolf w && !w.isTame() && e.distanceTo(h) < 7 && s.ready("dog_hide", now, 1800)) {
                h.brain.threatPos = e.position();
                h.brain.request(HaroldBrain.Act.HIDE, 120);
                Talk.say(h, "dog.hide", Talk.P.EVENT);
            }
            if (e instanceof net.minecraft.world.entity.AgeableMob am && am.isBaby() && !(e instanceof Enemy)
                    && e.distanceTo(h) < 8 && s.ready("baby", now, 6000) && RNG.nextFloat() < 0.3f) {
                Talk.say(h, "see.baby", Talk.P.EVENT, "mob", mobName(e));
            }
            if (!pr.knows("mob:" + path) && h.hasLineOfSight(e)) {
                if (firstNew == null || (e instanceof Enemy && !(firstNew instanceof Enemy))) firstNew = e;
            } else if (familiar == null && s.isReady("mob_" + path, now) && RNG.nextFloat() < 0.12f) {
                familiar = e;
            }
        }
        if (firstNew != null) {
            String path = typePath(firstNew);
            String g = Lines.has("see." + path + ".first") ? "see." + path + ".first"
                    : firstNew instanceof Enemy ? "see.generic_enemy.first" : "see.generic.first";
            if (Talk.say(h, g, Talk.P.EVENT, "mob", mobName(firstNew))) {
                pr.learn("mob:" + path);
                s.set("mob_" + path, now, 6000);
                if (firstNew instanceof Enemy) h.brain.threatPos = firstNew.position();
            }
            return;
        }
        if (hostiles >= 4 && s.ready("many", now, 2400)) {
            Talk.say(h, "many.monsters", Talk.P.EVENT, "n", String.valueOf(hostiles));
            return;
        }
        if (familiar != null) {
            String path = typePath(familiar);
            s.set("mob_" + path, now, 6000 + RNG.nextInt(6000));
            if (Lines.has("see." + path)) Talk.say(h, "see." + path, Talk.P.EVENT, "mob", mobName(familiar));
        }
    }

    private static void watchBiome(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        Holder<Biome> biome = p.level().getBiome(p.blockPosition());
        String path = biome.unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
        String cat = biomeCategory(path);
        if (cat.equals(s.lastBiomeCat)) return;
        s.lastBiomeCat = cat;
        if (!pr.knows("biome:" + cat)) {
            String g = Lines.has("biome." + cat + ".first") ? "biome." + cat + ".first" : "biome.first";
            if (Talk.say(h, g, Talk.P.EVENT, "biome", biomeName(cat))) pr.learn("biome:" + cat);
            else s.lastBiomeCat = null; // попробовать позже
        } else if (Lines.has("biome." + cat) && s.ready("biome_" + cat, now, 12000) && RNG.nextFloat() < 0.35f) {
            Talk.say(h, "biome." + cat, Talk.P.EVENT);
        }
    }

    private static final Set<String> NOTABLE_ITEMS = Set.of(
            "diamond", "iron_ingot", "gold_ingot", "emerald", "netherite_ingot", "netherite_scrap", "elytra",
            "totem_of_undying", "ender_pearl", "ender_eye", "blaze_rod", "golden_apple", "enchanted_golden_apple",
            "enchanted_book", "fishing_rod", "bow", "crossbow", "shield", "trident", "iron_pickaxe", "diamond_pickaxe",
            "diamond_sword", "netherite_sword", "iron_sword", "wooden_pickaxe", "stone_pickaxe", "lava_bucket", "water_bucket",
            "name_tag", "saddle", "cake", "map", "filled_map", "compass", "clock", "spyglass", "string", "milk_bucket",
            "cod", "salmon", "tropical_fish", "pufferfish", "egg", "feather", "torch", "obsidian", "flint_and_steel",
            "dragon_egg", "nether_star", "shulker_box", "beacon", "music_disc_cat", "goat_horn", "brush", "lead",
            "diamond_helmet", "diamond_chestplate", "iron_chestplate", "leather_chestplate", "bread", "rotten_flesh",
            "bone", "gunpowder", "slime_ball", "spider_eye", "carrot_on_a_stick", "amethyst_shard", "echo_shard");

    private static void watchInventory(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        for (ItemStack st : p.getInventory().items) {
            if (st.isEmpty()) continue;
            String path = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
            if (!NOTABLE_ITEMS.contains(path)) continue;
            if (pr.knows("item:" + path)) continue;
            String g = "item." + path + ".first";
            if (!Lines.has(g)) {
                pr.learn("item:" + path);
                continue;
            }
            if (Talk.say(h, g, Talk.P.EVENT, "item", st.getHoverName().getString().toLowerCase())) {
                pr.learn("item:" + path);
                if (path.equals("diamond") || path.equals("netherite_ingot") || path.equals("elytra") || path.equals("totem_of_undying")) {
                    pr.remember("first_" + path, "", h.brain.day());
                }
            }
            return;
        }
    }

    private static void watchHeld(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        ItemStack held = p.getMainHandItem();
        String path = held.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(held.getItem()).getPath();
        if (path.equals(s.lastHeld)) return;
        s.lastHeld = path;
        if (HaroldBrain.isFish(held) && h.distanceTo(p) < 12 && !h.brain.isSulking() && s.ready("hold_fish", now, 400)) {
            Talk.say(h, "hold.fish", Talk.P.REPLY);
            h.brain.request(HaroldBrain.Act.BEG, 300);
        } else if (path.equals("pufferfish") && s.ready("hold_puffer", now, 1200)) {
            Talk.say(h, "hold.puffer", Talk.P.EVENT);
        } else if (!path.isEmpty() && Lines.has("hold." + path) && s.ready("hold_" + path, now, 6000) && RNG.nextFloat() < 0.5f) {
            Talk.say(h, "hold." + path, Talk.P.EVENT);
        }
    }

    // ---------------------------------------------------------------- ещё больше мира
    private static void watchWorldExtra(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        ServerLevel level = p.serverLevel();

        // эффекты на игроке
        Set<String> cur = new HashSet<>();
        for (net.minecraft.world.effect.MobEffectInstance inst : p.getActiveEffects()) {
            String path = inst.getEffect().unwrapKey().map(k -> k.location().getPath()).orElse("");
            cur.add(path);
            if (!s.effects.contains(path) && Lines.has("effect." + path) && s.ready("eff_" + path, now, 2400)) {
                Talk.say(h, "effect." + path, Talk.P.EVENT);
            }
        }
        s.effects.clear();
        s.effects.addAll(cur);

        // тотем бессмертия сработал
        int totems = 0;
        if (p.getMainHandItem().is(net.minecraft.world.item.Items.TOTEM_OF_UNDYING)) totems += p.getMainHandItem().getCount();
        if (p.getOffhandItem().is(net.minecraft.world.item.Items.TOTEM_OF_UNDYING)) totems += p.getOffhandItem().getCount();
        if (s.lastTotems > totems && p.hasEffect(net.minecraft.world.effect.MobEffects.ABSORPTION)) {
            Talk.say(h, "owner.totem", Talk.P.URGENT);
            pr.remember("totem", "", h.brain.day());
        }
        s.lastTotems = totems;

        // замерзает
        if (p.getTicksFrozen() > 60 && s.ready("freezing", now, 1200)) Talk.say(h, "owner.freezing", Talk.P.EVENT);

        // инструмент почти сломан
        ItemStack held = p.getMainHandItem();
        if (held.isDamageableItem() && held.getMaxDamage() - held.getDamageValue() <= Math.max(5, held.getMaxDamage() / 20)
                && s.ready("tool_low", now, 3000)) {
            Talk.say(h, "owner.tool_low", Talk.P.EVENT, "item", held.getHoverName().getString().toLowerCase());
        }
        // инвентарь забит
        if (p.getInventory().getFreeSlot() == -1 && s.ready("inv_full", now, 9000)) Talk.say(h, "owner.inv_full", Talk.P.EVENT);
        // щит
        if (p.isBlocking() && s.ready("shield", now, 2400) && RNG.nextFloat() < 0.5f) Talk.say(h, "owner.shield", Talk.P.EVENT);

        // молния рядом
        for (net.minecraft.world.entity.LightningBolt bolt : level.getEntitiesOfClass(net.minecraft.world.entity.LightningBolt.class,
                p.getBoundingBox().inflate(48, 30, 48), e -> true)) {
            if (s.seenBolts.add(bolt.getUUID())) {
                if (s.seenBolts.size() > 32) s.seenBolts.clear();
                if (s.ready("lightning", now, 200)) {
                    Talk.sayAngry(h, "weather.lightning", Talk.P.URGENT);
                    h.brain.threatPos = bolt.position();
                    h.brain.request(HaroldBrain.Act.HIDE, 100);
                }
            }
        }

        // рейд
        net.minecraft.world.entity.raid.Raid raid = level.getRaidAt(p.blockPosition());
        if (raid != null && raid.isActive() && !s.raidSeen) {
            s.raidSeen = true;
            Talk.sayAngry(h, "raid.start", Talk.P.URGENT);
        }
        if (raid != null && raid.isVictory() && !s.raidWonSeen) {
            s.raidWonSeen = true;
            Talk.say(h, "raid.win", Talk.P.URGENT);
            pr.remember("raid_win", "", h.brain.day());
        }
        if (raid == null) {
            s.raidSeen = false;
            s.raidWonSeen = false;
        }

        // полночь и полдень
        if (level.dimension() == Level.OVERWORLD) {
            int t = (int) (level.getDayTime() % 24000L);
            int special = t >= 18000 && t < 18400 ? 1 : t >= 6000 && t < 6400 ? 2 : 0;
            if (special != 0 && special != s.lastSpecialTime && RNG.nextFloat() < 0.35f) {
                Talk.say(h, special == 1 ? "time.midnight" : "time.noon", Talk.P.EVENT);
            }
            s.lastSpecialTime = special;
        }

        // Гарольд мёрзнет на снегу
        if (h.level().getBlockState(h.blockPosition()).is(net.minecraft.world.level.block.Blocks.SNOW)
                || h.level().getBlockState(h.blockPosition().below()).is(net.minecraft.world.level.block.Blocks.SNOW_BLOCK)) {
            if (s.ready("harold_snow", now, 7200)) Talk.say(h, "harold.snow", Talk.P.EVENT);
        }

        // особые мобы
        if (s.secondCount % 3 == 1) {
            for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(16, 6, 16), LivingEntity::isAlive)) {
                if (e instanceof Enemy && e.isOnFire() && level.isDay() && level.canSeeSky(e.blockPosition()) && s.ready("burning", now, 3000)) {
                    Talk.say(h, "see.burning", Talk.P.EVENT, "mob", mobName(e));
                    break;
                }
                if (e instanceof net.minecraft.world.entity.monster.Zombie z && z.isBaby() && s.ready("baby_zombie", now, 4000)) {
                    Talk.sayAngry(h, "see.baby_zombie", Talk.P.EVENT);
                    break;
                }
                if (e instanceof Enemy && e.getVehicle() instanceof LivingEntity && s.ready("jockey", now, 4000)) {
                    Talk.say(h, "see.jockey", Talk.P.EVENT, "mob", mobName(e), "item", mobName(e.getVehicle()));
                    break;
                }
                if (e instanceof net.minecraft.world.entity.animal.Wolf w && w.isTame() && p.getUUID().equals(w.getOwnerUUID())
                        && e.distanceTo(h) < 8 && s.ready("owner_dog", now, 6000)) {
                    Talk.say(h, "see.owner_dog", Talk.P.EVENT);
                    break;
                }
            }
        }

        // постройки мира
        if (s.secondCount % 4 == 2) watchStructures(p, h, pr, s, now, level);
    }

    private static void watchStructures(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now, ServerLevel level) {
        String found = null;
        try {
            var sm = level.structureManager();
            var reg = level.registryAccess().registryOrThrow(net.minecraft.core.registries.Registries.STRUCTURE);
            for (var st : sm.getAllStructuresAt(p.blockPosition()).keySet()) {
                if (!sm.getStructureAt(p.blockPosition(), st).isValid()) continue;
                var key = reg.getKey(st);
                if (key == null) continue;
                found = structureCategory(key.getPath());
                if (found != null) break;
            }
        } catch (Exception ignored) {
        }
        if (Objects.equals(found, s.lastStructure)) return;
        s.lastStructure = found;
        if (found == null) return;
        if (!pr.knows("struct:" + found)) {
            String g = Lines.has("struct." + found + ".first") ? "struct." + found + ".first" : "struct.first";
            if (Talk.say(h, g, Talk.P.EVENT)) {
                pr.learn("struct:" + found);
                pr.remember("found_" + found, "", h.brain.day());
            } else s.lastStructure = null;
        } else if (Lines.has("struct." + found) && s.ready("struct_" + found, now, 9000) && RNG.nextFloat() < 0.5f) {
            Talk.say(h, "struct." + found, Talk.P.EVENT);
        }
    }

    private static String structureCategory(String p) {
        if (p.startsWith("village")) return "village";
        if (p.contains("desert_pyramid")) return "desert_pyramid";
        if (p.contains("jungle_pyramid")) return "jungle_pyramid";
        if (p.contains("igloo")) return "igloo";
        if (p.contains("swamp_hut")) return "swamp_hut";
        if (p.contains("pillager_outpost")) return "outpost";
        if (p.contains("mansion")) return "mansion";
        if (p.contains("monument")) return "monument";
        if (p.contains("shipwreck")) return "shipwreck";
        if (p.contains("ruined_portal")) return "ruined_portal";
        if (p.contains("mineshaft")) return "mineshaft";
        if (p.contains("stronghold")) return "stronghold";
        if (p.contains("fortress")) return "fortress";
        if (p.contains("bastion")) return "bastion";
        if (p.contains("end_city")) return "end_city";
        if (p.contains("ancient_city")) return "ancient_city";
        if (p.contains("trail_ruins")) return "trail_ruins";
        if (p.contains("trial_chambers")) return "trial_chambers";
        if (p.contains("ocean_ruin")) return "ocean_ruin";
        return null;
    }

    // ---------------------------------------------------------------- движения в мире (по мотивам Бори)
    private static void watchMovement(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        ServerLevel level = p.serverLevel();
        HaroldBrain b = h.brain;
        double dist = h.distanceTo(p);
        boolean busy = b.job != null || b.isSulking() || h.getTarget() != null || b.eatTicks > 0 || b.isFainted()
                || h.isNapping() || h.isSleeping() || b.pendingAct != null;

        // долгий бег вместе
        if (p.isSprinting() && h.isSprinting() && dist < 20) {
            if (++s.runSecs == 60 && s.ready("long_run", now, 6000)) Talk.say(h, "follow.long_run", Talk.P.EVENT);
        } else s.runSecs = 0;
        // отстал: игрок убегает, расстояние растёт
        if (dist > 16 && dist > s.lastDist + 0.5 && p.isSprinting()) {
            if (++s.behindSecs == 4 && s.ready("left_behind", now, 3000)) Talk.say(h, "left_behind", Talk.P.EVENT);
        } else s.behindSecs = 0;
        s.lastDist = dist;

        // толкучка вокруг Гарольда
        if (s.secondCount % 3 == 0 && !busy) {
            int crowd = level.getEntitiesOfClass(LivingEntity.class, h.getBoundingBox().inflate(1.3, 1, 1.3),
                    e -> e != h && e.isAlive() && !(e instanceof Player)).size();
            if (crowd >= 3 && s.ready("crowd", now, 1200)) {
                Vec3 free = HaroldManager.findSafeSpot(level, h.blockPosition(), 3, 6);
                if (free != null) {
                    h.brain.request(HaroldBrain.Act.CROWD, 60, BlockPos.containing(free), null);
                    Talk.say(h, "crowd", Talk.P.EVENT);
                }
            }
        }

        if (busy || dist > 14 || h.brain.stay) return;

        // новое место: осматривается
        long cell = (((long) (p.getBlockX() >> 6)) << 32) ^ ((p.getBlockZ() >> 6) & 0xffffffffL) ^ ((long) level.dimension().location().hashCode() << 48);
        if (s.visitedCells.add(cell) && s.visitedCells.size() > 1 && s.ready("survey", now, 2400) && RNG.nextFloat() < 0.6f) {
            h.brain.request(HaroldBrain.Act.SURVEY, 70);
            Talk.say(h, "survey", Talk.P.EVENT);
            return;
        }

        // прислушивается: монстр рядом, но его не видно
        if (s.secondCount % 4 == 1) {
            for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, h.getBoundingBox().inflate(14, 6, 14),
                    e -> e instanceof Enemy && e.isAlive())) {
                if (!h.hasLineOfSight(e) && e.distanceTo(h) > 5 && s.ready("listen", now, 1800)) {
                    h.brain.threatPos = e.position();
                    h.brain.request(HaroldBrain.Act.LISTEN, 60);
                    Talk.say(h, "listen", Talk.P.EVENT);
                    return;
                }
                break;
            }
        }

        if (now < s.nextIdleScan) return;
        s.nextIdleScan = now + 100 + RNG.nextInt(100);
        boolean ownerCalm = p.getDeltaMovement().horizontalDistanceSqr() < 0.01;

        // голод: ягоды или охота
        if (b.hunger >= 50) {
            BlockPos bush = scanBlocks(level, h.blockPosition(), 10, 3, st -> st.getBlock() instanceof net.minecraft.world.level.block.SweetBerryBushBlock
                    && st.getValue(net.minecraft.world.level.block.SweetBerryBushBlock.AGE) >= 2);
            if (bush != null && s.ready("berries", now, 1200)) {
                h.brain.request(HaroldBrain.Act.BERRIES, 200, bush, null);
                Talk.say(h, "berries.go", Talk.P.EVENT);
                return;
            }
        }
        long day = level.getDayTime() / 24000L;
        if (b.hunger >= 85 && b.huntAllowed && day - b.lastHuntDay >= 1 && !p.isCreative()) {
            List<LivingEntity> prey = level.getEntitiesOfClass(LivingEntity.class, h.getBoundingBox().inflate(14, 4, 14),
                    e -> e.isAlive() && (e instanceof net.minecraft.world.entity.animal.Chicken || e instanceof net.minecraft.world.entity.animal.Rabbit)
                            && !e.hasCustomName() && !(e instanceof net.minecraft.world.entity.AgeableMob am && am.isBaby()));
            if (!prey.isEmpty() && s.ready("hunt", now, 2400)) {
                LivingEntity target = prey.get(RNG.nextInt(prey.size()));
                b.hunting = true;
                b.lastHuntDay = day;
                h.setTarget(target);
                Talk.say(h, "hunger.hunt", Talk.P.EVENT, "mob", mobName(target));
                return;
            }
        }

        // играет с кристаллами
        if (ownerCalm && s.ready("crystal_scan", now, 2400)) {
            BlockPos cr = scanBlocks(level, h.blockPosition(), 9, 4, st -> st.is(net.minecraft.world.level.block.Blocks.AMETHYST_CLUSTER)
                    || st.is(net.minecraft.world.level.block.Blocks.LARGE_AMETHYST_BUD));
            if (cr != null && s.ready("crystal", now, 6000)) {
                h.brain.request(HaroldBrain.Act.CRYSTAL, 200, cr, null);
                return;
            }
        }

        // разглядывает интересные блоки (каждый — один раз, а новые виды — с отдельной репликой)
        BlockPos[] found = new BlockPos[1];
        String type = scanInteresting(level, h.blockPosition(), s, found);
        if (type != null) {
            s.examined.add(found[0].asLong());
            String g = !pr.knows("examine:" + type) && Lines.has("examine." + type + ".first") ? "examine." + type + ".first"
                    : Lines.has("examine." + type) ? "examine." + type : null;
            if (g != null && s.ready("examine_" + type, now, 3000)) {
                pr.learn("examine:" + type);
                h.brain.request(HaroldBrain.Act.EXAMINE, 160, found[0], null);
                Talk.say(h, g, Talk.P.EVENT);
                return;
            }
        }

        // приносит цветочек
        if (b.affection() >= 15 && s.ready("flower_scan", now, 600) && RNG.nextFloat() < 0.35f && s.ready("flower_gift", now, 9000)) {
            BlockPos fl = scanBlocks(level, h.blockPosition(), 10, 3, st -> st.is(net.minecraft.tags.BlockTags.SMALL_FLOWERS));
            if (fl != null && b.haul.isEmpty()) {
                h.brain.request(HaroldBrain.Act.PICK_FLOWER, 240, fl, null);
                return;
            }
        }

        // ночь, а до дома далеко
        if (level.isNight() && level.dimension() == Level.OVERWORLD && p.getRespawnPosition() != null
                && p.getRespawnDimension() == Level.OVERWORLD && p.getRespawnPosition().distSqr(p.blockPosition()) > 200 * 200
                && s.ready("far_home", now, 12000)) {
            Talk.say(h, "night.far_home", Talk.P.EVENT);
        }
    }

    private static BlockPos scanBlocks(ServerLevel level, BlockPos c, int r, int v, java.util.function.Predicate<BlockState> ok) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-r, -v, -r), c.offset(r, v, r))) {
            if (!ok.test(level.getBlockState(q))) continue;
            double d = q.distSqr(c);
            if (d < bd) {
                bd = d;
                best = q.immutable();
            }
        }
        return best;
    }

    private static String scanInteresting(ServerLevel level, BlockPos c, State s, BlockPos[] out) {
        for (BlockPos q : BlockPos.betweenClosed(c.offset(-8, -3, -8), c.offset(8, 4, 8))) {
            if (s.examined.contains(q.asLong())) continue;
            BlockState st = level.getBlockState(q);
            String path = BuiltInRegistries.BLOCK.getKey(st.getBlock()).getPath();
            String type = switch (path) {
                case "spawner", "trial_spawner" -> "spawner";
                case "chest", "barrel", "trapped_chest" -> "chest";
                case "amethyst_cluster", "budding_amethyst" -> "amethyst";
                case "beacon" -> "beacon";
                case "bell" -> "bell";
                case "enchanting_table" -> "enchanting_table";
                case "jukebox" -> "jukebox";
                case "diamond_ore", "deepslate_diamond_ore" -> "diamond_ore";
                case "campfire", "soul_campfire" -> "campfire";
                case "flower_pot" -> "flower_pot";
                case "cake" -> "cake";
                case "lectern" -> "lectern";
                case "brewing_stand" -> "brewing_stand";
                case "end_portal_frame" -> "end_portal_frame";
                case "skeleton_skull", "zombie_head", "creeper_head", "player_head", "wither_skeleton_skull", "dragon_head", "piglin_head" -> "skull";
                case "decorated_pot" -> "pot";
                case "sculk_shrieker", "sculk_sensor" -> "sculk";
                case "bee_nest", "beehive" -> "beehive";
                case "pumpkin", "carved_pumpkin", "jack_o_lantern" -> "pumpkin";
                case "cobweb" -> "cobweb";
                default -> null;
            };
            if (type != null) {
                out[0] = q.immutable();
                return type;
            }
        }
        return null;
    }

    private static boolean isRipe(BlockState st) {
        if (st.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop) return crop.isMaxAge(st);
        if (st.getBlock() instanceof net.minecraft.world.level.block.NetherWartBlock) return st.getValue(net.minecraft.world.level.block.NetherWartBlock.AGE) >= 3;
        return false;
    }

    private static void harvest(HaroldEntity h, ServerLevel level, BlockPos at, int tries) {
        if (h.isRemoved() || h.level() != level) return;
        BlockState st = level.getBlockState(at);
        if (!isRipe(st)) return;
        if (h.position().distanceTo(Vec3.atCenterOf(at)) > 2.6) {
            if (tries < 4) HaroldManager.schedule(20, () -> harvest(h, level, at, tries + 1));
            return;
        }
        List<ItemStack> drops = net.minecraft.world.level.block.Block.getDrops(st, level, at, null, h, ItemStack.EMPTY);
        level.levelEvent(2001, at, net.minecraft.world.level.block.Block.getId(st));
        BlockState replanted = st.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop ? crop.getStateForAge(0)
                : st.setValue(net.minecraft.world.level.block.NetherWartBlock.AGE, 0);
        level.setBlock(at, replanted, 3);
        h.swing(net.minecraft.world.InteractionHand.MAIN_HAND);
        boolean seedTaken = false;
        for (ItemStack d : drops) {
            // одно семечко ушло на посадку
            if (!seedTaken && d.getItem() == st.getBlock().getCloneItemStack(level, at, st).getItem()) {
                d.shrink(1);
                seedTaken = true;
            }
            ItemStack rest = h.brain.bagAdd(d);
            if (!rest.isEmpty()) net.minecraft.world.level.block.Block.popResource(level, at, rest);
        }
        if (RNG.nextFloat() < 0.15f) Talk.say(h, "skill.farmer.harvest", Talk.P.AMBIENT);
        HaroldMemory.Profile pr = h.brain.profile();
        if (pr != null && RNG.nextFloat() < 0.3f) Skills.addXp(h, pr, 1);
    }

    /** Название биома, где стоит игрок (для ответа "где мы?"). */
    public static String biomeNameAt(ServerPlayer p) {
        String path = p.level().getBiome(p.blockPosition()).unwrapKey().map(k -> k.location().getPath()).orElse("unknown");
        return biomeName(biomeCategory(path));
    }

    private static void watchTimeAndWeather(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now, ServerLevel level) {
        if (level.dimension() != Level.OVERWORLD) return;
        long dayTime = level.getDayTime();
        int t = (int) (dayTime % 24000L);
        int phase = t < 1000 ? 0 : t < 12000 ? 1 : t < 13000 ? 2 : t < 23000 ? 3 : 0;
        long day = dayTime / 24000L;
        if (s.lastPhase != -1 && phase != s.lastPhase && !p.isSleeping()) {
            switch (phase) {
                case 0 -> {
                    if (s.lastPhase == 3) {
                        Talk.say(h, "time.morning", Talk.P.EVENT);
                        maybeGift(h, s, day);
                    }
                }
                case 2 -> Talk.say(h, "time.sunset", Talk.P.EVENT);
                case 3 -> {
                    if (!pr.knows("time:night")) {
                        if (Talk.say(h, "time.night.first", Talk.P.EVENT)) {
                            pr.learn("time:night");
                            pr.remember("first_night", "", day);
                        }
                    } else {
                        int moon = level.getMoonPhase();
                        if (moon == 0) Talk.say(h, "time.fullmoon", Talk.P.EVENT);
                        else if (moon == 4) Talk.say(h, "time.newmoon", Talk.P.EVENT);
                        else Talk.say(h, "time.night", Talk.P.EVENT);
                    }
                }
                default -> {}
            }
        }
        s.lastPhase = phase;
        if (s.lastDay != -1 && day != s.lastDay && day > 0 && RNG.nextFloat() < 0.5f) {
            final long d = day + 1;
            pr.pendingXp += 5;
            HaroldManager.schedule(200, () -> Talk.say(h, "time.newday", Talk.P.EVENT, "day", String.valueOf(d)));
        }
        s.lastDay = day;

        boolean rain = level.isRaining();
        boolean thunder = level.isThundering();
        if (s.weatherInit) {
            if (thunder && !s.wasThundering) {
                Talk.say(h, "weather.thunder", Talk.P.EVENT);
                h.brain.setMood(Mood.SCARED, 600);
                h.brain.threatPos = h.position().add(RNG.nextGaussian() * 5, 0, RNG.nextGaussian() * 5);
                h.brain.request(HaroldBrain.Act.HIDE, 160);
            } else if (rain && !s.wasRaining) {
                boolean cold = level.getBiome(p.blockPosition()).value().coldEnoughToSnow(p.blockPosition());
                Talk.say(h, cold ? "weather.snow" : "weather.rain", Talk.P.EVENT);
            } else if (!rain && s.wasRaining) {
                Talk.say(h, "weather.clear", Talk.P.EVENT);
            }
        }
        s.weatherInit = true;
        s.wasRaining = rain;
        s.wasThundering = thunder;
    }

    private static final int[] GROWTH = {15, 40, 80, 140};

    private static void growth(HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        int k = pr.known.size();
        for (int i = GROWTH.length - 1; i >= 0; i--) {
            if (k >= GROWTH[i]) {
                String key = "growth:" + (i + 1);
                if (!pr.knows(key) && Talk.say(h, "growth." + (i + 1), Talk.P.EVENT, "n", String.valueOf(k))) {
                    for (int j = 0; j <= i; j++) pr.learn("growth:" + (j + 1));
                }
                return;
            }
        }
    }

    private static void ambient(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now, ServerLevel level) {
        HaroldBrain b = h.brain;
        if (now < b.nextAmbient || now < b.busyUntil + 60) return;
        if (h.isNapping() && RNG.nextFloat() < 0.7f) {
            Talk.say(h, "nap.talk", Talk.P.AMBIENT);
            return;
        }
        if (b.isSulking()) {
            Talk.say(h, "sulk.idle", Talk.P.AMBIENT);
            return;
        }
        float r = RNG.nextFloat();
        if (r < 0.16f && !pr.events.isEmpty()) {
            String ev = pr.events.get(RNG.nextInt(pr.events.size()));
            String[] parts = ev.split("\\|", -1);
            String key = parts[0];
            String val = parts.length > 1 ? parts[1] : "";
            long day = parts.length > 2 ? parseLong(parts[2]) : 0;
            long ago = Math.max(0, b.day() - day);
            if (Lines.has("recall." + key)) {
                Talk.say(h, "recall." + key, Talk.P.AMBIENT, "cause", causeText(val), "val", val, "ago", String.valueOf(ago));
                return;
            }
        }
        if (r < 0.24f) {
            int stage = pr.known.size() < 15 ? 0 : pr.known.size() < 40 ? 1 : pr.known.size() < 80 ? 2 : 3;
            if (Talk.say(h, "think." + stage, Talk.P.AMBIENT)) return;
        }
        String g;
        if (level.dimension() == Level.NETHER) g = "idle.nether";
        else if (level.dimension() == Level.END) g = "idle.end";
        else if (!level.canSeeSky(p.blockPosition()) && p.getBlockY() < 50) g = "idle.cave";
        else if (level.isRaining()) g = "idle.rain";
        else if (level.isNight()) g = "idle.night";
        else if (b.boredom > 60) g = "idle.bored";
        else g = "idle";
        Talk.say(h, g, Talk.P.AMBIENT);
    }

    private static long parseLong(String s) {
        try {
            return Long.parseLong(s);
        } catch (Exception e) {
            return 0;
        }
    }

    private static void firstOr(HaroldEntity h, HaroldMemory.Profile pr, State s, long now, String key, String firstGroup, String group, int cd) {
        if (!pr.knows(key)) {
            if (Talk.say(h, firstGroup, Talk.P.EVENT)) {
                pr.learn(key);
                s.set(group, now, cd);
            }
        } else if (s.ready(group, now, cd)) {
            Talk.say(h, group, Talk.P.EVENT);
        }
    }

    /** Что делает игрок: ест, рыбачит, ловит рыбу, бежит, смотрит в небо, сидит в темноте, растёт в уровне. */
    private static void watchOwnerActions(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        int food = p.getFoodData().getFoodLevel();
        if (s.lastFood >= 0 && food > s.lastFood + 1 && s.ready("owner_eat", now, 1800)) {
            String held = s.lastHeld;
            String g = held.contains("cod") || held.contains("salmon") ? "owner.eat.fish"
                    : held.contains("golden_apple") ? "owner.eat.golden"
                    : held.equals("rotten_flesh") ? "owner.eat.rotten"
                    : held.equals("spider_eye") ? "owner.eat.rotten" : "owner.eat";
            if (RNG.nextFloat() < 0.6f || !g.equals("owner.eat")) Talk.say(h, g, Talk.P.EVENT);
        }
        s.lastFood = food;

        int fish = 0;
        for (ItemStack st : p.getInventory().items) if (HaroldBrain.isFish(st)) fish += st.getCount();
        boolean recentlyFishing = p.fishing != null || !s.isReady("fishing_now", now);
        if (s.lastFishCount >= 0 && fish > s.lastFishCount && recentlyFishing) {
            if (s.ready("caught", now, 300)) Talk.say(h, "owner.caught_fish", Talk.P.EVENT);
        }
        s.lastFishCount = fish;

        if (p.fishing != null) {
            s.set("fishing_now", now, 200);
            if (!pr.knows("act:fishing")) {
                if (Talk.say(h, "owner.fishing.first", Talk.P.EVENT)) pr.learn("act:fishing");
            } else if (s.ready("fishing", now, 3000)) {
                Talk.say(h, "owner.fishing", Talk.P.EVENT);
            }
            if (s.ready("watch_hook", now, 400) && !h.brain.isSulking() && h.getTarget() == null) {
                h.brain.request(HaroldBrain.Act.WATCH_POS, 220, p.fishing.blockPosition(), null);
            }
        }

        if (p.isSprinting() && !p.isFallFlying()) {
            if (++s.sprintSecs >= 14 && s.ready("sprint", now, 6000)) Talk.say(h, "owner.sprint", Talk.P.EVENT);
        } else s.sprintSecs = 0;

        if (p.getXRot() < -65 && p.level().canSeeSky(p.blockPosition())) {
            if (++s.lookUpSecs >= 3 && s.ready("lookup", now, 6000)) {
                Talk.say(h, "owner.lookup", Talk.P.EVENT);
                h.brain.request(HaroldBrain.Act.STRETCH, 30);
            }
        } else s.lookUpSecs = 0;

        if (!p.level().canSeeSky(p.blockPosition()) && p.level().getMaxLocalRawBrightness(p.blockPosition()) <= 1
                && s.ready("dark", now, 3600)) {
            Talk.say(h, "owner.dark", Talk.P.EVENT);
        }
        if (p.level().dimension() == Level.OVERWORLD && p.getBlockY() > 170 && p.onGround()) {
            firstOr(h, pr, s, now, "place:high", "owner.high.first", "owner.high", 9000);
        }

        int lvl = p.experienceLevel;
        if (s.lastLevel >= 0 && lvl > s.lastLevel && lvl % 5 == 0 && s.ready("levelup", now, 1200)) {
            Talk.say(h, "owner.levelup", Talk.P.EVENT, "n", String.valueOf(lvl));
        }
        s.lastLevel = lvl;
    }

    /** Работа навыков, которым нужно наблюдение за миром. */
    private static void skillEffects(ServerPlayer p, HaroldEntity h, HaroldMemory.Profile pr, State s, long now) {
        ServerLevel level = p.serverLevel();
        boolean underground = !level.canSeeSky(p.blockPosition());
        // Кошачьи глаза: подсветка монстров
        if (pr.has(Skills.CAT_EYES) && (level.isNight() || underground) && s.secondCount % 3 == 0) {
            for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(14, 6, 14),
                    e -> e instanceof Enemy && e.isAlive())) {
                e.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.GLOWING, 80, 0, false, false));
            }
        }
        // Рыбак: удача на рыбалке
        if (pr.has(Skills.FISHER) && p.fishing != null && h.distanceTo(p) < 14) {
            p.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.LUCK, 60, 1, true, false));
        }
        // Копатель: в шахте сам добывает руду, которую видит
        if (pr.has(Skills.MINER) && h.brain.autoMine && h.brain.job == null && underground && s.secondCount % 6 == 0
                && now > h.brain.jobCooldownUntil && !h.brain.isSulking() && h.getTarget() == null && !h.brain.stay
                && h.brain.haul.isEmpty() && h.distanceTo(p) < 10) {
            ItemStack pick = h.brain.findPickaxe();
            if (!pick.isEmpty()) {
                BlockPos ore = WorkJob.scanOre(level, p.blockPosition(), pick, 7);
                if (ore != null) {
                    String path = BuiltInRegistries.BLOCK.getKey(level.getBlockState(ore).getBlock()).getPath();
                    String res = h.brain.startJob(WorkJob.Kind.ORE, null, 8, true);
                    if (res != null) Talk.say(h, res, Talk.P.EVENT, "what", WorkJob.oreName(path), "n", "8");
                }
            } else if (s.ready("no_pick_hint", now, 12000) && RNG.nextFloat() < 0.5f) {
                Talk.say(h, "work.want_pick", Talk.P.EVENT);
            }
        }
        boolean near = h.level() == level && h.distanceTo(p) < 16 && !h.isKnocked();
        // Защитник: при малом здоровье хозяина переманивает монстров на себя
        if (pr.has(Skills.GUARDIAN) && near && p.getHealth() <= 6f && !p.isCreative()) {
            LivingEntity first = null;
            for (net.minecraft.world.entity.Mob m : level.getEntitiesOfClass(net.minecraft.world.entity.Mob.class, p.getBoundingBox().inflate(12, 5, 12),
                    m -> m instanceof Enemy && m.isAlive() && m.getTarget() == p && !(m instanceof net.minecraft.world.entity.monster.Creeper))) {
                m.setTarget(h);
                if (first == null) first = m;
            }
            if (first != null) {
                if (h.getTarget() == null) h.setTarget(first);
                if (s.ready("guardian", now, 400)) Talk.say(h, "skill.guardian", Talk.P.URGENT);
            }
        }
        // Заботливый: кормит и следит за прочностью
        if (pr.has(Skills.CARING) && near && s.secondCount % 5 == 2) {
            if (p.getFoodData().getFoodLevel() <= 6 && !p.isCreative() && s.ready("caring_food", now, 600)) {
                ItemStack food = h.brain.takeSnackForOwner();
                if (!food.isEmpty()) {
                    h.brain.giveTo(p, food);
                    Talk.say(h, "skill.caring.food", Talk.P.EVENT, "item", food.getHoverName().getString().toLowerCase());
                }
            }
            for (ItemStack st : new ItemStack[]{p.getMainHandItem(), p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.HEAD),
                    p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.CHEST), p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.LEGS),
                    p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.FEET), p.getItemBySlot(net.minecraft.world.entity.EquipmentSlot.OFFHAND)}) {
                if (st.isEmpty() || !st.isDamageableItem()) continue;
                int left = st.getMaxDamage() - st.getDamageValue();
                if (left > Math.max(3, st.getMaxDamage() / 12)) continue;
                String key = BuiltInRegistries.ITEM.getKey(st.getItem()).getPath();
                Long last = s.warnedWear.get(key);
                if (last != null && now - last < 6000) continue;
                s.warnedWear.put(key, now);
                Talk.say(h, "skill.caring.durability", Talk.P.EVENT, "item", st.getHoverName().getString().toLowerCase());
                break;
            }
        }
        // Фермер: собирает спелый урожай и сажает заново
        if (pr.has(Skills.FARMER) && h.brain.farmAllowed && near && s.secondCount % 4 == 3 && h.brain.job == null
                && h.brain.pendingAct == null && h.getTarget() == null && !h.brain.isSulking() && !h.brain.stay && h.distanceTo(p) < 12) {
            BlockPos crop = null;
            BlockPos base = h.blockPosition();
            double bd = 999;
            for (BlockPos q : BlockPos.betweenClosed(base.offset(-7, -2, -7), base.offset(7, 2, 7))) {
                if (!isRipe(level.getBlockState(q))) continue;
                double d = q.distSqr(base);
                if (d < bd) { bd = d; crop = q.immutable(); }
            }
            if (crop != null) {
                BlockPos at = crop;
                h.brain.request(HaroldBrain.Act.EXAMINE, 60, at, null);
                HaroldManager.schedule(30, () -> harvest(h, level, at, 0));
            }
        }
        // Ад и Энд
        if (near && level.dimension() == Level.NETHER && pr.has(Skills.PIGLIN)) {
            for (net.minecraft.world.entity.monster.piglin.AbstractPiglin pg : level.getEntitiesOfClass(
                    net.minecraft.world.entity.monster.piglin.AbstractPiglin.class, p.getBoundingBox().inflate(20, 8, 20), LivingEntity::isAlive)) {
                if (pg.getLastHurtByMob() == p && pg.tickCount - pg.getLastHurtByMobTimestamp() < 1200) continue;
                var br = pg.getBrain();
                boolean angry = pg.getTarget() == p
                        || br.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT).map(p.getUUID()::equals).orElse(false)
                        || br.getMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ATTACK_TARGET).map(t -> t == p).orElse(false);
                if (!angry) continue;
                br.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ANGRY_AT);
                br.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.ATTACK_TARGET);
                br.eraseMemory(net.minecraft.world.entity.ai.memory.MemoryModuleType.UNIVERSAL_ANGER);
                pg.setTarget(null);
                if (s.ready("piglin_calm", now, 900)) Talk.say(h, "skill.piglin.calm", Talk.P.EVENT);
            }
        }
        if (near && pr.has(Skills.ENDER)) {
            for (net.minecraft.world.entity.monster.EnderMan em : level.getEntitiesOfClass(net.minecraft.world.entity.monster.EnderMan.class,
                    p.getBoundingBox().inflate(24, 10, 24), e -> e.isAlive() && e.getTarget() == p)) {
                if (em.getLastHurtByMob() == p && em.tickCount - em.getLastHurtByMobTimestamp() < 600) continue;
                em.setTarget(null);
                if (s.ready("ender_calm", now, 900)) Talk.say(h, "skill.ender.calm", Talk.P.EVENT);
            }
        }
        if (near && pr.has(Skills.FLAMEWARD) && (p.isOnFire() || p.isInLava()) && !p.hasEffect(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE)
                && s.ready("flameward", now, 3600)) {
            p.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.FIRE_RESISTANCE, 200, 0));
            level.sendParticles(ParticleTypes.SNOWFLAKE, p.getX(), p.getY() + 1, p.getZ(), 30, 0.4, 0.6, 0.4, 0.05);
            Talk.say(h, "skill.flameward", Talk.P.URGENT);
        }
        if (pr.has(Skills.FIREPROOF) && (h.isInLava() || h.isOnFire()) && s.ready("fireproof_line", now, 2400)) {
            Talk.say(h, "skill.fireproof", Talk.P.EVENT);
        }
        // Нюх на сокровища
        if (pr.has(Skills.TREASURE) && underground && s.secondCount % 5 == 0 && s.isReady("treasure", now)) {
            BlockPos base = h.blockPosition();
            for (BlockPos q : BlockPos.betweenClosed(base.offset(-7, -5, -7), base.offset(7, 5, 7))) {
                String path = BuiltInRegistries.BLOCK.getKey(level.getBlockState(q).getBlock()).getPath();
                String kind = path.contains("diamond_ore") ? "diamond" : path.contains("emerald_ore") ? "emerald"
                        : path.equals("ancient_debris") ? "debris" : null;
                if (kind == null) continue;
                BlockPos ore = q.immutable();
                s.set("treasure", now, 1800);
                level.sendParticles(p, ParticleTypes.HAPPY_VILLAGER, true, ore.getX() + 0.5, ore.getY() + 0.5, ore.getZ() + 0.5, 25, 0.6, 0.6, 0.6, 0);
                Talk.say(h, "skill.sense." + kind, Talk.P.URGENT);
                h.brain.request(HaroldBrain.Act.WATCH_POS, 100, ore, null);
                break;
            }
        }
    }

    private static void voidGuard(ServerPlayer p, HaroldEntity h, State s, long now) {
        ServerLevel level = p.serverLevel();
        if (p.onGround() && !p.isSpectator()) {
            BlockPos below = p.blockPosition().below();
            if (level.getBlockState(below).isFaceSturdy(level, below, net.minecraft.core.Direction.UP)) s.lastSafe = p.position();
            return;
        }
        boolean voidFall = level.dimension() == Level.END ? p.getY() < 0 : p.getY() < level.getMinBuildHeight() - 4;
        if (!voidFall || s.lastSafe == null || p.isFallFlying() || p.getAbilities().flying || p.isSpectator()) return;
        if (h.isKnocked() || h.level() != level) return;
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        if (!pr.has(Skills.VOIDGUARD) || !s.ready("voidguard", now, 12000)) return;
        Vec3 to = s.lastSafe;
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, p.getX(), p.getY() + 1, p.getZ(), 60, 0.5, 1, 0.5, 0.1);
        p.teleportTo(level, to.x, to.y + 0.1, to.z, p.getYRot(), p.getXRot());
        p.setDeltaMovement(Vec3.ZERO);
        p.hurtMarked = true;
        p.resetFallDistance();
        p.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.SLOW_FALLING, 100, 0));
        HaroldManager.teleportNear(h, p, true);
        level.sendParticles(ParticleTypes.REVERSE_PORTAL, to.x, to.y + 1, to.z, 60, 0.5, 1, 0.5, 0.1);
        level.playSound(null, p.blockPosition(), net.minecraft.sounds.SoundEvents.ENDERMAN_TELEPORT, net.minecraft.sounds.SoundSource.PLAYERS, 1f, 0.8f);
        Talk.say(h, "skill.voidguard", Talk.P.URGENT);
        h.brain.hearts(3);
    }

    /** Игрок что-то бросил рядом: рыбу Гарольд съест, остальное обнюхает. */
    private static void watchDrops(ServerPlayer p, HaroldEntity h, State s, long now) {
        List<net.minecraft.world.entity.item.ItemEntity> items = h.level().getEntitiesOfClass(
                net.minecraft.world.entity.item.ItemEntity.class, h.getBoundingBox().inflate(6, 3, 6),
                ie -> ie.isAlive() && ie.getAge() < 60 && ie.getOwner() == p);
        for (net.minecraft.world.entity.item.ItemEntity ie : items) {
            if (!s.seenDrops.add(ie.getUUID())) continue;
            if (s.seenDrops.size() > 64) s.seenDrops.clear();
            if (HaroldBrain.isFish(ie.getItem()) && h.brain.eatTicks == 0) {
                h.brain.request(HaroldBrain.Act.EAT_DROPPED, 120, null, ie);
                Talk.say(h, "owner.drop.fish", Talk.P.REPLY);
                return;
            }
            // всё остальное, что ты бросил, — подбирает: броню наденет, оружие возьмёт, остальное в сумку
            if (!h.brain.isSulking() && h.getTarget() == null) {
                h.brain.request(HaroldBrain.Act.PICKUP, 140, null, ie);
                if (s.ready("drop", now, 200)) Talk.say(h, "owner.drop", Talk.P.EVENT, "item", ie.getItem().getHoverName().getString().toLowerCase());
            } else if (s.ready("drop_sulk", now, 400)) {
                Talk.say(h, "owner.drop.sulk", Talk.P.EVENT);
            }
            return;
        }
    }

    /** Утренний подарок, если Гарольд тебя любит. */
    static void maybeGift(HaroldEntity h, State s, long day) {
        if (h.isRemoved() || h.isKnocked() || s.lastGiftDay == day || h.brain.isSulking()) return;
        if (h.brain.affection() < 25 || RNG.nextFloat() > 0.45f) return;
        s.lastGiftDay = day;
        h.brain.prepareGift();
    }

    // ---- клики игрока по мобам и предметам (EventHooks) ----
    public static void onUseEntity(ServerPlayer p, Entity target, ItemStack held) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.isKnocked() || h.level() != p.level() || h.distanceTo(p) > 16 || target instanceof HaroldEntity) return;
        State s = st(p);
        long now = p.level().getGameTime();
        String heldPath = held.isEmpty() ? "" : BuiltInRegistries.ITEM.getKey(held.getItem()).getPath();
        if (target instanceof net.minecraft.world.entity.npc.AbstractVillager) {
            if (s.ready("trade", now, 3600)) Talk.say(h, "owner.trade", Talk.P.EVENT);
        } else if (heldPath.equals("shears") && target instanceof net.minecraft.world.entity.animal.Sheep) {
            if (s.ready("shear", now, 3600)) Talk.say(h, "owner.shear", Talk.P.EVENT);
        } else if (heldPath.equals("bucket") && target instanceof net.minecraft.world.entity.animal.Cow) {
            if (s.ready("milk_cow", now, 2400)) Talk.say(h, "owner.milk_cow", Talk.P.EVENT);
        } else if (heldPath.equals("name_tag")) {
            if (s.ready("nametag", now, 1200)) Talk.say(h, "owner.nametag_mob", Talk.P.EVENT, "mob", mobName(target));
        } else if (heldPath.equals("lead")) {
            if (s.ready("lead", now, 2400)) Talk.say(h, "owner.lead", Talk.P.EVENT);
        } else if (target instanceof net.minecraft.world.entity.animal.Animal a && a.isFood(held)) {
            if (s.ready("breed", now, 3600)) Talk.say(h, "owner.breed", Talk.P.EVENT, "mob", mobName(target));
        } else if (target instanceof Cat || target instanceof net.minecraft.world.entity.animal.Wolf) {
            if (s.ready("pet_other", now, 1200)) {
                Talk.say(h, "jealous.pet", Talk.P.EVENT);
                h.brain.setMood(Mood.GRUMPY, 600);
            }
        }
    }

    public static void onUseItem(ServerPlayer p, ItemStack held) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.isKnocked() || h.level() != p.level() || h.distanceTo(p) > 16 || held.isEmpty()) return;
        State s = st(p);
        long now = p.level().getGameTime();
        String path = BuiltInRegistries.ITEM.getKey(held.getItem()).getPath();
        String g = switch (path) {
            case "ender_pearl" -> "owner.pearl";
            case "potion", "splash_potion", "lingering_potion" -> "owner.potion";
            case "spyglass" -> "owner.spyglass";
            case "goat_horn" -> "owner.horn";
            case "snowball" -> "owner.snowball";
            case "egg" -> "owner.egg";
            case "firework_rocket" -> p.isFallFlying() ? "owner.firework" : null;
            case "milk_bucket" -> "owner.milk";
            case "bow", "crossbow" -> "owner.bow";
            case "trident" -> "owner.trident";
            case "ender_eye" -> "owner.ender_eye";
            default -> null;
        };
        if (g != null && s.ready("item_" + path, now, 2400) && RNG.nextFloat() < 0.7f) {
            Talk.say(h, g, Talk.P.EVENT);
        }
    }

    // =====================================================================
    //   События (зовёт EventHooks)
    // =====================================================================
    public static void onPlayerDeath(ServerPlayer p, DamageSource src) {
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        String cause = causeKey(src);
        pr.playerDeaths++;
        pr.sessionPlayerDeaths++;
        pr.sessionDeathCause = cause;
        HaroldEntity h = HaroldManager.get(p);
        pr.remember("player_died", cause, h != null ? h.brain.day() : 0);
        HaroldMemory.get(p.server).setDirty();
        st(p).pendingDeathCause = cause;
        if (h != null && h.level() == p.level() && h.distanceTo(p) < 32) {
            Talk.sayAngry(h, "owner.died.now", Talk.P.URGENT);
        }
    }

    public static void onPlayerRespawn(ServerPlayer p) {
        State s = st(p);
        String cause = s.pendingDeathCause;
        s.pendingDeathCause = null;
        if (cause == null) return;
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        HaroldManager.schedule(60, () -> {
            HaroldEntity h = HaroldManager.get(p);
            if (h == null) return;
            if (h.level() != p.level() || h.distanceTo(p) > 24) HaroldManager.teleportNear(h, p, true);
            String g = "owner.respawn." + cause;
            if (!Lines.has(g)) g = "owner.respawn";
            if (pr.playerDeaths >= 5 && RNG.nextFloat() < 0.4f) g = "owner.respawn.again";
            Talk.say(h, g, Talk.P.URGENT, "n", String.valueOf(pr.playerDeaths), "cause", causeText(cause));
        });
    }

    public static void onKill(ServerPlayer p, LivingEntity victim) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.level() != p.level() || h.distanceTo(p) > 24) return;
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        State s = st(p);
        long now = p.level().getGameTime();
        String path = typePath(victim);
        pr.killsSeen++;
        pr.pendingXp += 1;
        s.kills.add(now);
        while (!s.kills.isEmpty() && now - s.kills.peekFirst() > 600) s.kills.pollFirst();
        if (s.kills.size() >= 5 && s.ready("kill_streak", now, 2400)) {
            s.kills.clear();
            Talk.say(h, "kill.streak", Talk.P.EVENT);
            return;
        }
        if (path.equals("ender_dragon")) {
            pr.remember("dragon", "", h.brain.day());
            pr.pendingXp += 60;
            pr.learn("kill:ender_dragon");
            Talk.say(h, "kill.ender_dragon", Talk.P.URGENT);
            return;
        }
        if (path.equals("wither")) {
            pr.remember("wither", "", h.brain.day());
            pr.learn("kill:wither");
            Talk.say(h, "kill.wither", Talk.P.URGENT);
            return;
        }
        if (!pr.knows("kill:" + path)) {
            String g = Lines.has("kill." + path + ".first") ? "kill." + path + ".first" : (victim instanceof Enemy ? "kill.first" : "kill.animal.first");
            if (Talk.say(h, g, Talk.P.EVENT, "mob", mobName(victim))) pr.learn("kill:" + path);
            return;
        }
        if (s.ready("kill", now, 500) && RNG.nextFloat() < 0.3f) {
            String g = Lines.has("kill." + path) ? "kill." + path : (victim instanceof Enemy ? "kill.generic" : "kill.animal");
            Talk.say(h, g, Talk.P.EVENT, "mob", mobName(victim));
        }
    }

    /** Кто-то рядом пострадал от взрыва — Гарольд пугается (зовёт EventHooks). */
    public static void onExplosionNear(LivingEntity victim) {
        for (HaroldEntity h : HaroldManager.all()) {
            if (h.isRemoved() || h.level() != victim.level() || h.distanceTo(victim) > 20) continue;
            ServerPlayer owner = h.getOwnerPlayer();
            if (owner == null) continue;
            State s = st(owner);
            if (s.ready("boom", h.level().getGameTime(), 100)) h.brain.onBoom(victim.position());
        }
    }

    public static void onHaroldKill(HaroldEntity h, LivingEntity victim) {
        if (h.brain.hunting && (victim instanceof net.minecraft.world.entity.animal.Chicken || victim instanceof net.minecraft.world.entity.animal.Rabbit)) {
            h.brain.hunting = false;
            Vec3 at = victim.position();
            HaroldManager.schedule(6, () -> {
                // съедает добычу (сырое мясо), перья оставляет
                for (net.minecraft.world.entity.item.ItemEntity ie : h.level().getEntitiesOfClass(net.minecraft.world.entity.item.ItemEntity.class,
                        new net.minecraft.world.phys.AABB(at, at).inflate(2), e -> e.getItem().has(net.minecraft.core.component.DataComponents.FOOD))) {
                    ie.discard();
                }
                h.brain.startEating(new ItemStack(victim instanceof net.minecraft.world.entity.animal.Chicken
                        ? net.minecraft.world.item.Items.CHICKEN : net.minecraft.world.item.Items.RABBIT), 40);
                h.brain.hunger = 0;
                Talk.say(h, "hunger.got", Talk.P.EVENT);
            });
            return;
        }
        HaroldMemory.Profile hp = h.brain.profile();
        if (hp != null) hp.pendingXp += 5;
        h.brain.setMood(Mood.HAPPY, 600);
        Talk.say(h, "fight.win", Talk.P.EVENT, "mob", mobName(victim));
    }

    public static void onBlockBreak(ServerPlayer p, BlockState state) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.level() != p.level() || h.distanceTo(p) > 20) return;
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        State s = st(p);
        long now = p.level().getGameTime();
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();

        s.breaks.add(now);
        if (h.getTarget() == null && !h.brain.isSulking() && h.distanceTo(p) < 10 && s.ready("watch_dig", now, 500) && RNG.nextFloat() < 0.5f) {
            h.brain.request(HaroldBrain.Act.WATCH_POS, 100, p.blockPosition(), null);
        }
        while (!s.breaks.isEmpty() && now - s.breaks.peekFirst() > 600) s.breaks.pollFirst();

        if (state.is(net.minecraft.tags.BlockTags.SMALL_FLOWERS) && s.ready("flower", now, 2400)) {
            Talk.say(h, "owner.flower", Talk.P.EVENT);
            return;
        }
        if (state.getBlock() instanceof net.minecraft.world.level.block.CropBlock crop && crop.isMaxAge(state)
                && s.ready("harvest", now, 3600)) {
            Talk.say(h, "owner.harvest", Talk.P.EVENT);
            return;
        }
        String ore = oreCategory(path);
        if (ore != null) {
            if (!pr.knows("ore:" + ore)) {
                if (Talk.say(h, "ore." + ore + ".first", Talk.P.EVENT)) {
                    pr.learn("ore:" + ore);
                    if (ore.equals("diamond") || ore.equals("debris")) pr.remember("first_" + ore, "", h.brain.day());
                }
            } else if ((ore.equals("diamond") || ore.equals("debris") || ore.equals("emerald")) && s.ready("ore_" + ore, now, 1200)) {
                Talk.say(h, "ore." + ore, Talk.P.EVENT);
            }
            return;
        }
        if (path.endsWith("_log") || path.endsWith("_stem")) {
            firstOr(h, pr, s, now, "act:wood", "wood.first", "wood", 18000);
            return;
        }
        if (path.equals("spawner") && s.ready("spawner", now, 2400)) {
            Talk.say(h, "block.spawner", Talk.P.EVENT);
            return;
        }
        if (s.breaks.size() >= 30 && s.ready("mine_streak", now, 7200)) {
            Talk.say(h, "mine.streak", Talk.P.EVENT);
        }
    }

    public static void onUseBlock(ServerPlayer p, BlockState state, ItemStack held) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.level() != p.level() || h.distanceTo(p) > 16) return;
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        State s = st(p);
        long now = p.level().getGameTime();
        String path = BuiltInRegistries.BLOCK.getKey(state.getBlock()).getPath();

        if (held.getItem() instanceof BlockItem && !p.isShiftKeyDown()) {
            s.places.add(now);
            while (!s.places.isEmpty() && now - s.places.peekFirst() > 1200) s.places.pollFirst();
            if (s.places.size() >= 30 && s.ready("build", now, 7200)) {
                Talk.say(h, "build.watch", Talk.P.EVENT);
            }
        }
        String heldPath = BuiltInRegistries.ITEM.getKey(held.getItem()).getPath();
        if (heldPath.equals("flint_and_steel") && path.equals("obsidian")) {
            firstOr(h, pr, s, now, "act:portal", "owner.portal.first", "owner.portal", 6000);
            return;
        }
        switch (path) {
            case "chest", "barrel", "trapped_chest" -> {
                if (s.ready("chest", now, 6000) && RNG.nextFloat() < 0.35f) Talk.say(h, "block.chest", Talk.P.EVENT);
            }
            case "crafting_table" -> firstOnly(h, pr, "block:crafting_table", "block.crafting_table.first");
            case "furnace", "blast_furnace", "smoker" -> firstOnly(h, pr, "block:furnace", "block.furnace.first");
            case "enchanting_table" -> firstOnly(h, pr, "block:enchanting_table", "block.enchanting_table.first");
            case "anvil", "chipped_anvil", "damaged_anvil" -> firstOnly(h, pr, "block:anvil", "block.anvil.first");
            case "brewing_stand" -> firstOnly(h, pr, "block:brewing_stand", "block.brewing_stand.first");
            case "farmland", "dirt", "grass_block" -> {
                if ((heldPath.endsWith("_hoe") || heldPath.endsWith("seeds") || heldPath.equals("potato") || heldPath.equals("carrot"))
                        && s.ready("farm", now, 6000)) {
                    Talk.say(h, "owner.farm", Talk.P.EVENT);
                }
            }
            case "cake" -> {
                if (s.ready("cake", now, 2400)) Talk.say(h, "owner.cake", Talk.P.EVENT);
            }
            case "bell" -> {
                if (s.ready("bell", now, 1200)) Talk.say(h, "block.bell", Talk.P.EVENT);
            }
            case "composter", "lectern", "loom", "cartography_table", "smithing_table", "grindstone", "stonecutter" -> {
                if (s.ready("workblock", now, 6000) && RNG.nextFloat() < 0.4f) Talk.say(h, "block.workstation", Talk.P.EVENT);
            }
            case "jukebox" -> {
                if (s.ready("jukebox", now, 2400)) Talk.say(h, "block.jukebox", Talk.P.EVENT);
            }
            default -> {}
        }
    }

    private static void firstOnly(HaroldEntity h, HaroldMemory.Profile pr, String key, String group) {
        if (!pr.knows(key) && Talk.say(h, group, Talk.P.EVENT)) pr.learn(key);
    }

    public static void onSleep(ServerPlayer p, BlockPos bed) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.level() != p.level() || h.distanceTo(p) > 32) return;
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        BlockPos hisBed = findHaroldBed(h.level(), bed);
        BlockPos target;
        if (hisBed != null) {
            target = hisBed; // пойдёт и ляжет в свою кровать
        } else {
            Vec3 spot = HaroldManager.findSafeSpot(h.level(), bed, 1, 2);
            target = spot != null ? BlockPos.containing(spot) : bed;
        }
        h.brain.request(HaroldBrain.Act.GO_TO, 200, target, null);
        h.brain.addAffection(1);
        if (!pr.knows("act:sleep")) {
            if (Talk.say(h, "sleep.first", Talk.P.REPLY)) pr.learn("act:sleep");
        } else {
            Talk.say(h, "sleep.goodnight", Talk.P.REPLY);
        }
    }

    public static void onWake(ServerPlayer p) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.level() != p.level()) return;
        long t = p.level().getDayTime() % 24000L;
        if (h.isSleeping()) h.stopSleeping();
        h.standUp();
        h.brain.request(HaroldBrain.Act.STRETCH, 30);
        if (t < 2000) {
            HaroldManager.schedule(30, () -> Talk.say(h, "sleep.morning", Talk.P.EVENT));
            State s = st(p);
            long day = p.level().getDayTime() / 24000L;
            HaroldManager.schedule(120, () -> maybeGift(h, s, day));
        }
    }

    // ---- кровать для Гарольда ----
    /** Ищет рядом свободную кровать (не ту, на которую ложится игрок). */
    public static BlockPos findHaroldBed(Level level, BlockPos playerBed) {
        BlockPos best = null;
        double bd = Double.MAX_VALUE;
        for (BlockPos q : BlockPos.betweenClosed(playerBed.offset(-8, -3, -8), playerBed.offset(8, 3, 8))) {
            BlockState st = level.getBlockState(q);
            if (!st.is(net.minecraft.tags.BlockTags.BEDS)) continue;
            if (st.getValue(net.minecraft.world.level.block.BedBlock.PART) != net.minecraft.world.level.block.state.properties.BedPart.HEAD) continue;
            if (q.equals(playerBed) || st.getValue(net.minecraft.world.level.block.BedBlock.OCCUPIED)) continue;
            double d = q.distSqr(playerBed);
            if (d < bd) {
                bd = d;
                best = q.immutable();
            }
        }
        return best;
    }

    /** null — можно спать; иначе — нельзя (нет кровати для Гарольда). */
    public static Player.BedSleepingProblem allowSleep(ServerPlayer p, BlockPos bed) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.isKnocked() || h.level() != p.level()) return null;
        Level level = p.level();
        if (level.isDay() && !level.isThundering()) return null; // днём ванилла и так не даст
        if (findHaroldBed(level, bed) != null) return null;
        p.displayClientMessage(net.minecraft.network.chat.Component.literal("Гарольду нужна своя кровать рядом (до 8 блоков)"), true);
        State s = st(p);
        if (s.ready("bed_need", level.getGameTime(), 100)) Talk.say(h, "bed.need", Talk.P.URGENT);
        return Player.BedSleepingProblem.OTHER_PROBLEM;
    }

    public static void onPlayerChangedWorld(ServerPlayer p) {
        // реплики говорятся, когда Гарольд догонит игрока (onHaroldChangedDimension)
    }

    public static void onHaroldChangedDimension(ServerPlayer p, HaroldEntity h) {
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        String dim = h.level().dimension() == Level.NETHER ? "nether" : h.level().dimension() == Level.END ? "end" : "overworld";
        HaroldManager.schedule(25, () -> {
            if (dim.equals("overworld")) {
                Talk.say(h, "dim.overworld.back", Talk.P.EVENT);
                return;
            }
            if (!pr.knows("dim:" + dim)) {
                if (Talk.say(h, "dim." + dim + ".first", Talk.P.URGENT)) {
                    pr.learn("dim:" + dim);
                    pr.remember("first_" + dim, "", h.brain.day());
                }
            } else {
                Talk.say(h, "dim." + dim, Talk.P.EVENT);
            }
        });
    }

    public static void onPlayerDamaged(ServerPlayer p, DamageSource src, float amount) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || h.level() != p.level() || h.distanceTo(p) > 20 || !p.isAlive()) return;
        State s = st(p);
        long now = p.level().getGameTime();
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        if (pr.has(Skills.FURY) && src.getEntity() instanceof LivingEntity && !(src.getEntity() instanceof Player)) {
            h.addEffect(new net.minecraft.world.effect.MobEffectInstance(net.minecraft.world.effect.MobEffects.MOVEMENT_SPEED, 100, 1, false, false));
        }
        if (src.is(DamageTypeTags.IS_FALL) && amount >= 5 && s.ready("fall", now, 600)) {
            HaroldManager.schedule(10, () -> Talk.say(h, "owner.fall", Talk.P.EVENT));
        } else if (src.is(DamageTypeTags.IS_EXPLOSION) && s.ready("boom", now, 300)) {
            HaroldManager.schedule(10, () -> Talk.sayAngry(h, "owner.explosion", Talk.P.URGENT));
        } else if (src.getEntity() instanceof LivingEntity mob && !(mob instanceof Player) && s.ready("owner_hurt", now, 500) && RNG.nextFloat() < 0.4f) {
            Talk.say(h, "owner.hurt_by", Talk.P.EVENT, "mob", mobName(mob));
        }
    }

    // =====================================================================
    //   Справочники
    // =====================================================================
    public static String typePath(Entity e) {
        return BuiltInRegistries.ENTITY_TYPE.getKey(e.getType()).getPath();
    }

    private static final Map<String, String> MOB_NAMES = new HashMap<>();

    static {
        String[] m = {
                "creeper", "крипер", "zombie", "зомби", "skeleton", "скелет", "spider", "паук", "cave_spider", "пещерный паук",
                "enderman", "эндермен", "witch", "ведьма", "slime", "слизень", "magma_cube", "магмовый куб", "villager", "житель",
                "iron_golem", "железный голем", "cat", "кот", "ocelot", "оцелот", "wolf", "волк", "chicken", "курица",
                "cow", "корова", "pig", "свинья", "sheep", "овца", "horse", "лошадь", "donkey", "осёл", "mule", "мул",
                "fox", "лиса", "bee", "пчела", "axolotl", "аксолотль", "frog", "лягушка", "tadpole", "головастик",
                "parrot", "попугай", "rabbit", "кролик", "phantom", "фантом", "drowned", "утопленник", "husk", "кадавр",
                "stray", "зимогор", "pillager", "разбойник", "vindicator", "поборник", "evoker", "заклинатель",
                "ravager", "разоритель", "vex", "вредина", "warden", "варден", "piglin", "пиглин", "piglin_brute", "пиглин-громила",
                "zombified_piglin", "зомби-пиглин", "ghast", "гаст", "blaze", "ифрит", "wither_skeleton", "скелет-иссушитель",
                "hoglin", "хоглин", "zoglin", "зоглин", "strider", "лавомерка", "shulker", "шалкер", "endermite", "эндермит",
                "ender_dragon", "дракон", "wither", "иссушитель", "allay", "тихоня", "sniffer", "нюхач", "camel", "верблюд",
                "panda", "панда", "turtle", "черепаха", "dolphin", "дельфин", "squid", "спрут", "glow_squid", "светящийся спрут",
                "goat", "коза", "llama", "лама", "trader_llama", "лама торговца", "wandering_trader", "торговец", "bat", "летучая мышь",
                "silverfish", "чешуйница", "guardian", "страж", "elder_guardian", "древний страж", "polar_bear", "белый медведь",
                "mooshroom", "грибная корова", "salmon", "лосось", "cod", "треска", "tropical_fish", "тропическая рыбка",
                "pufferfish", "иглобрюх", "armadillo", "броненосец", "breeze", "вихрь", "bogged", "болотник",
                "zombie_villager", "зомби-житель", "skeleton_horse", "лошадь-скелет", "snow_golem", "снеговик",
                "zombie_horse", "лошадь-зомби", "item", "штука"};
        for (int i = 0; i + 1 < m.length; i += 2) MOB_NAMES.put(m[i], m[i + 1]);
    }

    public static String mobName(Entity e) {
        if (e == null) return "что-то";
        String path = typePath(e);
        String n = MOB_NAMES.get(path);
        return n != null ? n : path.replace('_', ' ');
    }

    public static String causeKey(DamageSource src) {
        if (src.is(DamageTypes.LAVA)) return "lava";
        if (src.is(DamageTypes.FELL_OUT_OF_WORLD)) return "void";
        if (src.is(DamageTypes.STARVE)) return "starve";
        if (src.is(DamageTypeTags.IS_FALL)) return "fall";
        if (src.is(DamageTypeTags.IS_DROWNING)) return "drown";
        if (src.is(DamageTypeTags.IS_FREEZING)) return "freeze";
        if (src.is(DamageTypeTags.IS_EXPLOSION)) return src.getEntity() instanceof Creeper ? "creeper" : "explosion";
        if (src.is(DamageTypeTags.IS_FIRE)) return "fire";
        if (src.getEntity() instanceof Player) return "player";
        if (src.getEntity() instanceof LivingEntity) return "mob";
        return "generic";
    }

    public static String causeText(String key) {
        if (key == null) return "как-то";
        return switch (key) {
            case "lava" -> "в лаве";
            case "void" -> "в пустоте";
            case "starve" -> "от голода";
            case "fall" -> "с высоты";
            case "drown" -> "в воде";
            case "freeze" -> "от холода";
            case "creeper" -> "от крипера";
            case "explosion" -> "от взрыва";
            case "fire" -> "в огне";
            case "player" -> "от игрока";
            case "mob" -> "от моба";
            default -> "как-то глупо";
        };
    }

    private static String oreCategory(String path) {
        if (path.equals("ancient_debris")) return "debris";
        if (!path.endsWith("_ore")) return null;
        if (path.contains("diamond")) return "diamond";
        if (path.contains("emerald")) return "emerald";
        if (path.contains("gold")) return "gold";
        if (path.contains("iron")) return "iron";
        if (path.contains("copper")) return "copper";
        if (path.contains("coal")) return "coal";
        if (path.contains("redstone")) return "redstone";
        if (path.contains("lapis")) return "lapis";
        if (path.contains("quartz")) return "quartz";
        return null;
    }

    private static String biomeCategory(String p) {
        if (p.contains("deep_dark")) return "deep_dark";
        if (p.contains("lush")) return "lush_caves";
        if (p.contains("dripstone")) return "dripstone";
        if (p.contains("crimson")) return "crimson";
        if (p.contains("warped")) return "warped";
        if (p.contains("soul_sand")) return "soul_valley";
        if (p.contains("basalt")) return "basalt";
        if (p.equals("nether_wastes")) return "nether_wastes";
        if (p.contains("end")) return "end";
        if (p.contains("mushroom")) return "mushroom";
        if (p.contains("cherry")) return "cherry";
        if (p.contains("desert")) return "desert";
        if (p.contains("badlands")) return "badlands";
        if (p.contains("jungle") || p.contains("bamboo")) return "jungle";
        if (p.contains("swamp")) return "swamp";
        if (p.contains("ocean")) return "ocean";
        if (p.contains("beach") || p.contains("shore")) return "beach";
        if (p.contains("river")) return "river";
        if (p.contains("snow") || p.contains("frozen") || p.contains("ice") || p.contains("grove")) return "snowy";
        if (p.contains("peaks") || p.contains("slopes") || p.contains("windswept") || p.contains("stony")) return "mountains";
        if (p.contains("savanna")) return "savanna";
        if (p.contains("taiga")) return "taiga";
        if (p.contains("dark_forest")) return "dark_forest";
        if (p.contains("meadow")) return "meadow";
        if (p.contains("forest") || p.contains("birch")) return "forest";
        if (p.contains("plains")) return "plains";
        return p;
    }

    private static String biomeName(String cat) {
        return switch (cat) {
            case "deep_dark" -> "глубокая тьма";
            case "lush_caves" -> "пышные пещеры";
            case "dripstone" -> "сталактитовые пещеры";
            case "crimson" -> "багровый лес";
            case "warped" -> "искажённый лес";
            case "soul_valley" -> "долина душ";
            case "basalt" -> "базальтовые дельты";
            case "nether_wastes" -> "пустоши незера";
            case "mushroom" -> "грибной остров";
            case "cherry" -> "вишнёвая роща";
            case "desert" -> "пустыня";
            case "badlands" -> "пустошь";
            case "jungle" -> "джунгли";
            case "swamp" -> "болото";
            case "ocean" -> "океан";
            case "beach" -> "пляж";
            case "river" -> "речка";
            case "snowy" -> "снега";
            case "mountains" -> "горы";
            case "savanna" -> "саванна";
            case "taiga" -> "тайга";
            case "dark_forest" -> "тёмный лес";
            case "meadow" -> "луг";
            case "forest" -> "лес";
            case "plains" -> "равнина";
            default -> cat.replace('_', ' ');
        };
    }
}
