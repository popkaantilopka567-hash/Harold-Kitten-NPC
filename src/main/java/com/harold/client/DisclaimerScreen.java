package com.harold.client;

import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.ConfirmLinkScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

import java.util.ArrayList;
import java.util.List;

/**
 * Дисклеймер при запуске игры: чёрный фон, проявление из темноты (затемнение/осветление),
 * мягкое "дышащее" свечение по центру, через 5 секунд — кнопка "Я понял лол".
 * Ссылки кликабельны (с обычным окном подтверждения Minecraft).
 */
public class DisclaimerScreen extends Screen {
    private static final String LINK_MAIN = "https://t.me/DorogaDoNila";
    private static final String LINK_BORYA = "https://t.me/mcfriend_borya";
    private static final long BUTTON_DELAY = 5000, FADE_IN = 1400, FADE_OUT = 700;

    private final Screen next;
    private long openedAt = -1, closingAt = -1;
    private boolean pressing;
    private final List<int[]> linkBoxes = new ArrayList<>(); // x, y, w, h, index
    private int bx, by, bw, bh;

    public DisclaimerScreen(Screen next) {
        super(Component.literal("Дисклеймер"));
        this.next = next;
    }

    @Override
    protected void init() {
        if (openedAt < 0) openedAt = Util.getMillis();
    }

    @Override
    public boolean shouldCloseOnEsc() {
        return false;
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private boolean buttonVisible() {
        return Util.getMillis() - openedAt >= BUTTON_DELAY;
    }

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float partial) {
        g.fill(0, 0, width, height, 0xFF000000);
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        renderBackground(g, mx, my, partial);
        long now = Util.getMillis();
        long t = now - openedAt;

        // проявление из темноты и уход в темноту при закрытии
        float in = easeOut(Mth.clamp(t / (float) FADE_IN, 0f, 1f));
        float out = closingAt < 0 ? 1f : 1f - Mth.clamp((now - closingAt) / (float) FADE_OUT, 0f, 1f);
        float alpha = in * out;
        if (closingAt >= 0 && now - closingAt >= FADE_OUT) {
            Minecraft.getInstance().setScreen(next);
            return;
        }

        // осветление: мягкое свечение по центру, которое "дышит"
        float breathe = 0.6f + 0.4f * Mth.sin(t / 900f);
        int cx = width / 2, cy = height / 2;
        for (int i = 14; i >= 1; i--) {
            int rw = (int) (width * 0.06f * i), rh = (int) (height * 0.05f * i);
            int a = (int) (alpha * breathe * 5f * (15 - i) / 14f);
            if (a > 0) g.fill(cx - rw, cy - rh, cx + rw, cy + rh, (a << 24) | 0x5A1010);
        }
        // вспышка-осветление в момент появления
        if (t < 900) {
            int a = (int) ((1f - t / 900f) * 60 * out);
            if (a > 0) g.fill(0, 0, width, height, (a << 24) | 0xFFFFFF);
        }

        int ai = (int) (alpha * 255);
        if (ai < 6) return;

        // заголовок
        float slide = (1f - in) * 10f;
        g.pose().pushPose();
        g.pose().translate(cx, height * 0.18f + slide, 0);
        g.pose().scale(3f, 3f, 1f);
        String title = "ДИСКЛЕЙМЕР";
        g.drawString(font, title, -font.width(title) / 2, 0, (ai << 24) | 0xFF3B3B, true);
        g.pose().popPose();

        // текст
        int maxW = Math.min(360, width - 40);
        int y = (int) (height * 0.18f + 40 + slide);
        String body = "Мод был не сделан мною (kykymberz) скрипты писал Claude, а я лишь делал правки и свои текстуры. "
                + "Гарольд вдохновлён модом на кота Боря (Создатель: Роберт До Нила).";
        for (FormattedCharSequence line : font.split(Component.literal(body), maxW)) {
            g.drawString(font, line, cx - font.width(line) / 2, y, (ai << 24) | 0xFFFFFF, true);
            y += 11;
        }
        y += 8;
        String links = "Ссылки на тгк создателя:";
        g.drawString(font, links, cx - font.width(links) / 2, y, (ai << 24) | 0xFFFFFF, true);
        y += 14;
        linkBoxes.clear();
        y = drawLink(g, LINK_MAIN, " (основной)", cx, y, ai, mx, my, 0);
        y = drawLink(g, LINK_BORYA, " (с Борей)", cx, y, ai, mx, my, 1);

        // кнопка через 5 секунд (до этого — обратный отсчёт)
        bw = 140;
        bh = 22;
        bx = cx - bw / 2;
        by = Math.max(y + 18, (int) (height * 0.78f));
        if (!buttonVisible()) {
            int left = (int) Math.ceil((BUTTON_DELAY - t) / 1000f);
            String wait = "Подожди " + left + "...";
            int wa = (int) (ai * 0.5f);
            g.drawString(font, wait, cx - font.width(wait) / 2, by + 7, (wa << 24) | 0xFFFFFF, false);
        } else {
            float bt = easeOut(Mth.clamp((t - BUTTON_DELAY) / 400f, 0f, 1f));
            int ba = (int) (bt * alpha * 255);
            int off = (int) ((1f - bt) * 8);
            boolean hover = mx >= bx && mx < bx + bw && my >= by && my < by + bh;
            boolean pressed = pressing && hover;
            drawButton(g, bx, by + off, bw, bh, "Я понял лол", hover, pressed, ba);
        }
    }

