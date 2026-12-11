package com.harold.brain;

import com.harold.entity.HaroldEntity;
import com.mojang.datafixers.util.Pair;
import net.minecraft.core.BlockPos;
import net.minecraft.core.GlobalPos;
import net.minecraft.core.Holder;
import net.minecraft.core.HolderSet;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.structure.BuiltinStructures;
import net.minecraft.world.level.levelgen.structure.Structure;
import net.minecraft.world.phys.Vec3;

import java.util.HashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/** «Внутренний компас» и «Нюх на крепости»: показывает направление к дому, месту смерти и структурам. */
public final class Navigator {
    private static final Map<UUID, Long> SEEK_CD = new HashMap<>();

    private Navigator() {}

    /** what: "home" или "death". */
    public static void navigate(ServerPlayer p, HaroldEntity h, String what) {
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        if (!pr.has(Skills.NAVIGATOR)) {
            Talk.say(h, "nav.noskill", Talk.P.REPLY);
            return;
        }
        ResourceKey<Level> dim;
        BlockPos target;
        if (what.equals("death")) {
            Optional<GlobalPos> gp = p.getLastDeathLocation();
            if (gp.isEmpty()) {
                Talk.say(h, "nav.nodeath", Talk.P.REPLY);
                return;
            }
            dim = gp.get().dimension();
            target = gp.get().pos();
        } else {
            if (p.getRespawnPosition() != null) {
                dim = p.getRespawnDimension();
                target = p.getRespawnPosition();
            } else {
                dim = Level.OVERWORLD;
                target = p.server.overworld().getSharedSpawnPos();
                if (p.level().dimension() == Level.OVERWORLD) {
                    Talk.say(h, "nav.nohome", Talk.P.REPLY);
                }
            }
        }
        if (p.level().dimension() != dim) {
            Talk.say(h, "nav.other_dim", Talk.P.REPLY, "where", dimName(dim));
            return;
        }
        pointTo(p, h, target, what.equals("death") ? "nav.death" : "nav.home");
    }

    /** kind: "fortress", "bastion", "city", "stronghold" или null — выбрать по измерению. */
    public static void seek(ServerPlayer p, HaroldEntity h, String kind) {
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        if (!pr.has(Skills.SEEKER)) {
            Talk.say(h, "seek.noskill", Talk.P.REPLY);
            return;
        }
        long now = p.serverLevel().getGameTime();
        Long until = SEEK_CD.get(p.getUUID());
        if (until != null && now < until) {
            Talk.say(h, "seek.cooldown", Talk.P.REPLY);
            return;
        }
        ServerLevel level = p.serverLevel();
        ResourceKey<Structure> key;
        String name;
        if (level.dimension() == Level.NETHER) {
            boolean bastion = "bastion".equals(kind);
            key = bastion ? BuiltinStructures.BASTION_REMNANT : BuiltinStructures.FORTRESS;
            name = bastion ? "бастион" : "адская крепость";
        } else if (level.dimension() == Level.END) {
            key = BuiltinStructures.END_CITY;
            name = "город Энда";
        } else if (level.dimension() == Level.OVERWORLD) {
            key = BuiltinStructures.STRONGHOLD;
            name = "крепость с порталом в Энд";
        } else {
            Talk.say(h, "seek.none", Talk.P.REPLY);
            return;
        }
        SEEK_CD.put(p.getUUID(), now + 600);
        Optional<Holder.Reference<Structure>> holder = level.registryAccess().registryOrThrow(Registries.STRUCTURE).getHolder(key);
        if (holder.isEmpty()) {
            Talk.say(h, "seek.none", Talk.P.REPLY);
            return;
        }
        Pair<BlockPos, Holder<Structure>> found = level.getChunkSource().getGenerator()
                .findNearestMapStructure(level, HolderSet.direct(holder.get()), p.blockPosition(), 64, false);
        if (found == null) {
            Talk.say(h, "seek.none", Talk.P.REPLY, "what", name);
            return;
        }
        BlockPos at = found.getFirst();
        if (at.getY() == 0 && level.dimension() != Level.OVERWORLD) at = at.atY(p.getBlockY());
        pointTo(p, h, at, "seek.found", "what", name);
        Skills.addXp(h, pr, 3);
    }

    private static void pointTo(ServerPlayer p, HaroldEntity h, BlockPos target, String group, String... extra) {
        Vec3 from = p.position();
        double dx = target.getX() + 0.5 - from.x, dz = target.getZ() + 0.5 - from.z;
        int dist = (int) Math.sqrt(dx * dx + dz * dz);
        if (dist < 8) {
            Talk.say(h, "nav.here", Talk.P.REPLY);
            return;
        }
        float yaw = (float) (Mth.atan2(dz, dx) * Mth.RAD_TO_DEG) - 90f;
        float rel = Mth.wrapDegrees(yaw - p.getYRot());
        String side = Math.abs(rel) < 30 ? "прямо" : Math.abs(rel) > 150 ? "сзади" : rel > 0 ? "направо" : "налево";
        String[] args = new String[6 + extra.length];
        args[0] = "dir"; args[1] = compass(yaw);
        args[2] = "side"; args[3] = side;
        args[4] = "n"; args[5] = String.valueOf(dist);
        System.arraycopy(extra, 0, args, 6, extra.length);
        Talk.say(h, group, Talk.P.REPLY, args);
        h.brain.request(HaroldBrain.Act.WATCH_POS, 80, target.atY(h.getBlockY()), null);
        // дорожка из искр, видна только хозяину
        Vec3 dir = new Vec3(dx, 0, dz).normalize();
        for (int k = 0; k < 4; k++) {
            HaroldManager.schedule(k * 20, () -> {
                if (p.isRemoved()) return;
                ServerLevel level = p.serverLevel();
                for (int i = 2; i <= 16; i++) {
                    Vec3 q = p.position().add(dir.scale(i * 1.2)).add(0, 0.6 + Math.sin(i * 0.6) * 0.15, 0);
                    level.sendParticles(p, ParticleTypes.END_ROD, true, q.x, q.y, q.z, 1, 0.02, 0.02, 0.02, 0);
                }
            });
        }
        p.serverLevel().playSound(null, h.blockPosition(), SoundEvents.AMETHYST_BLOCK_CHIME, SoundSource.NEUTRAL, 0.8f, 1.4f);
    }

    /** Направление по сторонам света (yaw Майнкрафта: 0 — юг, 90 — запад). */
    private static String compass(float yaw) {
        String[] names = {"на юг", "на юго-запад", "на запад", "на северо-запад", "на север", "на северо-восток", "на восток", "на юго-восток"};
        int i = Math.floorMod(Math.round(Mth.wrapDegrees(yaw) / 45f), 8);
        return names[i];
    }

    private static String dimName(ResourceKey<Level> dim) {
        if (dim == Level.NETHER) return "в Аду";
        if (dim == Level.END) return "в Энде";
        if (dim == Level.OVERWORLD) return "в обычном мире";
        return "в другом измерении";
    }
}
