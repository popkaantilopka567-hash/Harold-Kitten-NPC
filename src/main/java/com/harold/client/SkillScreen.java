package com.harold.client;

import com.harold.HaroldMod;
import com.harold.brain.Skills;
import com.harold.net.SkillActionPayload;
import com.harold.net.SkillSyncPayload;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.minecraft.Util;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.util.Mth;

import java.util.*;

/** Экран дерева навыков Гарольда (клавиша K). */
public class SkillScreen extends Screen {
    private static final ResourceLocation HEAD = HaroldMod.id("textures/gui/harold_head.png");

    // последние данные с сервера
    public static int level, xp, need = 30, points;
    public static final Set<String> unlocked = new HashSet<>();

    private static final int NODE_W = 104, NODE_H = 28, COL_GAP = 10, ROW_GAP = 12, COLS = 4, ROWS = 5;
    private long openedAt;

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
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private int panelW() {
        return COLS * NODE_W + (COLS - 1) * COL_GAP + 28;
    }

    private int panelH() {
        return 64 + ROWS * NODE_H + (ROWS - 1) * ROW_GAP + 24;
    }

    private int nodeX(int px, int branch) {
        return px + 14 + branch * (NODE_W + COL_GAP);
    }

    private int nodeY(int py, int tier) {
        return py + 64 + tier * (NODE_H + ROW_GAP);
    }

    private boolean available(Skills.Skill s) {
        if (unlocked.contains(s.id()) || points < s.cost()) return false;
        for (Skills.Skill o : Skills.ALL) {
            if (o.branch() == s.branch() && o.tier() == s.tier() - 1 && !unlocked.contains(o.id())) return false;
        }
        return true;
    }

    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        super.render(g, mx, my, partial);
        float t = Mth.clamp((Util.getMillis() - openedAt) / 220f, 0f, 1f);
        float ease = 1 - (1 - t) * (1 - t) * (1 - t);

        int pw = panelW(), ph = panelH();
        float sc = scale();
        g.pose().pushPose();
        g.pose().translate(width / 2f, height / 2f, 0);
        g.pose().scale(sc, sc, 1f);
        g.pose().translate(-width / 2f, -height / 2f, 0);
        mx = (int) ((mx - width / 2f) / sc + width / 2f);
        my = (int) ((my - height / 2f) / sc + height / 2f);
        int px = (width - pw) / 2;
        int py = (height - ph) / 2 + (int) ((1 - ease) * 14);

        // панель
        g.fill(px + 2, py, px + pw - 2, py + ph, 0xE0141218);
        g.fill(px, py + 2, px + 2, py + ph - 2, 0xE0141218);
        g.fill(px + pw - 2, py + 2, px + pw, py + ph - 2, 0xE0141218);
        g.fill(px + 2, py, px + pw - 2, py + 1, 0x66FFBE78);

        // шапка: голова, уровень, опыт, очки
        g.blit(HEAD, px + 12, py + 10, 26, 26, 0f, 0f, 32, 32, 32, 32);
        g.drawString(font, "Гарольд", px + 46, py + 11, 0xFFB45A, true);
        g.drawString(font, "Уровень " + level, px + 46, py + 23, 0xE6E6E6, true);
        String pts = "Очки навыков: " + points;
        g.drawString(font, pts, px + pw - 14 - font.width(pts), py + 11, points > 0 ? 0xFFE27A : 0x9A9A9A, true);
        int barX = px + 46, barY = py + 37, barW = pw - 60;
        g.fill(barX, barY, barX + barW, barY + 5, 0xFF2A2730);
        int fill = need > 0 ? (int) (barW * Math.min(1f, xp / (float) need)) : 0;
        g.fill(barX, barY, barX + fill, barY + 5, 0xFFFF9F45);
        String xpText = xp + " / " + need + " опыта";
        g.drawString(font, xpText, barX + barW - font.width(xpText), barY + 8, 0x9A9A9A, false);

