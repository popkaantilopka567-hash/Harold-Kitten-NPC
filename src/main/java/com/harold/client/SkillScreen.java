package com.harold.client;

import com.harold.HaroldMod;
import com.harold.brain.Skills;
import com.harold.net.SkillActionPayload;
import com.harold.net.SkillSyncPayload;
import com.mojang.math.Axis;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;

import java.util.*;

/**
 * Дерево навыков Гарольда в стиле Ore UI (дизайн-система нового интерфейса Minecraft):
 * тёмные панели с объёмными краями, строки-карточки, цветные теги веток, ромбы-индикаторы,
 * зелёная Hero-кнопка и серая Secondary-кнопка с состояниями normal / hover / pressed / disabled,
 * белая рамка фокуса, синяя подсказка.
 */
public class SkillScreen extends Screen {
    private static final ResourceLocation HEAD = HaroldMod.id("textures/gui/harold_head.png");

    // ---- палитра Ore UI ----
    private static final int OUTLINE = 0xFF1E1E1F;
    private static final int PANEL = 0xFF313233;
    private static final int PANEL_HI = 0xFF3C3D3E;
    private static final int ROW = 0xFF48494A;
    private static final int ROW_HOVER = 0xFF58595B;
    private static final int ROW_HI = 0xFF5A5B5C;
    private static final int ROW_SH = 0xFF333435;
    private static final int GREEN = 0xFF3C8527, GREEN_HOVER = 0xFF52A535, GREEN_PRESS = 0xFF2A641C;
    private static final int GREEN_HI = 0xFF6CC349, GREEN_SH = 0xFF1D4D13;
    private static final int GRAY = 0xFFD0D1D4, GRAY_HOVER = 0xFFF4F6F9, GRAY_PRESS = 0xFFB1B2B5;
    private static final int GRAY_HI = 0xFFFFFFFF, GRAY_SH = 0xFF58585A;
    private static final int TEXT_DARK = 0xFF1E1E1F, TEXT_MUTED = 0xFF9A9B9C;
    private static final int TOOLTIP_BLUE = 0xFF2E6BE5;
    /** Цвет тега ветки: Боец — Warning, Следопыт — Primary, Друг — Notice, Мастер — Informative. */
    private static final int[] TAG = {0xFFFF8080, 0xFF6CC349, 0xFFFFE866, 0xFF8CB3FF};

    // последние данные с сервера
    public static int level, xp, need = 30, points;
    public static final Set<String> unlocked = new HashSet<>();

    private static final int COLS = 4, ROWS = 5;
    private static final int NODE_W = 112, NODE_H = 24, COL_GAP = 6, ROW_GAP = 5, PAD = 10;
    private static final int HEADER_H = 52, TAGS_H = 16, DETAIL_H = 58;

    private long openedAt;
    private Skills.Skill selected;
    private boolean pressingHero, pressingClose;
    private long unlockFlashAt = -10000;
    private String unlockFlashId;

    public SkillScreen() {
        super(Component.literal("Навыки Гарольда"));
    }

    public static void onSync(SkillSyncPayload p) {
        level = p.level();
        xp = p.xp();
        need = p.need();
        points = p.points();
        unlocked.clear();
        if (!p.unlocked().isEmpty()) unlocked.addAll(Arrays.asList(p.unlocked().split(",")));
        Minecraft mc = Minecraft.getInstance();
        if (p.open() && !(mc.screen instanceof SkillScreen)) mc.setScreen(new SkillScreen());
    }

