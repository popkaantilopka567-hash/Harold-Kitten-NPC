package com.harold.brain;

import com.harold.HaroldMod;
import com.harold.entity.HaroldEntity;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/**
 * Следит, чтобы у каждого игрока был ровно один Гарольд:
 * появляется при входе, уходит вместе с игроком (и запоминается), ходит за ним в другие измерения,
 * догоняет телепортом, если сильно отстал, возвращается после смерти.
 */
public final class HaroldManager {
    private static final Map<UUID, UUID> ACTIVE_ID = new HashMap<>();
    private static final Map<UUID, HaroldEntity> ACTIVE = new HashMap<>();
    private static final Map<UUID, Long> RESPAWN_AT = new HashMap<>();
    private static final Map<UUID, Long> JOINED_AT = new HashMap<>();
    private static final List<Task> TASKS = new ArrayList<>();
    private static final Random RNG = new Random();
    private static long tick;

    private record Task(long due, Runnable r) {}

    private HaroldManager() {}

    public static void clear() {
        ACTIVE_ID.clear();
        ACTIVE.clear();
        RESPAWN_AT.clear();
        JOINED_AT.clear();
        TASKS.clear();
        WorldWatcher.clear();
    }

    public static void schedule(int delayTicks, Runnable r) {
        TASKS.add(new Task(tick + delayTicks, r));
    }

    public static HaroldEntity get(ServerPlayer owner) {
        HaroldEntity h = ACTIVE.get(owner.getUUID());
        if (h == null || h.isRemoved() || !h.isAlive()) return null;
        return h;
    }

    public static HaroldMemory.Profile profile(ServerPlayer p) {
        return HaroldMemory.get(p.server).profile(p.getUUID(), p.getGameProfile().getName());
    }

    /** Вызывается из тика сущности. false — это лишняя копия, её убрали. */
    public static boolean validate(HaroldEntity h) {
        UUID owner = h.getOwnerId();
        if (owner == null) {
            h.discard();
            return false;
        }
        UUID active = ACTIVE_ID.get(owner);
        if (active == null || !active.equals(h.getUUID())) {
            h.discard();
            return false;
        }
        ACTIVE.put(owner, h);
        return true;
    }

    public static int ownerAfkTicks(ServerPlayer p) {
        if (p == null) return 0;
        return WorldWatcher.afkTicks(p);
    }

    // =====================================================================
    public static void onJoin(ServerPlayer player) {
        JOINED_AT.put(player.getUUID(), tick);
        HaroldMemory.Profile pr = profile(player);
        pr.sessions++;
        HaroldMemory.get(player.server).setDirty();
        schedule(50, () -> {
            if (player.hasDisconnected()) return;
            HaroldEntity h = spawnFor(player, pr);
            if (h != null) schedule(30, () -> greet(h, player, pr));
        });
    }

    public static void onDisconnect(ServerPlayer player) {
        UUID id = player.getUUID();
        HaroldMemory mem = HaroldMemory.get(player.server);
        HaroldMemory.Profile pr = mem.profile(id, player.getGameProfile().getName());
        HaroldEntity h = ACTIVE.get(id);
        boolean sulking = false;
        if (h != null && !h.isRemoved() && h.isAlive()) {
            sulking = h.brain.isSulking();
            pr.haroldData = h.saveWithoutId(new CompoundTag());
            h.discard();
        }
        pr.endSession(player.level().isNight(), sulking);
        mem.setDirty();
        ACTIVE.remove(id);
        ACTIVE_ID.remove(id);
        RESPAWN_AT.remove(id);
        JOINED_AT.remove(id);
        WorldWatcher.forget(id);
    }