        // ветки
        Skills.Skill hovered = null;
        for (int b = 0; b < COLS; b++) {
            int x = nodeX(px, b);
            int color = Skills.BRANCH_COLORS[b];
            g.drawCenteredString(font, Skills.BRANCHES[b], x + NODE_W / 2, py + 52, color);
            for (Skills.Skill s : Skills.ALL) {
                if (s.branch() != b) continue;
                int y = nodeY(py, s.tier());
                // линия к следующему
                if (hasNext(s)) {
                    boolean lit = unlocked.contains(s.id());
                    g.fill(x + NODE_W / 2 - 1, y + NODE_H, x + NODE_W / 2 + 1, y + NODE_H + ROW_GAP, lit ? (0xFF000000 | color) : 0xFF3A3640);
                }
                boolean un = unlocked.contains(s.id());
                boolean av = available(s);
                boolean hov = mx >= x && mx < x + NODE_W && my >= y && my < y + NODE_H;
                if (hov) hovered = s;
                int bg = un ? (0xC0000000 | darken(color)) : 0xC0221F28;
                g.fill(x, y, x + NODE_W, y + NODE_H, bg);
                int border;
                if (un) border = 0xFF000000 | color;
                else if (av) {
                    float pulse = 0.55f + 0.45f * Mth.sin(Util.getMillis() / 220f);
                    border = ((int) (pulse * 255) << 24) | 0xFFE27A;
                } else border = 0xFF3A3640;
                if (hov) border = 0xFFFFFFFF;
                g.fill(x, y, x + NODE_W, y + 1, border);
                g.fill(x, y + NODE_H - 1, x + NODE_W, y + NODE_H, border);
                g.fill(x, y, x + 1, y + NODE_H, border);
                g.fill(x + NODE_W - 1, y, x + NODE_W, y + NODE_H, border);
                g.drawString(font, s.name(), x + 6, y + 6, un ? 0xFFFFFF : av ? 0xF0F0F0 : 0x8A8A8A, true);
                String sub = un ? "открыт" : "стоимость: " + s.cost();
                g.drawString(font, sub, x + 6, y + 17, un ? (color) : 0x7A7A7A, false);
            }
        }
        g.drawCenteredString(font, "Опыт: открытия, бои, рыба, прожитые дни. Уровень = очко навыка.", width / 2, py + ph - 14, 0x777777);

        g.pose().popPose();

        if (hovered != null) {
            final Skills.Skill hv = hovered;
            List<Component> tip = new ArrayList<>();
            tip.add(Component.literal(hv.name()).withStyle(st -> st.withColor(Skills.BRANCH_COLORS[hv.branch()])));
            for (String line : wrap(hovered.desc(), 34)) tip.add(Component.literal(line));
            if (unlocked.contains(hovered.id())) tip.add(Component.literal("✔ Открыт").withStyle(st -> st.withColor(0x7BD88F)));
            else if (available(hovered)) tip.add(Component.literal("Нажми, чтобы открыть (" + hovered.cost() + " оч.)").withStyle(st -> st.withColor(0xFFE27A)));
            else tip.add(Component.literal("Нужно: " + hovered.cost() + " оч. и предыдущий навык ветки").withStyle(st -> st.withColor(0x9A9A9A)));
            int rmx = (int) ((mx - width / 2f) * sc + width / 2f);
            int rmy = (int) ((my - height / 2f) * sc + height / 2f);
            g.renderComponentTooltip(font, tip, rmx, rmy);
        }
    }

    private float scale() {
        return Math.min(1f, Math.min((width - 8) / (float) panelW(), (height - 8) / (float) panelH()));
    }

    private static boolean hasNext(Skills.Skill s) {
        for (Skills.Skill o : Skills.ALL) if (o.branch() == s.branch() && o.tier() == s.tier() + 1) return true;
        return false;
    }

    private static int darken(int rgb) {
        int r = ((rgb >> 16) & 255) / 4, gg = ((rgb >> 8) & 255) / 4, b = (rgb & 255) / 4;
        return (r << 16) | (gg << 8) | b;
    }

    private static List<String> wrap(String text, int max) {
        List<String> out = new ArrayList<>();
        StringBuilder cur = new StringBuilder();
        for (String w : text.split(" ")) {
            if (cur.length() + w.length() + 1 > max && cur.length() > 0) {
                out.add(cur.toString());
                cur.setLength(0);
            }
            if (cur.length() > 0) cur.append(' ');
            cur.append(w);
        }
        if (cur.length() > 0) out.add(cur.toString());
        return out;
    }

    @Override
    public boolean mouseClicked(double rawX, double rawY, int button) {
        float sc = scale();
        double mx = (rawX - width / 2f) / sc + width / 2f;
        double my = (rawY - height / 2f) / sc + height / 2f;
        int px = (width - panelW()) / 2;
        int py = (height - panelH()) / 2;
        for (Skills.Skill s : Skills.ALL) {
            int x = nodeX(px, s.branch());
            int y = nodeY(py, s.tier());
            if (mx >= x && mx < x + NODE_W && my >= y && my < y + NODE_H && available(s)) {
                ClientPlayNetworking.send(new SkillActionPayload("unlock:" + s.id()));
                Minecraft.getInstance().getSoundManager().play(
                        net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(net.minecraft.sounds.SoundEvents.PLAYER_LEVELUP, 1.4f, 0.5f));
                return true;
            }
        }
        return super.mouseClicked(rawX, rawY, button);
    }
}
