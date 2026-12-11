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
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.Mth;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

import java.util.*;

/**
 * Дерево навыков в стиле Ore UI (по экранам "Create New World" / "Play" из Bedrock):
 * светлая шапка с заголовком и стрелкой назад, тёмная боковая панель с портретом и вкладками веток,
 * справа — навыки строками, как настройки. Кнопки повторяют референсы пиксель в пиксель:
 * контур, светлая кромка, тело, внутренняя светлая полоса и "толщина" снизу.
 */
public class SkillScreen extends Screen {
    private static final ResourceLocation HEAD = HaroldMod.id("textures/gui/harold_head.png");

    // ---- палитра Ore UI (снята с референсов) ----
    private static final int OUTLINE = 0xFF1E1E1F;
    private static final int PAGE = 0xFF1E1E1F;
    private static final int SIDEBAR = 0xFF313233, SIDEBAR_SEL = 0xFF48494A, SIDEBAR_LINE = 0xFF262627;
    private static final int CONTENT = 0xFF48494A, ROW_LINE = 0xFF313233, ROW_HOVER = 0xFF515254;
    private static final int HEADER = 0xFFE6E8EB, HEADER_LINE = 0xFFB1B2B5;
    private static final int TEXT = 0xFFFFFFFF, TEXT_SUB = 0xFFD0D1D4, TEXT_DARK = 0xFF1E1E1F, TEXT_MUTED = 0xFF8B8C8D;
    // зелёная кнопка (Play)
    private static final int G_HI = 0xFF639D52, G_BODY = 0xFF3C8527, G_BODY_HOVER = 0xFF52A535, G_BODY_PRESS = 0xFF2A641C,
            G_INNER = 0xFF4F913C, G_SHADOW = 0xFF1D4D13;
    // серая кнопка (Create from template)
    private static final int S_HI = 0xFFECEDEE, S_BODY = 0xFFD0D1D4, S_BODY_HOVER = 0xFFF4F6F9, S_BODY_PRESS = 0xFFB1B2B5,
            S_INNER = 0xFFE3E3E5, S_SHADOW = 0xFF58585A;
    private static final int TOOLTIP_BLUE = 0xFF2E6BE5;
    /** Цвет тега ветки: Боец — Warning, Следопыт — Primary, Друг — Notice, Мастер — Informative. */
    private static final int[] TAG = {0xFFFF8080, 0xFF6CC349, 0xFFFFE866, 0xFF8CB3FF, 0xFFD7A5FF};
    private static final ItemStack[] ICONS = {new ItemStack(Items.IRON_SWORD), new ItemStack(Items.SPYGLASS),
            new ItemStack(Items.COD), new ItemStack(Items.IRON_PICKAXE), new ItemStack(Items.ENDER_PEARL)};
    private static final String[] BRANCH_DESC = {"Сила, броня и смелость", "Скорость, чутьё и ловкие лапы",
            "Забота о тебе", "Работа: добыча, шахта, чары и ферма", "Ад и Энд: огонь, пиглины и бездна"};
    private static final String[] ROMAN = {"I", "II", "III", "IV", "V", "VI"};

    // последние данные с сервера
    public static int level, xp, need = 30, points;
    public static final Set<String> unlocked = new HashSet<>();

    private static int branch; // запоминается между открытиями
    private long openedAt;
    private double scroll;
    private int contentHeight;
    private String pressingSkill;
    private boolean pressingBack;
    private String flashId;
    private long flashAt = -10000;

    // геометрия (считается в render)
    private int headerH = 26, sideW, rowW, contentX, contentY, contentH;
    private final List<Object[]> buttons = new ArrayList<>(); // {skillId, x, y, w, h, enabled}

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

    @Override
    public void renderBackground(GuiGraphics g, int mx, int my, float partial) {
        g.fill(0, 0, width, height, PAGE);
    }

    private int tabTop, tabH = 26;

    private boolean levelOk(Skills.Skill s) {
        return !(s.branch() == 4 && s.tier() == 0 && level < Skills.ENDGAME_LEVEL);
    }

    private boolean prereqOk(Skills.Skill s) {
        if (!levelOk(s)) return false;
        for (Skills.Skill o : Skills.ALL) {
            if (o.branch() == s.branch() && o.tier() == s.tier() - 1 && !unlocked.contains(o.id())) return false;
        }
        return true;
    }

