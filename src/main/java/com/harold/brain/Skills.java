package com.harold.brain;

import com.harold.HaroldMod;
import com.harold.entity.HaroldEntity;
import com.harold.net.SkillSyncPayload;
import net.fabricmc.fabric.api.networking.v1.ServerPlayNetworking;
import net.minecraft.core.Holder;
import net.minecraft.core.particles.ParticleTypes;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

import java.util.List;

/**
 * Дерево навыков Гарольда: 3 ветки по 4 навыка. Опыт он получает за открытия, бои,
 * рыбу, прожитые дни и т.д. Каждый уровень — очко навыка. Навыки ветки открываются по порядку.
 */
public final class Skills {
    public record Skill(String id, int branch, int tier, int cost, String name, String desc) {}

    public static final String[] BRANCHES = {"Боец", "Следопыт", "Друг", "Мастер", "Странник"};
    public static final int[] BRANCH_COLORS = {0xFF6A55, 0x7BD88F, 0xFFC857, 0x6EC8FF, 0xC77DFF};
    public static final int MAX_TIERS = 6;
    /** С какого уровня Гарольда открывается ветка Странника (Ад и Энд). */
    public static final int ENDGAME_LEVEL = 8;

    public static final String CLAWS = "claws", HIDE = "hide", BRAVE = "brave", FURY = "fury";
    public static final String PAWS = "paws", CAT_EYES = "cat_eyes", TREASURE = "treasure", SOFT_PAWS = "soft_paws";
    public static final String PURR = "purr", FISHER = "fisher", POCKETS = "pockets", ANGEL = "angel";
    public static final String RECKLESS = "reckless", GATHERER = "gatherer", MINER = "miner", ENCHANTER = "enchanter";
    public static final String GUARDIAN = "guardian", NAVIGATOR = "navigator", CARING = "caring", SMITH = "smith", FARMER = "farmer";
    public static final String FIREPROOF = "fireproof", PIGLIN = "piglin", SEEKER = "seeker", FLAMEWARD = "flameward",
            ENDER = "ender", VOIDGUARD = "voidguard";

