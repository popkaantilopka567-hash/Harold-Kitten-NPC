package com.harold.brain;

import com.harold.entity.HaroldEntity;
import com.harold.net.SubtitlePayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;

import java.util.HashMap;
import java.util.Map;
import java.util.Random;

/**
 * Всё, что Гарольд говорит, проходит здесь.
 * Приоритеты не дают ему тараторить: фоновые мысли — редко, события — когда он не занят,
 * ответы в чат — всегда (встают в очередь), срочное (удар, опасность) — перебивает.
 */
public final class Talk {
    public enum P { AMBIENT, EVENT, REPLY, URGENT }

    public static final int SOUND_NONE = 0, SOUND_MEOW = 1, SOUND_ANGRY = 2;
    private static final Random RNG = new Random();

    private Talk() {}

    public static boolean say(HaroldEntity h, String group, P prio, String... kv) {
        return say(h, group, prio, false, kv);
    }

    public static boolean sayAngry(HaroldEntity h, String group, P prio, String... kv) {
        return say(h, group, prio, true, kv);
    }

    public static boolean say(HaroldEntity h, String group, P prio, boolean angry, String... kv) {
        if (h == null || h.isRemoved() || !(h.level() instanceof ServerLevel level)) return false;
        HaroldBrain b = h.brain;
        long now = level.getGameTime();

        switch (prio) {
            case AMBIENT -> {
                if (now < b.nextAmbient || now < b.busyUntil + 60) return false;
            }
            case EVENT -> {
                if (now < b.busyUntil - 5) return false;
            }
            default -> {}
        }

        String chosen = chooseGroup(h, group);
        String raw = Lines.pick(chosen);
        if (raw == null) return false;

        Map<String, String> vars = new HashMap<>();
        ServerPlayer owner = h.getOwnerPlayer();
        vars.put("name", owner != null ? owner.getGameProfile().getName() : "человек");
        for (int i = 0; i + 1 < kv.length; i += 2) vars.put(kv[i], kv[i + 1]);
        String text = Lines.format(raw, vars);
        // иногда — живые междометия в начале или конце, чтобы одна и та же мысль звучала по-разному
        if ((prio == P.AMBIENT || prio == P.EVENT) && !text.isEmpty() && Character.isLowerCase(text.charAt(0))) {
            float r = RNG.nextFloat();
            if (r < 0.12f) {
                String pre = Lines.pick("mod.pre");
                if (pre != null) text = pre + " " + text;
            } else if (r < 0.20f && !text.endsWith("?") && !text.endsWith("!")) {
                String post = Lines.pick("mod.post");
                if (post != null) text = text + " " + post;
            }
        }

        send(h, level, text, angry ? SOUND_ANGRY : SOUND_MEOW, prio == P.URGENT);

        long dur = 30 + text.length() / 2 + 40 + text.length();
        b.busyUntil = Math.max(b.busyUntil, now) + dur;
        if (prio == P.AMBIENT) {
            b.nextAmbient = now + 900 + RNG.nextInt(1300);
        } else {
            b.nextAmbient = Math.max(b.nextAmbient, now + 300);
        }
        return true;
    }

    /** Только звук без текста. */
    public static void soundOnly(HaroldEntity h, boolean angry) {
        if (h.level() instanceof ServerLevel level) send(h, level, "", angry ? SOUND_ANGRY : SOUND_MEOW, false);
    }

    /** Выбор варианта группы под настроение: .grumpy / .warm, если такие есть. */
    private static String chooseGroup(HaroldEntity h, String group) {
        HaroldBrain b = h.brain;
        int aff = b.affection();
        String variant = null;
        if (b.mood.isBad() || aff <= -30) variant = "grumpy";
        else if (aff >= 55 || b.mood == Mood.HAPPY) variant = "warm";
        if (variant != null && RNG.nextFloat() < 0.6f && Lines.has(group + "." + variant)) {
            return group + "." + variant;
        }
        return group;
    }

    private static void send(HaroldEntity h, ServerLevel level, String text, int sound, boolean urgent) {
        SubtitlePayload payload = new SubtitlePayload(text, sound, urgent, h.getId());
        for (ServerPlayer sp : level.players()) {
            boolean isOwner = sp.getUUID().equals(h.getOwnerId());
            if (isOwner || sp.distanceToSqr(h) < 32 * 32) {
                ServerPlayNetworking.send(sp, payload);
            }
        }
    }
}