    private Skills.Skill prereq(Skills.Skill s) {
        for (Skills.Skill o : Skills.ALL) if (o.branch() == s.branch() && o.tier() == s.tier() - 1) return o;
        return null;
    }

    private List<Skills.Skill> branchSkills() {
        List<Skills.Skill> list = new ArrayList<>();
        for (Skills.Skill s : Skills.ALL) if (s.branch() == branch) list.add(s);
        list.sort(Comparator.comparingInt(Skills.Skill::tier));
        return list;
    }

    // =====================================================================
    @Override
    public void render(GuiGraphics g, int mx, int my, float partial) {
        renderBackground(g, mx, my, partial);
        long now = Util.getMillis();
        float appear = easeOut(Mth.clamp((now - openedAt) / 220f, 0f, 1f));
        buttons.clear();

        sideW = Mth.clamp((int) (width * 0.3f), 128, 180);
        contentX = sideW + 4;
        contentY = headerH + 6;
        contentH = height - contentY - 6;
        rowW = width - contentX - 10;

        // ---------------- шапка ----------------
        g.fill(0, 0, width, headerH, HEADER);
        g.fill(0, headerH, width, headerH + 2, HEADER_LINE);
        boolean backHover = mx < 26 && my < headerH;
        g.drawString(font, "<", 10, (headerH - 8) / 2, backHover ? 0xFF000000 : 0xFF3A3B3C, false);
        String title = "НАВЫКИ ГАРОЛЬДА";
        float ts = font.width(title) * 2 < width - 220 ? 2f : 1f;
        g.pose().pushPose();
        g.pose().translate(width / 2f - font.width(title) * ts / 2f, (headerH - 8 * ts) / 2f + 1, 0);
        g.pose().scale(ts, ts, 1f);
        g.drawString(font, title, 0, 0, TEXT_DARK, false);
        g.drawString(font, title, 1, 0, TEXT_DARK, false); // псевдо-жирный, как в Ore UI
        g.pose().popPose();
        // правый блок "Очки"
        String pts = "Очки: " + points;
        int ptsW = font.width(pts) + 24;
        g.fill(width - ptsW - 2, 0, width - ptsW, headerH, HEADER_LINE);
        g.drawString(font, pts, width - ptsW + 12, (headerH - 8) / 2, points > 0 ? 0xFF2A641C : 0xFF58585A, false);

        g.pose().pushPose();
        g.pose().translate(0, (1 - appear) * 10, 0);

        // ---------------- боковая панель ----------------
        int sx = 6, sy = headerH + 6, sh = height - sy - 6;
        g.fill(sx - 1, sy - 1, sideW + 1, sy + sh + 1, OUTLINE);
        g.fill(sx, sy, sideW, sy + sh, SIDEBAR);
        int inner = sideW - sx - 16;
        // портрет
        int px = sx + 8, py = sy + 8, ph = Math.min(64, inner / 2 + 14);
        g.fill(px - 2, py - 2, px + inner + 2, py + ph + 2, OUTLINE);
        g.fillGradient(px, py, px + inner, py + ph, 0xFF6E8FD8, 0xFF3C8527);
        int head = ph - 16;
        g.blit(HEAD, px + inner / 2 - head / 2, py + 8, head, head, 0f, 0f, 32, 32, 32, 32);
        // имя и уровень
        int ty = py + ph + 8;
        g.drawString(font, "Гарольд", px, ty, TEXT, true);
        String lv = "Ур. " + level;
        int lvW = font.width(lv) + 8;
        g.fill(px + inner - lvW, ty - 2, px + inner, ty + 10, TAG[3]);
        g.drawString(font, lv, px + inner - lvW + 4, ty, TEXT_DARK, false);
        // опыт — слайдер Ore UI
        int barY = ty + 16;
        float prog = need > 0 ? Mth.clamp(xp / (float) need, 0f, 1f) : 0f;
        int knob = px + (int) ((inner - 8) * prog);
        g.fill(px, barY + 3, px + inner, barY + 7, OUTLINE);
        g.fill(px + 1, barY + 4, px + inner - 1, barY + 6, 0xFF8B8C8D);
        g.fill(px + 1, barY + 4, knob + 4, barY + 6, G_BODY_HOVER);
        g.fill(knob - 1, barY - 1, knob + 9, barY + 11, OUTLINE);
        g.fill(knob, barY, knob + 8, barY + 10, S_BODY);
        g.fill(knob, barY, knob + 8, barY + 1, S_HI);
        g.fill(knob, barY + 8, knob + 8, barY + 10, S_SHADOW);
        String xpText = xp + " / " + need + " опыта";
        g.drawString(font, xpText, px, barY + 14, TEXT_MUTED, false);

        // вкладки веток
        int tabY = barY + 30;
        tabTop = tabY;
        tabH = Mth.clamp((sy + sh - tabY) / Skills.BRANCHES.length, 18, 26);
        int io = (tabH - 18) / 2, to = (tabH - 8) / 2;
        for (int b = 0; b < Skills.BRANCHES.length; b++) {
            int y = tabY + b * tabH;
            if (y + tabH > sy + sh) break;
            boolean sel = b == branch;
            boolean hov = mx >= sx && mx < sideW && my >= y && my < y + tabH;
            g.fill(sx, y, sideW, y + tabH, sel ? SIDEBAR_SEL : hov ? 0xFF3A3B3C : SIDEBAR);
            g.fill(sx, y + tabH - 1, sideW, y + tabH, SIDEBAR_LINE);
            if (sel) g.fill(sx, y, sx + 2, y + tabH, TAG[b]);
            // иконка в рамке, как в референсе
            g.fill(sx + 8, y + io, sx + 26, y + io + 18, OUTLINE);
            g.fill(sx + 9, y + io + 1, sx + 25, y + io + 17, 0xFF262627);
            g.renderItem(ICONS[b], sx + 9, y + io + 1);
            g.drawString(font, fit(Skills.BRANCHES[b], sideW - sx - 70), sx + 32, y + to, TEXT, true);
            int done = 0, total = 0;
            for (Skills.Skill s : Skills.ALL) if (s.branch() == b) { total++; if (unlocked.contains(s.id())) done++; }
            String cnt = done + "/" + total;
            g.drawString(font, cnt, sideW - 8 - font.width(cnt), y + to, done == total ? TAG[1] : TEXT_MUTED, false);
        }

        // ---------------- список навыков ----------------
        g.fill(contentX - 1, contentY - 1, contentX + rowW + 1, contentY + contentH + 1, OUTLINE);
        g.fill(contentX, contentY, contentX + rowW, contentY + contentH, CONTENT);
        g.enableScissor(contentX, contentY, contentX + rowW, contentY + contentH);
        int y = contentY - (int) scroll;
        // заголовок ветки
        int hx = contentX + 12;
        int tagW = font.width(Skills.BRANCHES[branch]) + 8;
        g.fill(hx, y + 10, hx + tagW, y + 22, TAG[branch]);
        g.drawString(font, Skills.BRANCHES[branch], hx + 4, y + 12, TEXT_DARK, false);
        g.drawString(font, BRANCH_DESC[branch], hx + tagW + 8, y + 12, TEXT_SUB, false);
        y += 30;
        g.fill(contentX, y, contentX + rowW, y + 2, ROW_LINE);
        y += 2;

        int btnW = 96, btnH = 20;
        String hoverTip = null;
        for (Skills.Skill s : branchSkills()) {
            boolean un = unlocked.contains(s.id());
            boolean pre = prereqOk(s);
            boolean av = !un && pre && points >= s.cost();
            int textW = rowW - 12 - 22 - btnW - 16;
            List<FormattedCharSequence> desc = font.split(Component.literal(s.desc()), Math.max(60, textW));
            int rowH = Math.max(btnH + 16, 10 + 10 + 3 + desc.size() * 10 + 8);
            boolean rowHover = mx >= contentX && mx < contentX + rowW && my >= y && my < y + rowH
                    && my >= contentY && my < contentY + contentH;
            if (rowHover) g.fill(contentX, y, contentX + rowW, y + rowH, ROW_HOVER);
            if (s.id().equals(flashId) && now - flashAt < 700) {
                int a = (int) ((1f - (now - flashAt) / 700f) * 110);
                g.fill(contentX, y, contentX + rowW, y + rowH, (a << 24) | 0xFFFFFF);
            }
            // номер ступени — ромб с цифрой
            int rx = contentX + 12;
            int badge = 16;
            g.fill(rx - 1, y + 9, rx + badge + 1, y + 11 + badge, OUTLINE);
            g.fill(rx, y + 10, rx + badge, y + 10 + badge, un ? G_BODY : pre ? 0xFF58585A : 0xFF3A3B3C);
            g.drawCenteredString(font, ROMAN[Math.min(s.tier(), ROMAN.length - 1)], rx + badge / 2, y + 14, un ? TEXT : TEXT_SUB);
            // линия к следующей ступени
            if (s.tier() < branchSkills().size() - 1) {
                g.fill(rx + badge / 2 - 1, y + 11 + badge, rx + badge / 2 + 1, y + rowH + 10, un ? G_BODY_HOVER : 0xFF5E5F61);
            }
            // текст
            int tx = rx + badge + 10;
            g.drawString(font, fit(s.name(), textW), tx, y + 9, TEXT, true);
            int dy = y + 22;
            for (FormattedCharSequence line : desc) {
                g.drawString(font, line, tx, dy, TEXT_SUB, false);
                dy += 10;
            }
            // кнопка
            int bx = contentX + rowW - btnW - 12;
            int by = y + (rowH - btnH) / 2;
            boolean bh = mx >= bx && mx < bx + btnW && my >= by && my < by + btnH && my >= contentY && my < contentY + contentH;
            boolean bp = bh && s.id().equals(pressingSkill);
            if (un) {
                tag(g, bx + (btnW - font.width("Открыт") - 8) / 2, by + 4, "Открыт", TAG[1]);
            } else if (av) {
                heroButton(g, bx, by, btnW, btnH, "ОТКРЫТЬ · " + s.cost(), bh, bp);
                buttons.add(new Object[]{s.id(), bx, by, btnW, btnH});
            } else {
                boolean levelValid = levelOk(s);
                String why = !levelValid ? "С " + Skills.ENDGAME_LEVEL + " ур." : !pre ? "Закрыто" : "Нужно " + s.cost() + " оч.";
                disabledButton(g, bx, by, btnW, btnH, why);
                if (bh) hoverTip = !levelValid ? "Гарольд должен дорасти до " + Skills.ENDGAME_LEVEL + " уровня"
                        : !pre && prereq(s) != null ? "Сначала открой «" + prereq(s).name() + "»" : "Не хватает очков навыков";
            }
            y += rowH;
            g.fill(contentX, y, contentX + rowW, y + 2, ROW_LINE);
            y += 2;
        }
        contentHeight = y + (int) scroll - contentY;
        g.disableScissor();

        // полоса прокрутки (белая, как в референсе)
        if (contentHeight > contentH) {
            int track = contentH - 4;
            int thumb = Math.max(20, track * contentH / contentHeight);
            int ty2 = contentY + 2 + (int) ((track - thumb) * (scroll / (contentHeight - contentH)));
            g.fill(contentX + rowW - 5, contentY + 2, contentX + rowW - 2, contentY + contentH - 2, 0xFF2A2B2C);
            g.fill(contentX + rowW - 5, ty2, contentX + rowW - 2, ty2 + thumb, 0xFFFFFFFF);
        }
        g.pose().popPose();

        // синяя подсказка Ore UI
        if (hoverTip != null) {
            int tw = font.width(hoverTip) + 10;
            int tx = Math.min(mx + 8, width - tw - 4);
            int tyy = my - 20;
            g.pose().pushPose();
            g.pose().translate(0, 0, 400);
            g.fill(tx, tyy, tx + tw, tyy + 14, TOOLTIP_BLUE);
            g.fill(tx + tw - 10, tyy + 14, tx + tw - 4, tyy + 17, TOOLTIP_BLUE);
            g.drawString(font, hoverTip, tx + 5, tyy + 3, TEXT, false);
            g.pose().popPose();
        }
    }