    @Override
    protected void init() {
        openedAt = Util.getMillis();
        if (selected == null) selected = Skills.ALL.get(0);
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    // ---------------------------------------------------------------- геометрия
    private int panelW() {
        return PAD * 2 + COLS * NODE_W + (COLS - 1) * COL_GAP;
    }

    private int panelH() {
        return HEADER_H + TAGS_H + 4 + ROWS * NODE_H + (ROWS - 1) * ROW_GAP + 8 + DETAIL_H + PAD;
    }

    private float scale() {
        return Math.min(1f, Math.min((width - 8) / (float) panelW(), (height - 8) / (float) panelH()));
    }

    private int px() {
        return (width - panelW()) / 2;
    }

    private int py() {
        return (height - panelH()) / 2;
    }

    private int nodeX(int b) {
        return px() + PAD + b * (NODE_W + COL_GAP);
    }

    private int nodeY(int tier) {
        return py() + HEADER_H + TAGS_H + 4 + tier * (NODE_H + ROW_GAP);
    }

    private int detailY() {
        return nodeY(ROWS) - ROW_GAP + 8;
    }

    private int[] heroRect() {
        int w = 128, h = 22;
        return new int[]{px() + panelW() - PAD - w - 6, detailY() + DETAIL_H - h - 8, w, h};
    }

    private int[] closeRect() {
        int w = 22, h = 18;
        return new int[]{px() + panelW() - PAD - w, py() + 10, w, h};
    }

    private double[] toLocal(double mx, double my) {
        float sc = scale();
        return new double[]{(mx - width / 2f) / sc + width / 2f, (my - height / 2f) / sc + height / 2f};
    }

    private static boolean in(double mx, double my, int x, int y, int w, int h) {
        return mx >= x && mx < x + w && my >= y && my < y + h;
    }

    private boolean available(Skills.Skill s) {
        if (unlocked.contains(s.id()) || points < s.cost()) return false;
        return prereqOk(s);
    }

    private boolean prereqOk(Skills.Skill s) {
        for (Skills.Skill o : Skills.ALL) {
            if (o.branch() == s.branch() && o.tier() == s.tier() - 1 && !unlocked.contains(o.id())) return false;
        }
        return true;
    }

    // ---------------------------------------------------------------- отрисовка
    @Override
    public void render(GuiGraphics g, int rawX, int rawY, float partial) {
        super.render(g, rawX, rawY, partial);
        double[] m = toLocal(rawX, rawY);
        double mx = m[0], my = m[1];
        long now = Util.getMillis();
        float t = Mth.clamp((now - openedAt) / 240f, 0f, 1f);
        float ease = 1 - (1 - t) * (1 - t) * (1 - t);

        float sc = scale();
        g.pose().pushPose();
        g.pose().translate(width / 2f, height / 2f + (1 - ease) * 16f, 0);
        g.pose().scale(sc, sc, 1f);
        g.pose().translate(-width / 2f, -height / 2f, 0);

        int px = px(), py = py(), pw = panelW(), ph = panelH();

        // ---- главная панель ----
        bevelBox(g, px, py, pw, ph, PANEL, PANEL_HI, OUTLINE);

        // ---- шапка ----
        bevelBox(g, px + PAD, py + 8, 36, 36, ROW, ROW_HI, ROW_SH);
        g.blit(HEAD, px + PAD + 4, py + 12, 28, 28, 0f, 0f, 32, 32, 32, 32);
        g.pose().pushPose();
        g.pose().translate(px + PAD + 44, py + 10, 0);
        g.pose().scale(2f, 2f, 1f);
        g.drawString(font, "НАВЫКИ", 0, 0, 0xFFFFFFFF, true);
        g.pose().popPose();
        int tagX = px + PAD + 44 + font.width("НАВЫКИ") * 2 + 8;
        tagX += tag(g, tagX, py + 12, "Уровень " + level, 0xFF8CB3FF) + 4;
        tag(g, tagX, py + 12, "Очки: " + points, points > 0 ? 0xFFFFE866 : 0xFFB1B2B5);

        // кнопка закрытия (Secondary, маленькая)
        int[] cr = closeRect();
        boolean closeHover = in(mx, my, cr[0], cr[1], cr[2], cr[3]);
        secondaryButton(g, cr[0], cr[1], cr[2], cr[3], "x", closeHover, pressingClose && closeHover, false);

        // опыт — слайдер Ore UI: зелёная дорожка, серая дорожка, белый квадрат-ползунок
        int sx = px + PAD + 44, sy = py + 34, sw = pw - PAD * 2 - 44 - 4;
        float prog = need > 0 ? Mth.clamp(xp / (float) need, 0f, 1f) : 0f;
        int knob = sx + (int) ((sw - 8) * prog);
        g.fill(sx, sy + 3, sx + sw, sy + 7, OUTLINE);
        g.fill(sx + 1, sy + 4, sx + sw - 1, sy + 6, 0xFF8B8C8D);
        g.fill(sx + 1, sy + 4, knob + 4, sy + 6, GREEN_HOVER);
        g.fill(knob - 1, sy - 1, knob + 9, sy + 11, OUTLINE);
        g.fill(knob, sy, knob + 8, sy + 10, GRAY);
        g.fill(knob, sy + 8, knob + 8, sy + 10, GRAY_SH);
        String xpText = xp + " / " + need;
        g.drawString(font, xpText, sx + sw - font.width(xpText), sy - 9, TEXT_MUTED, false);

        // ---- теги веток ----
        for (int b = 0; b < COLS; b++) {
            int x = nodeX(b);
            String name = Skills.BRANCHES[b];
            int w = font.width(name) + 8;
            tag(g, x + (NODE_W - w) / 2, py + HEADER_H, name, TAG[b]);
        }

        // ---- карточки навыков ----
        Skills.Skill hovered = null;
        for (Skills.Skill s : Skills.ALL) {
            int x = nodeX(s.branch());
            int y = nodeY(s.tier());
            boolean un = unlocked.contains(s.id());
            boolean av = available(s);
            boolean hov = in(mx, my, x, y, NODE_W, NODE_H);
            if (hov) hovered = s;

            // связь с предыдущим навыком
            if (s.tier() > 0) {
                int lx = x + NODE_W / 2;
                boolean lit = unlocked.contains(s.id()) || (prereqOk(s) && un);
                g.fill(lx - 1, y - ROW_GAP, lx + 1, y, prereqOk(s) ? (un ? TAG[s.branch()] : 0xFF8B8C8D) : 0xFF3A3B3C);
            }

            int base = hov ? ROW_HOVER : ROW;
            if (un) base = mix(ROW, TAG[s.branch()], 0.22f);
            bevelBox(g, x, y, NODE_W, NODE_H, base, ROW_HI, ROW_SH);

            // вспышка при открытии
            if (s.id().equals(unlockFlashId) && now - unlockFlashAt < 600) {
                float f = 1f - (now - unlockFlashAt) / 600f;
                g.fill(x, y, x + NODE_W, y + NODE_H, ((int) (f * 140) << 24) | 0xFFFFFF);
            }

            int nameColor = un ? 0xFFFFFFFF : av ? 0xFFF0F0F0 : TEXT_MUTED;
            g.drawString(font, fit(s.name(), NODE_W - 26), x + 6, y + 4, nameColor, true);
            String sub = un ? "открыт" : s.cost() + " оч.";
            g.drawString(font, sub, x + 6, y + 14, un ? TAG[s.branch()] : 0xFF7A7B7C, false);

            // ромб-индикатор состояния
            diamond(g, x + NODE_W - 11, y + NODE_H / 2f, un, av, now);

            // рамка фокуса Ore UI (белая) — выбранный или под курсором
            if (s == selected || hov) focusRing(g, x, y, NODE_W, NODE_H, s == selected ? 0xFFFFFFFF : 0x99FFFFFF);
        }

        // ---- панель описания выбранного навыка ----
        int dx = px + PAD, dy = detailY(), dw = pw - PAD * 2;
        bevelBox(g, dx, dy, dw, DETAIL_H, ROW, ROW_HI, ROW_SH);
        int[] hr = heroRect();
        if (selected != null) {
            Skills.Skill s = selected;
            int tw = tag(g, dx + 6, dy + 6, Skills.BRANCHES[s.branch()], TAG[s.branch()]);
            g.drawString(font, s.name(), dx + 6 + tw + 6, dy + 8, 0xFFFFFFFF, true);
            List<FormattedCharSequence> desc = font.split(Component.literal(s.desc()), dw - hr[2] - 26);
            int ly = dy + 22;
            for (int i = 0; i < Math.min(3, desc.size()); i++) {
                g.drawString(font, desc.get(i), dx + 6, ly, 0xFFD0D1D4, false);
                ly += 10;
            }
            boolean un = unlocked.contains(s.id());
            boolean av = available(s);
            boolean heroHover = in(mx, my, hr[0], hr[1], hr[2], hr[3]);
            String label = un ? "ОТКРЫТ" : "ОТКРЫТЬ · " + s.cost();
            heroButton(g, hr[0], hr[1], hr[2], hr[3], label, heroHover && av, pressingHero && heroHover && av, !av);
            if (!un && !av) {
                String why = !prereqOk(s) ? "Сначала открой предыдущий навык" : "Не хватает очков";
                g.drawString(font, why, hr[0] + hr[2] - font.width(why), hr[1] - 11, 0xFFFF8080, false);
            }
        }

        g.drawCenteredString(font, "Опыт: открытия, бои, рыба, работа и прожитые дни. Новый уровень — очко навыка.",
                px + pw / 2, py + ph - 9, 0xFF6E6F70);

        g.pose().popPose();

        // ---- синяя подсказка Ore UI при наведении ----
        if (hovered != null && hovered != selected) {
            String txt = hovered.name() + (unlocked.contains(hovered.id()) ? " — открыт" : " — нажми, чтобы выбрать");
            int tw = font.width(txt) + 10;
            int tx = Math.min(rawX + 8, width - tw - 4);
            int ty = rawY - 18;
            g.pose().pushPose();
            g.pose().translate(0, 0, 400);
            g.fill(tx, ty, tx + tw, ty + 13, TOOLTIP_BLUE);
            g.fill(tx, ty + 13, tx + tw, ty + 14, 0xFF1F4BA8);
            g.fill(tx + 4, ty + 14, tx + 8, ty + 16, TOOLTIP_BLUE);   // хвостик
            g.drawString(font, txt, tx + 5, ty + 3, 0xFFFFFFFF, false);
            g.pose().popPose();
        }
    }

    // ---------------------------------------------------------------- элементы Ore UI
    /** Объёмный прямоугольник: тёмный контур, светлая кромка сверху, тень снизу. */
    private static void bevelBox(GuiGraphics g, int x, int y, int w, int h, int body, int hi, int shadow) {
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, OUTLINE);
        g.fill(x, y, x + w, y + h, body);
        g.fill(x, y, x + w, y + 1, hi);
        g.fill(x, y + h - 2, x + w, y + h, shadow);
    }