    private static HaroldEntity spawnFor(ServerPlayer player, HaroldMemory.Profile pr) {
        ServerLevel level = player.serverLevel();
        HaroldEntity h = HaroldMod.HAROLD.create(level);
        if (h == null) return null;
        if (pr.haroldData != null) {
            try {
                h.load(pr.haroldData);
            } catch (Exception e) {
                HaroldMod.LOG.warn("Не удалось восстановить Гарольда, создаю заново", e);
            }
        }
        h.setUUID(UUID.randomUUID());
        h.setOwnerId(player.getUUID());
        h.setCustomName(null);
        h.setKnocked(false);
        Skills.apply(h, pr);
        if (h.getHealth() < 10f) h.setHealth(Math.max(10f, h.getMaxHealth() * 0.6f));
        h.brain.stay = false;
        h.standUp();
        Vec3 pos = findSafeSpot(level, player.blockPosition(), 2, 4);
        if (pos == null) pos = player.position();
        h.moveTo(pos.x, pos.y, pos.z, player.getYRot() + 180f, 0f);
        h.setDeltaMovement(Vec3.ZERO);
        ACTIVE_ID.put(player.getUUID(), h.getUUID());
        ACTIVE.put(player.getUUID(), h);
        level.addFreshEntity(h);
        return h;
    }

    private static void greet(HaroldEntity h, ServerPlayer p, HaroldMemory.Profile pr) {
        if (h.isRemoved()) return;
        if (!pr.met) {
            pr.met = true;
            pr.remember("met", "", h.brain.day());
            HaroldMemory.get(p.server).setDirty();
            Talk.say(h, "greet.first", Talk.P.URGENT);
            h.brain.request(HaroldBrain.Act.WAVE, 40);
            schedule(110, () -> Talk.say(h, "greet.first2", Talk.P.REPLY));
            schedule(230, () -> Talk.say(h, "greet.first3", Talk.P.REPLY));
            return;
        }
        long away = pr.lastLogoutMs > 0 ? System.currentTimeMillis() - pr.lastLogoutMs : 0;
        String g;
        if (pr.lastKilledByOwner) g = "greet.back.killed";
        else if (pr.lastHits >= 4) g = "greet.back.hit";
        else if (pr.lastSulking) g = "greet.back.sulk";
        else if (pr.lastHaroldDied) g = "greet.back.harold_died";
        else if (pr.lastPlayerDeaths > 0) g = "greet.back.died";
        else if (pr.lastFish >= 2) g = "greet.back.fish";
        else if (away > 3L * 24 * 3600 * 1000) g = "greet.back.very_long";
        else if (away > 8L * 3600 * 1000) g = "greet.back.long";
        else if (away < 5L * 60 * 1000) g = "greet.back.quick";
        else if (pr.lastLeftAtNight) g = "greet.back.night";
        else g = "greet.back";

        if (!g.equals("greet.back.hit") && !g.equals("greet.back.killed") && !g.equals("greet.back.sulk")) {
            h.brain.request(HaroldBrain.Act.WAVE, 40);
        }
        long days = away / (24L * 3600 * 1000);
        String cause = WorldWatcher.causeText(pr.lastDeathCause);
        Talk.say(h, g, Talk.P.URGENT, "n", String.valueOf(pr.lastHits), "days", String.valueOf(Math.max(1, days)), "cause", cause);
        if (pr.lastHits >= 4 || pr.lastKilledByOwner) {
            h.brain.setMood(Mood.GRUMPY, 2400);
        }
    }

    public static void onHaroldDied(HaroldEntity h) {
        UUID owner = h.getOwnerId();
        if (owner == null) return;
        ACTIVE.remove(owner);
        ACTIVE_ID.remove(owner);
        RESPAWN_AT.put(owner, tick + 600);
        if (h.getServer() != null) {
            HaroldMemory.Profile pr = HaroldMemory.get(h.getServer()).profile(owner, null);
            CompoundTag tag = h.saveWithoutId(new CompoundTag());
            tag.putFloat("Health", 20f);
            tag.putShort("DeathTime", (short) 0);
            tag.putShort("HurtTime", (short) 0);
            pr.haroldData = tag;
        }
    }