    public static final List<Skill> ALL = List.of(
            new Skill(CLAWS, 0, 0, 1, "Острые когти", "+2 к урону Гарольда"),
            new Skill(HIDE, 0, 1, 1, "Толстая шкура", "+10 здоровья и +2 брони"),
            new Skill(BRAVE, 0, 2, 2, "Храбрость", "Дерётся с монстрами даже без оружия и брони (пока здоровья больше трети)"),
            new Skill(FURY, 0, 3, 2, "Ярость", "+3 к урону; когда тебя бьют, Гарольд ускоряется"),
            new Skill(RECKLESS, 0, 4, 3, "Безбашенность", "Нападает на всех монстров, которые напали на тебя, даже без брони и оружия. Больше не убегает"),
            new Skill(GUARDIAN, 0, 5, 3, "Защитник", "Когда у тебя мало здоровья, Гарольд отвлекает монстров на себя"),

            new Skill(PAWS, 1, 0, 1, "Быстрые лапы", "+15% к скорости"),
            new Skill(CAT_EYES, 1, 1, 1, "Кошачьи глаза", "Ночью и под землёй подсвечивает монстров рядом с тобой"),
            new Skill(TREASURE, 1, 2, 2, "Нюх на сокровища", "Под землёй чует алмазы, изумруды и древние обломки рядом"),
            new Skill(SOFT_PAWS, 1, 3, 2, "Мягкие лапы", "Рядом с Гарольдом небольшие падения не наносят тебе урона"),
            new Skill(NAVIGATOR, 1, 4, 2, "Внутренний компас", "«где дом» или «где я умер» — покажет направление, расстояние и дорожку из искр"),

            new Skill(PURR, 2, 0, 1, "Мурчалка", "Погладь Гарольда — получишь регенерацию"),
            new Skill(FISHER, 2, 1, 1, "Рыбак", "Когда ты рыбачишь рядом, тебе везёт на улов"),
            new Skill(POCKETS, 2, 2, 2, "Карманы", "Сумка Гарольда: 27 ячеек вместо 9"),
            new Skill(ANGEL, 2, 3, 2, "Ангел-хранитель", "Раз в день спасает тебя от смерти, а сам падает в отключку"),
            new Skill(CARING, 2, 4, 2, "Заботливый", "Кормит тебя едой из сумки, когда ты голоден, и предупреждает, что броня или инструмент вот-вот сломаются"),

            new Skill(GATHERER, 3, 0, 1, "Добытчик", "Добывает ресурсы по просьбе в чате: дерево, землю, песок, гравий, глину, цветы, собирает вещи. Топор/лопату берёт из сумки"),
            new Skill(MINER, 3, 1, 2, "Копатель", "С киркой в сумке ходит с тобой в шахту и сам добывает руду, которую видит; по просьбе копает камень и нужную руду"),
            new Skill(ENCHANTER, 3, 2, 2, "Чародей", "Зачаровывает предмет в твоей руке (Shift+ПКМ по нему или «зачаруй») или своё снаряжение на слабые чары за 5 уровней опыта"),
            new Skill(SMITH, 3, 3, 2, "Кузнец", "«почини» — чинит предмет в твоей руке на треть прочности за 3 уровня опыта; «почини своё» — своё снаряжение"),
            new Skill(FARMER, 3, 4, 2, "Фермер", "Сам собирает спелый урожай рядом с тобой и сажает заново. Урожай — в сумку. «не трогай грядки» — выключить"),

            new Skill(FIREPROOF, 4, 0, 1, "Огнеупорная шерсть", "Гарольд не горит и не боится огня и лавы. Открывается с " + ENDGAME_LEVEL + " уровня"),
            new Skill(PIGLIN, 4, 1, 1, "Свой среди пиглинов", "В Аду пиглины рядом с Гарольдом не злятся на тебя (если ты их сам не бил)"),
            new Skill(SEEKER, 4, 2, 2, "Нюх на крепости", "«где крепость» / «где бастион» / «где город» — находит крепость Ада, бастион, город Энда или крепость Края с порталом"),
            new Skill(FLAMEWARD, 4, 3, 2, "Огнеборец", "Если ты горишь или упал в лаву, Гарольд даёт тебе огнестойкость на 10 секунд (раз в 3 минуты)"),
            new Skill(ENDER, 4, 4, 2, "Эндер-лапы", "Эндермены не злятся на тебя рядом с ним, а сам он телепортируется к тебе мгновенно вместо постройки столбика"),
            new Skill(VOIDGUARD, 4, 5, 3, "Страж бездны", "Если ты падаешь в пустоту, Гарольд вытаскивает тебя на последнюю твёрдую землю (раз в 10 минут)")
    );

    private Skills() {}

    public static Skill byId(String id) {
        for (Skill s : ALL) if (s.id.equals(id)) return s;
        return null;
    }

    public static int xpNeed(int level) {
        return 30 + level * 20;
    }

    /** Можно ли открыть навык сейчас. */
    public static boolean canUnlock(HaroldMemory.Profile pr, Skill s) {
        if (pr.has(s.id) || pr.skillPoints < s.cost) return false;
        if (s.branch == 4 && s.tier == 0 && pr.haroldLevel < ENDGAME_LEVEL) return false;
        for (Skill o : ALL) {
            if (o.branch == s.branch && o.tier == s.tier - 1 && !pr.has(o.id)) return false;
        }
        return true;
    }