    private int drawLink(GuiGraphics g, String url, String note, int cx, int y, int ai, int mx, int my, int index) {
        int w1 = font.width(url), w2 = font.width(note);
        int x = cx - (w1 + w2) / 2;
        boolean hover = mx >= x && mx < x + w1 && my >= y - 1 && my < y + 10;
        int color = hover ? 0x9FC3FF : 0x6EA8FF;
        g.drawString(font, url, x, y, (ai << 24) | color, true);
        g.fill(x, y + 9, x + w1, y + 10, (ai << 24) | color);
        g.drawString(font, note, x + w1, y, (ai << 24) | 0xFFFFFF, true);
        linkBoxes.add(new int[]{x, y - 1, w1, 11, index});
        return y + 13;
    }

    /** Кнопка в стиле Ore UI (зелёная Hero-кнопка). */
    private void drawButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean hover, boolean pressed, int a) {
        if (a < 6) return;
        int depth = pressed ? 1 : 3, off = pressed ? 2 : 0;
        int body = pressed ? 0x2A641C : hover ? 0x52A535 : 0x3C8527;
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, (a << 24) | 0x1E1E1F);
        g.fill(x, y, x + w, y + h, (a << 24) | 0x1D4D13);
        g.fill(x, y + off, x + w, y + h - depth + off, (a << 24) | body);
        g.fill(x, y + off, x + w, y + off + 1, (a << 24) | 0x6CC349);
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + off + (h - depth - 8) / 2, (a << 24) | 0xFFFFFF, true);
    }

    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0 || closingAt >= 0) return super.mouseClicked(mx, my, button);
        for (int[] b : linkBoxes) {
            if (mx >= b[0] && mx < b[0] + b[2] && my >= b[1] && my < b[1] + b[3]) {
                ConfirmLinkScreen.confirmLinkNow(this, b[4] == 0 ? LINK_MAIN : LINK_BORYA);
                return true;
            }
        }
        if (buttonVisible() && mx >= bx && mx < bx + bw && my >= by && my < by + bh) {
            pressing = true;
            return true;
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (pressing) {
            pressing = false;
            if (mx >= bx && mx < bx + bw && my >= by && my < by + bh) {
                Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f));
                closingAt = Util.getMillis();
            }
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    private static float easeOut(float x) {
        float a = 1 - x;
        return 1 - a * a * a;
    }
}