    private static void focusRing(GuiGraphics g, int x, int y, int w, int h, int color) {
        int o = 3;
        g.fill(x - o, y - o, x + w + o, y - o + 1, color);
        g.fill(x - o, y + h + o - 1, x + w + o, y + h + o, color);
        g.fill(x - o, y - o, x - o + 1, y + h + o, color);
        g.fill(x + w + o - 1, y - o, x + w + o, y + h + o, color);
    }

    /** Цветной тег с тёмным текстом. Возвращает ширину. */
    private int tag(GuiGraphics g, int x, int y, String text, int color) {
        int w = font.width(text) + 8;
        g.fill(x, y, x + w, y + 12, color);
        g.drawString(font, text, x + 4, y + 2, TEXT_DARK, false);
        return w;
    }

    /** Hero-кнопка: зелёная, со светлой кромкой и тёмной "толщиной" снизу; нажатая проседает. */
    private void heroButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean hover, boolean pressed, boolean disabled) {
        int depth = pressed ? 1 : 3;
        int off = pressed ? 2 : 0;
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, OUTLINE);
        if (disabled) {
            g.fill(x, y, x + w, y + h, GRAY);
            g.fill(x, y + h - 3, x + w, y + h, GRAY_PRESS);
            g.drawCenteredString(font, label, x + w / 2, y + (h - 3 - 8) / 2, 0xFF58585A);
            return;
        }
        int body = pressed ? GREEN_PRESS : hover ? GREEN_HOVER : GREEN;
        g.fill(x, y, x + w, y + h, GREEN_SH);
        g.fill(x, y + off, x + w, y + h - depth + off - (pressed ? 0 : 0), body);
        g.fill(x, y + off, x + w, y + off + 1, GREEN_HI);
        g.fill(x, y + off, x + 1, y + h - depth + off, GREEN_HI);
        g.fill(x + w - 1, y + off, x + w, y + h - depth + off, GREEN_HI);
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + off + (h - depth - 8) / 2, 0xFFFFFFFF, true);
    }

    /** Secondary-кнопка: светло-серая с тёмным текстом. */
    private void secondaryButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean hover, boolean pressed, boolean disabled) {
        int depth = pressed ? 1 : 3;
        int off = pressed ? 2 : 0;
        g.fill(x - 1, y - 1, x + w + 1, y + h + 1, OUTLINE);
        int body = disabled ? GRAY : pressed ? GRAY_PRESS : hover ? GRAY_HOVER : GRAY;
        g.fill(x, y, x + w, y + h, GRAY_SH);
        g.fill(x, y + off, x + w, y + h - depth + off, body);
        g.fill(x, y + off, x + w, y + off + 1, GRAY_HI);
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + off + (h - depth - 8) / 2, disabled ? 0xFF8B8C8D : TEXT_DARK, false);
    }

    /** Ромб-индикатор: зелёный — открыт, мигающая белая рамка — доступен, серый — закрыт. */
    private static void diamond(GuiGraphics g, float cx, float cy, boolean on, boolean available, long now) {
        g.pose().pushPose();
        g.pose().translate(cx, cy, 0);
        g.pose().mulPose(Axis.ZP.rotationDegrees(45f));
        if (available) {
            float pulse = 0.5f + 0.5f * Mth.sin(now / 200f);
            int a = 120 + (int) (pulse * 135);
            g.fill(-6, -6, 6, 6, (a << 24) | 0xFFFFFF);
        }
        g.fill(-5, -5, 5, 5, OUTLINE);
        g.fill(-4, -4, 4, 4, on ? 0xFF3C8527 : 0xFF6E6F70);
        if (on) g.fill(-2, -2, 2, 2, 0xFFFFFFFF);
        else g.fill(-4, -4, 4, -3, 0xFF8B8C8D);
        g.pose().popPose();
    }

    private String fit(String s, int maxW) {
        if (font.width(s) <= maxW) return s;
        while (s.length() > 1 && font.width(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private static int mix(int a, int b, float f) {
        int ar = (a >> 16) & 255, ag = (a >> 8) & 255, ab = a & 255;
        int br = (b >> 16) & 255, bg = (b >> 8) & 255, bb = b & 255;
        int r = (int) (ar + (br - ar) * f), gg = (int) (ag + (bg - ag) * f), bl = (int) (ab + (bb - ab) * f);
        return 0xFF000000 | (r << 16) | (gg << 8) | bl;
    }

    // ---------------------------------------------------------------- ввод
    @Override
    public boolean mouseClicked(double rawX, double rawY, int button) {
        double[] m = toLocal(rawX, rawY);
        double mx = m[0], my = m[1];
        if (button == 0) {
            int[] hr = heroRect();
            if (selected != null && in(mx, my, hr[0], hr[1], hr[2], hr[3]) && available(selected)) {
                pressingHero = true;
                return true;
            }
            int[] cr = closeRect();
            if (in(mx, my, cr[0], cr[1], cr[2], cr[3])) {
                pressingClose = true;
                return true;
            }
            for (Skills.Skill s : Skills.ALL) {
                if (in(mx, my, nodeX(s.branch()), nodeY(s.tier()), NODE_W, NODE_H)) {
                    if (selected != s) {
                        selected = s;
                        click(1.0f);
                    } else if (available(s)) {
                        unlock(s); // двойной клик по доступному — сразу открыть
                    }
                    return true;
                }
            }
        }
        return super.mouseClicked(rawX, rawY, button);
    }

    @Override
    public boolean mouseReleased(double rawX, double rawY, int button) {
        double[] m = toLocal(rawX, rawY);
        double mx = m[0], my = m[1];
        if (pressingHero) {
            pressingHero = false;
            int[] hr = heroRect();
            if (selected != null && in(mx, my, hr[0], hr[1], hr[2], hr[3]) && available(selected)) unlock(selected);
            return true;
        }
        if (pressingClose) {
            pressingClose = false;
            int[] cr = closeRect();
            if (in(mx, my, cr[0], cr[1], cr[2], cr[3])) {
                click(1.0f);
                onClose();
            }
            return true;
        }
        return super.mouseReleased(rawX, rawY, button);
    }

    private void unlock(Skills.Skill s) {
        ClientPlayNetworking.send(new SkillActionPayload("unlock:" + s.id()));
        unlockFlashId = s.id();
        unlockFlashAt = Util.getMillis();
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.PLAYER_LEVELUP, 1.4f, 0.5f));
    }

    private void click(float pitch) {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, pitch));
    }
}
