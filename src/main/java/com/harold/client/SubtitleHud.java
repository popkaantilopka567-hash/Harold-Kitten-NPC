package com.harold.client;

import com.harold.HaroldMod;
import com.harold.net.SubtitlePayload;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.client.resources.sounds.SoundInstance;
import net.minecraft.network.chat.FormattedText;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundSource;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.Random;

/**
 * Субтитры Гарольда над хотбаром.
 * Появление: всплывает снизу с лёгким увеличением, голова "выпрыгивает".
 * Печать: текст набирается по буквам, голова покачивается, пока он "говорит".
 * Исчезновение: уплывает вверх и тает.
 */
public final class SubtitleHud {
    private static final ResourceLocation HEAD = HaroldMod.id("textures/gui/harold_head.png");
    private static final Random RNG = new Random();

    private static final long APPEAR = 240, EXIT = 300, TYPE_DELAY = 90;
    private static final float CPS = 36f;           // букв в секунду
    private static final int NAME_COLOR = 0xFFB45A;
    private static final int TEXT_COLOR = 0xF2F2F2;

    private static final Deque<Entry> QUEUE = new ArrayDeque<>();
    private static Entry current;

    private static final class Entry {
        final String text;
        final int sound;
        final int entityId;
        long start = -1;
        long forcedExitAt = -1;  // момент (от start), когда принудительно начать исчезать
        long exitDur = EXIT;
        List<String> lines;
        int width;

        Entry(String text, int sound, int entityId) {
            this.text = text;
            this.sound = sound;
            this.entityId = entityId;
        }

        long typingEnd() {
            return TYPE_DELAY + (long) (text.length() * 1000f / CPS);
        }

        long hold() {
            return Math.min(6500, 1700 + text.length() * 48L);
        }
    }

    private SubtitleHud() {}

    public static void clear() {
        QUEUE.clear();
        current = null;
    }

    public static void push(SubtitlePayload p) {
        if (p.text() == null || p.text().isEmpty()) {
            playSound(p.sound(), p.entityId());
            return;
        }
        Entry e = new Entry(p.text(), p.sound(), p.entityId());
        if (p.urgent()) {
            QUEUE.clear();
            if (current != null) {
                long t = Util.getMillis() - current.start;
                long exitStart = exitStart(current);
                if (t < exitStart) {
                    current.forcedExitAt = t;
                    current.exitDur = 140;
                }
            }
            QUEUE.addFirst(e);
        } else {
            while (QUEUE.size() >= 3) QUEUE.pollFirst();
            QUEUE.addLast(e);
        }
    }

    private static long exitStart(Entry e) {
        if (e.forcedExitAt >= 0) return e.forcedExitAt;
        long hold = e.hold();
        if (!QUEUE.isEmpty()) hold = Math.min(hold, 1100);
        return e.typingEnd() + hold;
    }

