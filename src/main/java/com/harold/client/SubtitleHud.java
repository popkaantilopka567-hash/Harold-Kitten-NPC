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
        if (e.lines == null) layout(e, font, Math.min(240, sw - 80));

        // --- кривые: всплытие снизу, уход вверх с растворением ---
        float appear = easeOutCubic(clamp01(t / (float) APPEAR));
        float exit = t > exitStart ? easeInCubic(clamp01((t - exitStart) / (float) e.exitDur)) : 0f;
        float alpha = appear * (1f - exit);
        if (alpha <= 0.02f) return;
        float slide = (1f - appear) * 10f - exit * 8f;

        int head = 16, pad = 5, gap = 5, lineH = 10;
        int boxW = pad + head + gap + e.width + pad;
        int textH = e.lines.size() * lineH - 1;
        int boxH = Math.max(head, textH) + pad * 2;
        int x = (sw - boxW) / 2;
        int y = sh - 74 - boxH;

        g.pose().pushPose();
        g.pose().translate(0, slide, 0);
        RenderSystem.enableBlend();

        // просто тёмный полупрозрачный прямоугольник
        g.fill(x, y, x + boxW, y + boxH, argb(alpha * 0.62f, 0, 0, 0));

        // --- голова: выпрыгивает при появлении и подпрыгивает, пока он говорит ---
        boolean typing = t < e.typingEnd();
        float pop = easeOutBack(clamp01((t - 30) / 280f));
        float hop = 0f;
        if (typing) {
            float ph = (t % 300) / 300f;           // один прыжок на ~0.3 c
            hop = -4f * (float) Math.sin(ph * Math.PI);
        } else if (t - e.typingEnd() < 300) {
            float ph = (t - e.typingEnd()) / 300f; // последний маленький прыжок
            hop = -2f * (float) Math.sin(ph * Math.PI);
        }
        float hx = x + pad + head / 2f;
        float hy = y + boxH / 2f + hop;
        g.pose().pushPose();
        g.pose().translate(hx, hy, 0);
        float hs = 0.5f + 0.5f * pop;
        g.pose().scale(hs, hs, 1f);
        g.pose().translate(-head / 2f, -head / 2f, 0);
        g.setColor(1f, 1f, 1f, alpha);
        g.blit(HEAD, 0, 0, head, head, 0f, 0f, 32, 32, 32, 32);
        g.setColor(1f, 1f, 1f, 1f);
        g.pose().popPose();

        // --- текст: печатается по буквам, каждая новая буква "проявляется" ---
        int ai = (int) (alpha * 255f);
        if (ai > 8) {
            int tx = x + pad + head + gap;
            int ty = y + (boxH - textH) / 2;
            float shownF = typing ? Math.max(0f, (t - TYPE_DELAY) * CPS / 1000f) : Float.MAX_VALUE;
            int ly = ty;
            int done = 0;
            for (String line : e.lines) {
                if (done >= shownF) break;
                int full = (int) Math.min(line.length(), shownF - done);
                String part = line.substring(0, full);
                g.drawString(font, part, tx, ly, (ai << 24) | TEXT_COLOR, true);
                // следующая буква появляется плавно и чуть снизу
                if (typing && full < line.length() && shownF - done - full > 0) {
                    float frac = (float) (shownF - done - full);
                    int ca = (int) (ai * frac);
                    if (ca > 8) {
                        String ch = String.valueOf(line.charAt(full));
                        g.drawString(font, ch, tx + font.width(part), ly + Math.round((1f - frac) * 3f), (ca << 24) | TEXT_COLOR, true);
                    }
                }
                done += line.length();
                ly += lineH;
            }
        }
        RenderSystem.disableBlend();
        g.pose().popPose();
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

    private static void unusedRoundedRect(GuiGraphics g, int x, int y, int w, int h, int color) {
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