    public static void onCall(ServerPlayer p) {
        HaroldEntity h = get(p);
        if (h != null && h.isKnocked()) {
            p.displayClientMessage(net.minecraft.network.chat.Component.literal("Гарольд в отключке. Ударь его 3 раза, чтобы очнулся"), true);
            return;
        }
        if (h == null) {
            if (RESPAWN_AT.containsKey(p.getUUID())) {
                p.displayClientMessage(net.minecraft.network.chat.Component.literal("Гарольд ещё приходит в себя..."), true);
                return;
            }
            // остался сторожить где-то далеко и выгрузился — прибегает заново
            HaroldMemory.Profile pr = profile(p);
            HaroldEntity fresh = spawnFor(p, pr);
            if (fresh != null) schedule(10, () -> Talk.say(fresh, "call.far", Talk.P.REPLY));
            return;
        }
        boolean wasStaying = h.brain.stay;
        h.brain.stay = false;
        if (h.brain.isSulking() && RNG.nextFloat() < 0.6f) {
            Talk.say(h, "call.sulk", Talk.P.REPLY);
            return;
        }
        if (h.level() != p.level() || h.distanceTo(p) > 40) {
            teleportNear(h, p, true);
            Talk.say(h, "call.far", Talk.P.REPLY);
        } else {
            h.brain.request(HaroldBrain.Act.FOLLOW, 0);
            Talk.say(h, wasStaying ? "cmd.follow" : "call", Talk.P.REPLY);
        }
    }

    // =====================================================================
    public static void tick(MinecraftServer server) {
        tick++;
        if (!TASKS.isEmpty()) {
            List<Task> due = new ArrayList<>();
            Iterator<Task> it = TASKS.iterator();
            while (it.hasNext()) {
                Task t = it.next();
                if (t.due <= tick) {
                    due.add(t);
                    it.remove();
                }
            }
            for (Task t : due) {
                try {
                    t.r.run();
                } catch (Exception e) {
                    HaroldMod.LOG.warn("Ошибка в задаче Гарольда", e);
                }
            }
        }
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            HaroldEntity h = get(p);
            if (h != null && !h.isKnocked()) WorldWatcher.tickFast(p, h, p.level().getGameTime());
        }
        if (tick % 20 != 0) return;

        HaroldMemory mem = HaroldMemory.get(server);
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            UUID id = p.getUUID();
            HaroldMemory.Profile pr = mem.profile(id, p.getGameProfile().getName());
            pr.playTicks += 20;

            // возрождение после смерти
            Long respawn = RESPAWN_AT.get(id);
            if (respawn != null) {
                if (tick >= respawn && p.isAlive()) {
                    RESPAWN_AT.remove(id);
                    HaroldEntity h = spawnFor(p, pr);
                    if (h != null) {
                        boolean byOwner = pr.sessionKilledByOwner;
                        schedule(20, () -> Talk.say(h, byOwner ? "respawn.by_owner" : "respawn", Talk.P.URGENT));
                        if (byOwner) h.brain.setMood(Mood.GRUMPY, 3600);
                    }
                }
                continue;
            }

            HaroldEntity h = get(p);
            // подстраховка: если Гарольда почему-то нет, а игрок давно в игре — вернуть
            if (h == null && !ACTIVE_ID.containsKey(id) && tick - JOINED_AT.getOrDefault(id, tick) > 200) {
                h = spawnFor(p, pr);
            }
            if (h == null) {
                // активный, но выгружен (остался сторожить далеко) — ждём
                continue;
            }

            if (h.isKnocked()) continue; // лежит в отключке — никуда не телепортируется

            if (!p.isSpectator() && !h.brain.stay && p.isAlive()) {
                if (h.level() != p.level()) {
                    transferDimension(h, p);
                    continue;
                }
                double d = h.distanceTo(p);
                if (d > 48 || (d > 24 && !h.hasLineOfSight(p) && p.isFallFlying())) {
                    teleportNear(h, p, false);
                }
            }

            if (pr.pendingXp > 0) {
                int xp = pr.pendingXp;
                pr.pendingXp = 0;
                Skills.addXp(h, pr, xp);
            }
            WorldWatcher.tickSecond(p, h, pr);