    // =====================================================================
    public static void render(GuiGraphics g) {
        Minecraft mc = Minecraft.getInstance();
        if (mc.player == null) return;
        long now = Util.getMillis();

        if (current == null) {
            current = QUEUE.pollFirst();
            if (current == null) return;
            current.start = now;
            playSound(current.sound, current.entityId);
        }
        Entry e = current;
        long t = now - e.start;
        long exitStart = exitStart(e);
        if (t >= exitStart + e.exitDur) {
            current = null;
            return;
        }
        if (mc.options.hideGui) return;

        Font font = mc.font;
        int sw = g.guiWidth();
        int sh = g.guiHeight();

        if (e.lines == null) layout(e, font, Math.min(250, sw - 90));

        // --- анимационные кривые ---
        float appear = easeOutCubic(clamp01(t / (float) APPEAR));
        float exit = t > exitStart ? easeInCubic(clamp01((t - exitStart) / (float) e.exitDur)) : 0f;
        float alpha = appear * (1f - exit);
        if (alpha <= 0.02f) return;
        float slide = (1f - appear) * 12f - exit * 10f;
        float scale = (0.9f + 0.1f * appear) * (1f - 0.04f * exit);

        int head = 20;
        int pad = 6;
        int gap = 6;
        int lineH = 10;
        String name = "Гарольд";
        int contentW = Math.max(e.width, font.width(name));
        int boxW = pad + head + gap + contentW + pad + 2;
        int contentH = 10 + 1 + e.lines.size() * lineH;
        int boxH = Math.max(head + 2, contentH) + pad * 2 - 2;
        int x = (sw - boxW) / 2;
        int y = sh - 76 - boxH;

        g.pose().pushPose();
        float cx = x + boxW / 2f;
        float cy = y + boxH / 2f;
        g.pose().translate(cx, cy + slide, 0);
        g.pose().scale(scale, scale, 1f);
        g.pose().translate(-cx, -cy, 0);

        // --- фон ---
        RenderSystem.enableBlend();
        int bg = argb(alpha * 0.74f, 14, 13, 18);
        int edge = argb(alpha * 0.35f, 255, 190, 120);
        roundedRect(g, x, y, boxW, boxH, bg);
        g.fill(x + 2, y, x + boxW - 2, y + 1, edge);                  // тонкий светлый кант сверху
        g.fill(x + 1, y + 4, x + 3, y + boxH - 4, argb(alpha, 255, 160, 70)); // акцентная полоска слева

        // --- голова ---
        boolean typing = t < e.typingEnd();
        float pop = easeOutBack(clamp01((t - 40) / 260f));
        float bob = typing ? -Math.abs(Mth.sin(t / 75f)) * 2f : 0f;
        float hx = x + pad + 2;
        float hy = y + (boxH - head) / 2f + bob;
        g.pose().pushPose();
        g.pose().translate(hx + head / 2f, hy + head / 2f, 0);
        float hs = 0.6f + 0.4f * pop;
        g.pose().scale(hs, hs, 1f);
        if (typing) g.pose().mulPose(com.mojang.math.Axis.ZP.rotationDegrees(Mth.sin(t / 110f) * 4f));
        g.pose().translate(-head / 2f, -head / 2f, 0);
        g.setColor(1f, 1f, 1f, alpha);
        g.blit(HEAD, 0, 0, head, head, 0f, 0f, 32, 32, 32, 32);
        g.setColor(1f, 1f, 1f, 1f);
        g.pose().popPose();

        // --- текст ---
        int ai = (int) (alpha * 255f);
        if (ai > 8) {
            int tx = x + pad + head + gap + 2;
            int ty = y + pad;
            if (contentH < head + 2) ty += (head + 2 - contentH) / 2;
            g.drawString(font, name, tx, ty, (ai << 24) | NAME_COLOR, true);
            int shown = typing ? Math.max(0, (int) ((t - TYPE_DELAY) * CPS / 1000f)) : Integer.MAX_VALUE;
            int ly = ty + 11;
            for (String line : e.lines) {
                if (shown <= 0) break;
                String part = line.length() <= shown ? line : line.substring(0, shown);
                shown -= line.length();
                g.drawString(font, part, tx, ly, (ai << 24) | TEXT_COLOR, true);
                if (typing && shown < 0) {
                    // мигающий курсор в конце печатаемой строки
                    if ((t / 260) % 2 == 0) {
                        int cxp = tx + font.width(part) + 1;
                        g.fill(cxp, ly, cxp + 1, ly + 8, (ai << 24) | 0xFFB45A);
                    }
                }
                ly += lineH;
            }
        }
        g.pose().popPose();
        RenderSystem.disableBlend();
    }

    private static void layout(Entry e, Font font, int maxW) {
        List<String> out = new ArrayList<>();
        for (FormattedText ft : font.getSplitter().splitLines(e.text, maxW, Style.EMPTY)) {
            out.add(ft.getString());
        }
        if (out.isEmpty()) out.add(e.text);
        int w = 0;
        for (String s : out) w = Math.max(w, font.width(s));
        e.lines = out;
        e.width = w;
    }

    private static void roundedRect(GuiGraphics g, int x, int y, int w, int h, int color) {
        g.fill(x + 2, y, x + w - 2, y + h, color);
        g.fill(x + 1, y + 1, x + 2, y + h - 1, color);
        g.fill(x + w - 2, y + 1, x + w - 1, y + h - 1, color);
        g.fill(x, y + 2, x + 1, y + h - 2, color);
        g.fill(x + w - 1, y + 2, x + w, y + h - 2, color);
    }

    // =====================================================================
    private static void playSound(int kind, int entityId) {
        if (kind == 0) return;
        Minecraft mc = Minecraft.getInstance();
        SoundEvent ev = kind == 2 ? HaroldMod.ANGRY : HaroldMod.MEOW;
        float pitch = 0.8f + RNG.nextFloat() * 0.4f;   // скорость 0.8–1.2
        Entity ent = mc.level != null ? mc.level.getEntity(entityId) : null;
        if (ent != null && mc.player != null && ent.distanceTo(mc.player) < 10) {
            mc.getSoundManager().play(new SimpleSoundInstance(ev, SoundSource.NEUTRAL, 0.85f, pitch,
                    SoundInstance.createUnseededRandom(), ent.getX(), ent.getEyeY(), ent.getZ()));
        } else {
            mc.getSoundManager().play(SimpleSoundInstance.forUI(ev, pitch, 0.6f));
        }
    }

    private static int argb(float a, int r, int g, int b) {
        int ai = Mth.clamp((int) (a * 255f), 0, 255);
        return (ai << 24) | (r << 16) | (g << 8) | b;
    }

    private static float clamp01(float v) {
        return v < 0 ? 0 : v > 1 ? 1 : v;
    }

    private static float easeOutCubic(float x) {
        float a = 1 - x;
        return 1 - a * a * a;
    }

    private static float easeInCubic(float x) {
        return x * x * x;
    }

    private static float easeOutBack(float x) {
        float c1 = 1.70158f, c3 = c1 + 1;
        float a = x - 1;
        return 1 + c3 * a * a * a + c1 * a * a;
    }
}