    public static void addXp(HaroldEntity h, HaroldMemory.Profile pr, int amount) {
        if (amount <= 0) return;
        pr.haroldXp += amount;
        boolean up = false;
        while (pr.haroldXp >= xpNeed(pr.haroldLevel)) {
            pr.haroldXp -= xpNeed(pr.haroldLevel);
            pr.haroldLevel++;
            pr.skillPoints++;
            up = true;
        }
        if (up && h != null) {
            Talk.say(h, "skill.levelup", Talk.P.URGENT, "n", String.valueOf(pr.haroldLevel));
            if (h.level() instanceof ServerLevel level) {
                level.sendParticles(ParticleTypes.TOTEM_OF_UNDYING, h.getX(), h.getY() + 0.8, h.getZ(), 30, 0.4, 0.6, 0.4, 0.3);
            }
        }
        if (h != null && h.getServer() != null) {
            ServerPlayer owner = h.getOwnerPlayer();
            if (owner != null) sync(owner, pr, false);
            HaroldMemory.get(h.getServer()).setDirty();
        }
    }

    public static void sync(ServerPlayer p, HaroldMemory.Profile pr, boolean open) {
        ServerPlayNetworking.send(p, new SkillSyncPayload(pr.haroldLevel, pr.haroldXp, xpNeed(pr.haroldLevel),
                pr.skillPoints, String.join(",", pr.skills), open));
    }

    public static void onAction(ServerPlayer p, String action) {
        HaroldMemory.Profile pr = HaroldManager.profile(p);
        if (action.startsWith("unlock:")) {
            Skill s = byId(action.substring(7));
            if (s != null && canUnlock(pr, s)) {
                pr.skillPoints -= s.cost;
                pr.skills.add(s.id);
                HaroldMemory.get(p.server).setDirty();
                HaroldEntity h = HaroldManager.get(p);
                if (h != null) {
                    apply(h, pr);
                    Talk.say(h, Lines.has("skill.unlock." + s.id) ? "skill.unlock." + s.id : "skill.unlock", Talk.P.URGENT);
                    h.brain.hearts(3);
                }
            }
        }
        sync(p, pr, action.equals("open"));
    }

    /** Навешивает модификаторы атрибутов по открытым навыкам. */
    public static void apply(HaroldEntity h, HaroldMemory.Profile pr) {
        if (pr == null) return;
        mod(h, Attributes.ATTACK_DAMAGE, "skill_claws", pr.has(CLAWS) ? 2 : 0, AttributeModifier.Operation.ADD_VALUE);
        mod(h, Attributes.ATTACK_DAMAGE, "skill_fury", pr.has(FURY) ? 3 : 0, AttributeModifier.Operation.ADD_VALUE);
        mod(h, Attributes.MAX_HEALTH, "skill_hide_hp", pr.has(HIDE) ? 10 : 0, AttributeModifier.Operation.ADD_VALUE);
        mod(h, Attributes.ARMOR, "skill_hide_armor", pr.has(HIDE) ? 2 : 0, AttributeModifier.Operation.ADD_VALUE);
        mod(h, Attributes.MOVEMENT_SPEED, "skill_paws", pr.has(PAWS) ? 0.15 : 0, AttributeModifier.Operation.ADD_MULTIPLIED_BASE);
        boolean fp = pr.has(FIREPROOF);
        h.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.DANGER_FIRE, fp ? 0f : 16f);
        h.setPathfindingMalus(net.minecraft.world.level.pathfinder.PathType.DAMAGE_FIRE, fp ? 0f : -1f);
        if (h.getHealth() > h.getMaxHealth()) h.setHealth(h.getMaxHealth());
    }

    private static void mod(HaroldEntity h, Holder<Attribute> attr, String name, double value, AttributeModifier.Operation op) {
        AttributeInstance inst = h.getAttribute(attr);
        if (inst == null) return;
        ResourceLocation id = HaroldMod.id(name);
        inst.removeModifier(id);
        if (value != 0) inst.addPermanentModifier(new AttributeModifier(id, value, op));
    }

    public static int bagSize(HaroldMemory.Profile pr) {
        return pr != null && pr.has(POCKETS) ? 27 : 9;
    }
}