            if (tick % 600 == 0) {
                pr.haroldData = h.saveWithoutId(new CompoundTag());
                mem.setDirty();
            }
        }
    }

    private static void transferDimension(HaroldEntity old, ServerPlayer p) {
        ServerLevel dest = p.serverLevel();
        Vec3 pos = findSafeSpot(dest, p.blockPosition(), 1, 3);
        if (pos == null) pos = p.position();
        CompoundTag tag = old.saveWithoutId(new CompoundTag());
        old.discard();
        HaroldEntity h = HaroldMod.HAROLD.create(dest);
        if (h == null) return;
        h.load(tag);
        h.setUUID(UUID.randomUUID());
        h.setOwnerId(p.getUUID());
        h.moveTo(pos.x, pos.y, pos.z, p.getYRot(), 0f);
        h.setDeltaMovement(Vec3.ZERO);
        h.standUp();
        ACTIVE_ID.put(p.getUUID(), h.getUUID());
        ACTIVE.put(p.getUUID(), h);
        dest.addFreshEntity(h);
        WorldWatcher.onHaroldChangedDimension(p, h);
    }

    public static void teleportNear(HaroldEntity h, ServerPlayer p, boolean force) {
        if (h.isKnocked()) return;
        if (h.level() != p.level()) {
            transferDimension(h, p);
            return;
        }
        ServerLevel level = p.serverLevel();
        Vec3 pos = findSafeSpot(level, p.blockPosition(), 2, 4);
        if (pos == null) {
            if (!force) return;
            pos = p.position();
        }
        h.standUp();
        h.getNavigation().stop();
        h.teleportTo(pos.x, pos.y, pos.z);
        h.setDeltaMovement(Vec3.ZERO);
    }

    /** Ищет место, где можно стоять: твёрдый пол, две пустые клетки, без жидкости. */
    public static Vec3 findSafeSpot(Level level, BlockPos center, int minR, int maxR) {
        for (int i = 0; i < 40; i++) {
            int r = minR + RNG.nextInt(Math.max(1, maxR - minR + 1));
            double ang = RNG.nextDouble() * Math.PI * 2;
            int dx = (int) Math.round(Math.cos(ang) * r);
            int dz = (int) Math.round(Math.sin(ang) * r);
            for (int dy = 2; dy >= -3; dy--) {
                BlockPos q = center.offset(dx, dy, dz);
                if (isStandable(level, q)) return Vec3.atBottomCenterOf(q);
            }
        }
        return isStandable(level, center) ? Vec3.atBottomCenterOf(center) : null;
    }

    private static boolean isStandable(Level level, BlockPos q) {
        return level.getBlockState(q).getCollisionShape(level, q).isEmpty()
                && level.getBlockState(q.above()).getCollisionShape(level, q.above()).isEmpty()
                && level.getBlockState(q.below()).isFaceSturdy(level, q.below(), Direction.UP)
                && level.getFluidState(q).isEmpty()
                && level.getFluidState(q.below()).isEmpty()
                && !level.getBlockState(q.below()).is(net.minecraft.world.level.block.Blocks.MAGMA_BLOCK);
    }

    public static boolean softPaws(ServerPlayer p) {
        HaroldEntity h = get(p);
        if (h == null || h.isKnocked() || h.level() != p.level() || h.distanceTo(p) > 12) return false;
        return profile(p).has(Skills.SOFT_PAWS);
    }

    public static boolean tryAngelSave(ServerPlayer p) {
        HaroldEntity h = get(p);
        if (h == null || h.isKnocked() || h.level() != p.level() || h.distanceTo(p) > 24) return false;
        HaroldMemory.Profile pr = profile(p);
        if (!pr.has(Skills.ANGEL)) return false;
        long day = p.level().getDayTime() / 24000L;
        if (pr.lastAngelDay == day) return false;
        pr.lastAngelDay = day;
        HaroldMemory.get(p.server).setDirty();
        h.brain.sacrificeForOwner();
        return true;
    }

    public static Collection<HaroldEntity> all() {
        return ACTIVE.values();
    }

    public static HaroldEntity byEntity(Entity e) {
        return e instanceof HaroldEntity h ? h : null;
    }
}