    // ---------------------------------------------------------------- кнопки как на референсе
    /** Зелёная кнопка (как "PLAY"): контур, светлая кромка сверху/слева, внутренняя полоса снизу/справа, тёмная толщина. */
    private void heroButton(GuiGraphics g, int x, int y, int w, int h, String label, boolean hover, boolean pressed) {
        int body = pressed ? G_BODY_PRESS : hover ? G_BODY_HOVER : G_BODY;
        drawBevel(g, x, y, w, h, body, G_HI, G_INNER, G_SHADOW, pressed);
        int off = pressed ? 2 : 0;
        int faceH = h - 4;
        g.drawString(font, label, x + (w - font.width(label)) / 2 + 1, y + off + (faceH - 8) / 2 + 1, 0xFF1D4D13, false);
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + off + (faceH - 8) / 2, TEXT, false);
    }

    /** Серая кнопка (как "Create from template"), неактивная — с приглушённым текстом. */
    private void disabledButton(GuiGraphics g, int x, int y, int w, int h, String label) {
        drawBevel(g, x, y, w, h, S_BODY, S_HI, S_INNER, S_SHADOW, false);
        int faceH = h - 4;
        g.drawString(font, label, x + (w - font.width(label)) / 2, y + (faceH - 8) / 2, 0xFF6E6F70, false);
    }

    /**
     * Повторяет пропорции референса (в пикселях интерфейса): контур 1, кромка 1, тело,
     * внутренняя полоса 1, "толщина" 2, контур 1. Нажатая — толщина исчезает, лицо опускается на 2.
     */
    private static void drawBevel(GuiGraphics g, int x, int y, int w, int h, int body, int hi, int inner, int shadow, boolean pressed) {
        g.fill(x, y, x + w, y + h, OUTLINE);
        int top = y + 1 + (pressed ? 2 : 0);
        int bottom = y + h - 1;
        int faceBottom = pressed ? bottom : bottom - 2;
        // толщина снизу
        if (!pressed) g.fill(x + 1, faceBottom, x + w - 1, bottom, shadow);
        // лицо
        g.fill(x + 1, top, x + w - 1, faceBottom, body);
        g.fill(x + 1, top, x + w - 1, top + 1, hi);                 // кромка сверху
        g.fill(x + 1, top, x + 2, faceBottom, hi);                  // кромка слева
        g.fill(x + 1, faceBottom - 1, x + w - 1, faceBottom, inner); // полоса снизу
        g.fill(x + w - 2, top + 1, x + w - 1, faceBottom, inner);    // полоса справа
    }

    private void tag(GuiGraphics g, int x, int y, String text, int color) {
        int w = font.width(text) + 8;
        g.fill(x, y, x + w, y + 12, color);
        g.drawString(font, text, x + 4, y + 2, TEXT_DARK, false);
    }

    private String fit(String s, int maxW) {
        if (font.width(s) <= maxW) return s;
        while (s.length() > 1 && font.width(s + "…") > maxW) s = s.substring(0, s.length() - 1);
        return s + "…";
    }

    private static float easeOut(float x) {
        float a = 1 - x;
        return 1 - a * a * a;
    }

    // ---------------------------------------------------------------- ввод
    @Override
    public boolean mouseClicked(double mx, double my, int button) {
        if (button != 0) return super.mouseClicked(mx, my, button);
        if (mx < 26 && my < headerH) {
            pressingBack = true;
            return true;
        }
        // вкладки
        int sx = 6;
        for (int b = 0; b < Skills.BRANCHES.length; b++) {
            int y = tabTop + b * tabH;
            if (mx >= sx && mx < sideW && my >= y && my < y + tabH) {
                if (branch != b) {
                    branch = b;
                    scroll = 0;
                    click();
                }
                return true;
            }
        }
        // кнопки навыков
        for (Object[] b : buttons) {
            int x = (int) b[1], y = (int) b[2], w = (int) b[3], h = (int) b[4];
            if (mx >= x && mx < x + w && my >= y && my < y + h && my >= contentY && my < contentY + contentH) {
                pressingSkill = (String) b[0];
                return true;
            }
        }
        return super.mouseClicked(mx, my, button);
    }

    @Override
    public boolean mouseReleased(double mx, double my, int button) {
        if (pressingBack) {
            pressingBack = false;
            if (mx < 26 && my < headerH) {
                click();
                onClose();
            }
            return true;
        }
        if (pressingSkill != null) {
            String id = pressingSkill;
            pressingSkill = null;
            for (Object[] b : buttons) {
                if (!id.equals(b[0])) continue;
                int x = (int) b[1], y = (int) b[2], w = (int) b[3], h = (int) b[4];
                if (mx >= x && mx < x + w && my >= y && my < y + h) {
                    ClientPlayNetworking.send(new SkillActionPayload("unlock:" + id));
                    flashId = id;
                    flashAt = Util.getMillis();
                    Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.PLAYER_LEVELUP, 1.4f, 0.5f));
                }
            }
            return true;
        }
        return super.mouseReleased(mx, my, button);
    }

    @Override
    public boolean mouseScrolled(double mx, double my, double sx, double sy) {
        int max = Math.max(0, contentHeight - contentH);
        scroll = Mth.clamp(scroll - sy * 16, 0, max);
        return true;
    }

    private void click() {
        Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.UI_BUTTON_CLICK, 1.0f));
    }
}
