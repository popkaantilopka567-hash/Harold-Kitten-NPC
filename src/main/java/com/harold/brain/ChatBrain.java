package com.harold.brain;

import com.harold.entity.HaroldEntity;
import net.minecraft.server.level.ServerPlayer;

import java.util.List;
import java.util.Locale;
import java.util.Random;

/**
 * Гарольд читает чат. Если к нему обращаются (по имени или когда он рядом),
 * ищет тему по корням слов и отвечает с небольшой задержкой — как будто печатает.
 * Некоторые темы — команды (за мной / стой / иди сюда / сидеть).
 */
public final class ChatBrain {
    private static final Random RNG = new Random();

    private record Topic(String id, String[] stems) {}

    private static final String[] NAME_STEMS = {"гарольд", "гарик", "гаря", "харольд", "harold", "котик", "котэ", "кис~", "кот "};

    // порядок важен: первые совпадения выигрывают
    private static final List<Topic> TOPICS = List.of(
            new Topic("ask.time", new String[]{"который час", "сколько времени", "сколько время", "какое время", "время суток"}),
            new Topic("ask.day", new String[]{"какой день", "сколько дней", "какой сегодня", "день какой"}),
            new Topic("ask.where", new String[]{"где мы", "что за место", "какой биом", "куда мы пришли"}),
            new Topic("ask.what", new String[]{"что это", "это что", "что там", "кто это", "это кто"}),
            new Topic("ask.mobs", new String[]{"монстр", "враги", "опасно", "кто-то есть", "кто рядом"}),
            new Topic("ask.health", new String[]{"как я выгляжу", "моё здоровье", "мое здоровье", "я живой", "сколько у меня"}),
            new Topic("ask.deaths", new String[]{"сколько я умирал", "сколько раз я умер", "сколько смертей"}),
            new Topic("ask.fish", new String[]{"сколько рыбы", "сколько ты съел"}),
            new Topic("ask.mood", new String[]{"о чём думаешь", "о чем думаешь", "что думаешь о", "расскажи что-нибудь", "расскажи что нибудь"}),
            new Topic("cmd.undress", new String[]{"сними броню", "разденься", "сними меч", "отдай броню", "сними всё", "сними все"}),
            new Topic("cmd.give", new String[]{"отдай", "верни", "что в сумке", "выложи", "давай вещи"}),
            new Topic("chat.skills", new String[]{"навык", "уровень", "сколько опыта", "прокачк"}),
            new Topic("cmd.follow", new String[]{"за мной", "пошли", "пойдем", "погнали", "идем со мной", "идём"}),
            new Topic("cmd.stay", new String[]{"стой", "жди", "останься", "стоять", "сторожи", "подожди"}),
            new Topic("cmd.come", new String[]{"иди сюда", "ко мне", "сюда", "кс-кс", "кс кс", "кыс"}),
            new Topic("cmd.sit", new String[]{"сидеть", "сядь", "присядь"}),
            new Topic("chat.apology", new String[]{"прости", "извини", "сорри", "sorry", "простишь", "виноват"}),
            new Topic("chat.insult", new String[]{"дурак", "тупой", "глуп~", "урод", "плохой кот", "бесишь", "вонюч", "жирн~", "лох", "идиот", "заткнись", "отстань"}),
            new Topic("chat.love", new String[]{"люблю", "милый", "милаш", "хороший", "лапочка", "умница", "красавчик", "зайка", "солнышко", "лучший"}),
            new Topic("chat.howareyou", new String[]{"как дела", "как ты", "как настроение", "че как", "чё как", "как жизнь", "как сам"}),
            new Topic("chat.greet", new String[]{"привет", "здаров", "здорово", "хай", "ку ", "здравствуй", "добрый день", "доброе утро", "хеллоу", "салам", "йоу"}),
            new Topic("chat.bye", new String[]{"пока", "бб", "до завтра", "ухожу", "до встречи", "спокойной"}),
            new Topic("chat.who", new String[]{"кто ты", "ты кто", "как тебя зовут", "как зовут", "что ты такое"}),
            new Topic("chat.food", new String[]{"есть хочешь", "голоден", "голодный", "кушать", "покушать", "рыб~", "еда", "покорм", "жрать"}),
            new Topic("chat.joke", new String[]{"шутк~", "анекдот", "рассмеши", "пошути"}),
            new Topic("chat.sad", new String[]{"грустно", "мне плохо", "устал", "одиноко", "печаль", "депрес", "я умер"}),
            new Topic("chat.thanks", new String[]{"спасибо", "спс", "благодарю", "сенкс", "пасиб"}),
            new Topic("chat.opinion", new String[]{"что думаешь", "как тебе", "нравится", "норм?", "красиво?"}),
            new Topic("chat.sleep", new String[]{"спать", "сплю", "ночи", "баиньки"}),
            new Topic("chat.laugh", new String[]{"ахах", "хаха", "лол", "ржу", "хд", "xd", "ору", "кек"}),
            new Topic("chat.mood", new String[]{"ты злой", "обиделся", "обижаешься", "дуешься", "злишься"}),
            new Topic("chat.meow", new String[]{"мяу", "мур~", "meow"}),
            new Topic("chat.help", new String[]{"помоги", "спаси", "помощь", "help"}),
            new Topic("chat.remember", new String[]{"помнишь", "вспомни", "что ты помнишь"}),
            new Topic("chat.play", new String[]{"поиграем", "играть", "давай играть", "скучно"}),
            new Topic("chat.dog", new String[]{"собак", "пёс", "пес ", "щен~"}),
            new Topic("chat.where", new String[]{"где ты", "ты где"}),
            new Topic("chat.yes", new String[]{"да", "ага", "угу", "конечно", "ок"}),
            new Topic("chat.no", new String[]{"нет", "неа", "не-а", "ни за что"})
    );

    private ChatBrain() {}

    public static void onChat(ServerPlayer p, String raw) {
        p.server.execute(() -> handle(p, raw));
    }

    private static void handle(ServerPlayer p, String raw) {
        HaroldEntity h = HaroldManager.get(p);
        if (h == null || raw == null) return;
        if (h.isKnocked()) {
            if (h.level() == p.level() && h.distanceTo(p) < 16) reply(h, "ko.chat", 30);
            return;
        }
        String msg = " " + raw.toLowerCase(Locale.ROOT).replace('ё', 'е').trim() + " ";
        boolean named = false;
        for (String n : NAME_STEMS) {
            if (stemMatch(msg, n)) {
                named = true;
                break;
            }
        }
        boolean sameLevel = h.level() == p.level();
        double dist = sameLevel ? h.distanceTo(p) : 9999;
        boolean close = dist < 14;
        if (!named && !close) return;
        // в мультиплеере без имени отвечаем реже, чтобы не встревать в чужие разговоры
        boolean many = p.server.getPlayerCount() > 1;
        if (!named && many && RNG.nextFloat() < 0.6f) return;

        if (named && !h.isNapping() && h.getTarget() == null && b0(h)) h.brain.request(HaroldBrain.Act.STARE, 40);
        // работа и чары разбираются отдельно — там важны и глагол, и ресурс
        if (handleWork(p, h, msg, raw)) return;

        Topic topic = null;
        for (Topic t : TOPICS) {
            for (String stem : t.stems) {
                if (stemMatch(msg, stem)) {
                    topic = t;
                    break;
                }
            }
            if (topic != null) break;
        }

        // короткие "да/нет" — только если он недавно что-то сказал
        if (topic != null && (topic.id.equals("chat.yes") || topic.id.equals("chat.no"))) {
            if (h.level().getGameTime() - h.brain.busyUntil > 400 && !named) return;
        }

        if (topic == null) {
            if (!named && !msg.contains("?")) {
                if (RNG.nextFloat() < 0.15f) reply(h, "chat.overhear", 30);
                return;
            }
            reply(h, msg.contains("?") ? "chat.question" : "chat.unknown", 25);
            return;
        }

        final String id = topic.id;
        HaroldBrain b = h.brain;
        int delay = 15 + RNG.nextInt(30) + Math.min(40, raw.length());
        switch (id) {
            case "cmd.follow" -> {
                b.stay = false;
                if (b.isSulking() && RNG.nextFloat() < 0.5f) { reply(h, "call.sulk", delay); return; }
                b.request(HaroldBrain.Act.FOLLOW, 0);
                reply(h, "cmd.follow", delay);
            }
            case "cmd.give" -> HaroldManager.schedule(delay, () -> b.giveBack(p));
            case "cmd.undress" -> HaroldManager.schedule(delay, () -> b.dropGear(p));
            case "ask.time" -> {
                long dt = h.level().getDayTime() % 24000L;
                int hours = (int) ((dt / 1000 + 6) % 24);
                int mins = (int) ((dt % 1000) * 60 / 1000);
                String hhmm = String.format("%02d:%02d", hours, mins);
                String part = dt < 1000 || dt >= 23000 ? "рассвет" : dt < 6000 ? "утро" : dt < 12000 ? "день" : dt < 13000 ? "закат" : "ночь";
                if (h.level().dimensionType().hasFixedTime()) {
                    reply(h, "ask.time.none", delay);
                } else {
                    HaroldManager.schedule(delay, () -> Talk.say(h, "ask.time", Talk.P.REPLY, "val", hhmm, "item", part));
                }
            }
            case "ask.day" -> {
                long d = h.level().getDayTime() / 24000L + 1;
                HaroldManager.schedule(delay, () -> Talk.say(h, "ask.day", Talk.P.REPLY, "n", String.valueOf(d)));
            }
            case "ask.where" -> {
                String biome = WorldWatcher.biomeNameAt(p);
                HaroldManager.schedule(delay, () -> Talk.say(h, "ask.where", Talk.P.REPLY, "biome", biome));
            }
            case "ask.what" -> {
                String what = lookingAt(p);
                if (what == null) reply(h, "ask.what.nothing", delay);
                else HaroldManager.schedule(delay, () -> Talk.say(h, "ask.what", Talk.P.REPLY, "item", what));
            }
            case "ask.mobs" -> {
                int n = h.level().getEntitiesOfClass(net.minecraft.world.entity.LivingEntity.class, p.getBoundingBox().inflate(24, 10, 24),
                        e -> e instanceof net.minecraft.world.entity.monster.Enemy && e.isAlive()).size();
                if (n == 0) reply(h, "ask.mobs.none", delay);
                else HaroldManager.schedule(delay, () -> Talk.say(h, n >= 4 ? "ask.mobs.many" : "ask.mobs.some", Talk.P.REPLY, "n", String.valueOf(n)));
            }
            case "ask.health" -> {
                float hp = p.getHealth() / p.getMaxHealth();
                reply(h, hp > 0.8f ? "ask.health.good" : hp > 0.4f ? "ask.health.mid" : "ask.health.bad", delay);
            }
            case "ask.deaths" -> {
                HaroldMemory.Profile pr = b.profile();
                int n = pr == null ? 0 : pr.playerDeaths;
                HaroldManager.schedule(delay, () -> Talk.say(h, n == 0 ? "ask.deaths.none" : "ask.deaths", Talk.P.REPLY, "n", String.valueOf(n)));
            }
            case "ask.fish" -> {
                HaroldMemory.Profile pr = b.profile();
                int n = pr == null ? 0 : pr.fishEaten;
                HaroldManager.schedule(delay, () -> Talk.say(h, n == 0 ? "ask.fish.none" : "ask.fish", Talk.P.REPLY, "n", String.valueOf(n)));
            }
            case "ask.mood" -> {
                HaroldMemory.Profile pr = b.profile();
                int stage = pr == null ? 0 : pr.known.size() < 15 ? 0 : pr.known.size() < 40 ? 1 : pr.known.size() < 80 ? 2 : 3;
                reply(h, RNG.nextBoolean() ? "think." + stage : "idle", delay);
            }
            case "chat.skills" -> {
                HaroldMemory.Profile pr = b.profile();
                if (pr != null) {
                    HaroldManager.schedule(delay, () -> Talk.say(h, "chat.skills", Talk.P.REPLY,
                            "n", String.valueOf(pr.haroldLevel), "val", String.valueOf(pr.skillPoints)));
                }
            }
            case "cmd.stay" -> {
                b.stay = true;
                b.stayPos = h.blockPosition();
                b.request(HaroldBrain.Act.SIT, 300);
                reply(h, "cmd.stay", delay);
            }
            case "cmd.come" -> {
                b.stay = false;
                if (b.isSulking() && RNG.nextFloat() < 0.6f) { reply(h, "call.sulk", delay); return; }
                if (!sameLevel || dist > 40) HaroldManager.teleportNear(h, p, true);
                b.request(HaroldBrain.Act.FOLLOW, 0);
                reply(h, "call", delay);
            }
            case "cmd.sit" -> {
                if (RNG.nextFloat() < 0.35f) { reply(h, "cmd.sit.refuse", delay); return; }
                b.request(HaroldBrain.Act.SIT, 400);
                reply(h, "cmd.sit", delay);
            }
            case "chat.apology" -> {
                HaroldMemory.Profile pr = b.profile();
                boolean hurtRecently = pr != null && (pr.sessionHits > 0 || pr.lastHits > 0 || pr.lastKilledByOwner);
                if (b.isSulking() || b.mood == Mood.ANGRY || b.mood == Mood.GRUMPY) {
                    if (RNG.nextFloat() < 0.65f) {
                        b.forgive();
                        b.setMood(Mood.CALM, 600);
                        b.addAffection(4);
                        reply(h, "chat.apology.accept", delay);
                    } else {
                        reply(h, "chat.apology.refuse", delay);
                    }
                } else {
                    reply(h, hurtRecently ? "chat.apology.accept" : "chat.apology.nothing", delay);
                }
            }
            case "chat.insult" -> {
                b.addAffection(-3);
                if (b.affection() < -10 || RNG.nextFloat() < 0.3f) {
                    reply(h, "chat.insult.sulk", delay);
                    HaroldManager.schedule(delay + 5, () -> b.startSulk(900));
                } else {
                    b.setMood(Mood.GRUMPY, 600);
                    reply(h, "chat.insult", delay);
                }
            }
            case "chat.love" -> {
                b.addAffection(2);
                b.setMood(Mood.HAPPY, 600);
                reply(h, b.isSulking() ? "chat.love.sulk" : "chat.love", delay);
                if (!b.isSulking()) HaroldManager.schedule(delay, () -> b.hearts(2));
            }
            case "chat.howareyou" -> reply(h, howAreYou(b), delay);
            case "chat.food" -> reply(h, b.hunger > 50 ? "chat.food.hungry" : "chat.food", delay);
            case "chat.remember" -> {
                HaroldMemory.Profile pr = b.profile();
                if (pr != null && !pr.events.isEmpty()) {
                    String ev = pr.events.get(RNG.nextInt(pr.events.size()));
                    String[] parts = ev.split("\\|", -1);
                    String g = "recall." + parts[0];
                    String val = parts.length > 1 ? parts[1] : "";
                    if (Lines.has(g)) {
                        HaroldManager.schedule(delay, () -> Talk.say(h, g, Talk.P.REPLY, "cause", WorldWatcher.causeText(val), "val", val, "ago", "?"));
                        return;
                    }
                }
                reply(h, "chat.remember", delay);
            }
            case "chat.play" -> {
                b.boredom = Math.max(0, b.boredom - 20);
                b.setMood(Mood.PLAYFUL, 600);
                reply(h, "chat.play", delay);
                HaroldManager.schedule(delay + 20, () -> b.request(HaroldBrain.Act.HOP, 40));
            }
            case "chat.mood" -> reply(h, b.isSulking() || b.mood.isBad() ? "chat.mood.bad" : "chat.mood.good", delay);
            case "chat.where" -> {
                if (!sameLevel || dist > 30) {
                    HaroldManager.teleportNear(h, p, true);
                    reply(h, "call.far", delay);
                } else reply(h, "chat.where", delay);
            }
            default -> {
                if (b.isSulking() && !id.equals("chat.sad") && Lines.has(id + ".sulk")) reply(h, id + ".sulk", delay);
                else reply(h, id, delay);
            }
        }
    }

    private static final String[] WORK_VERBS = {"добу", "добы", "наруб", "руби", "накопа", "выкопа", "копни", "собери", "собирай",
            "принес", "принеси", "нарв", "набери", "натаскай", "наковыряй", "добывай", "намайни", "майни", "насобирай"};

    /** Команды работы ("накопай песка 20"), чары ("зачаруй"), автокопание ("копай сам" / "не копай"), отмена. */
    private static boolean handleWork(ServerPlayer p, HaroldEntity h, String msg, String raw) {
        HaroldBrain b = h.brain;
        int delay = 15 + RNG.nextInt(20);

        if (msg.contains("зачаруй") || msg.contains("зачаровать") || msg.contains("зачарь")) {
            boolean own = msg.contains("свою") || msg.contains("свой") || msg.contains("себе") || msg.contains("своё") || msg.contains("свое");
            HaroldManager.schedule(delay, () -> b.enchant(p, own));
            return true;
        }
        if (msg.contains("почини") || msg.contains("починить") || msg.contains("отремонтируй") || msg.contains("подлатай")) {
            boolean own = msg.contains("свою") || msg.contains("свой") || msg.contains("себе") || msg.contains("своё") || msg.contains("свое");
            HaroldManager.schedule(delay, () -> b.repair(p, own));
            return true;
        }
        if (msg.contains("где дом") || msg.contains("веди домой") || msg.contains("дорогу домой") || msg.contains("где база") || msg.contains("где кровать")) {
            HaroldManager.schedule(delay, () -> Navigator.navigate(p, h, "home"));
            return true;
        }
        if (msg.contains("где я умер") || msg.contains("где мои вещи") || msg.contains("где я сдох") || msg.contains("место смерти")) {
            HaroldManager.schedule(delay, () -> Navigator.navigate(p, h, "death"));
            return true;
        }
        if (msg.contains("где бастион") || msg.contains("найди бастион") || msg.contains("ищи бастион")) {
            HaroldManager.schedule(delay, () -> Navigator.seek(p, h, "bastion"));
            return true;
        }
        if (msg.contains("где крепость") || msg.contains("найди крепость") || msg.contains("ищи крепость") || msg.contains("где город")
                || msg.contains("найди город") || msg.contains("где портал в энд") || msg.contains("где энд")) {
            HaroldManager.schedule(delay, () -> Navigator.seek(p, h, null));
            return true;
        }
        if (msg.contains("не трогай грядки") || msg.contains("не трогай урожай") || msg.contains("не собирай урожай")) {
            b.farmAllowed = false;
            reply(h, "farm.off", delay);
            return true;
        }
        if (msg.contains("собирай урожай") || msg.contains("можешь собирать")) {
            b.farmAllowed = true;
            reply(h, "farm.on", delay);
            return true;
        }
        if (msg.contains("не охоться") || msg.contains("не охоть") || msg.contains("не трогай куриц")) {
            b.huntAllowed = false;
            reply(h, "hunger.hunt_off", delay);
            return true;
        }
        if (msg.contains("можешь охотиться") || msg.contains("охоться")) {
            b.huntAllowed = true;
            reply(h, "hunger.hunt_on", delay);
            return true;
        }
        if (msg.contains("не копай") || msg.contains("не майни") || msg.contains("хватит копать сам")) {
            b.autoMine = false;
            reply(h, "work.automine.off", delay);
            return true;
        }
        if (msg.contains("копай сам") || msg.contains("майни сам") || msg.contains("копай руду сам")) {
            b.autoMine = true;
            reply(h, "work.automine.on", delay);
            return true;
        }
        if (b.job != null && (msg.contains("хватит") || msg.contains("стоп") || msg.contains("отмена") || msg.contains("прекрати")
                || msg.contains("брось") || stemMatchPublic(msg, "стой"))) {
            HaroldManager.schedule(delay, () -> b.stopJob(true));
            return true;
        }

        boolean verb = false;
        for (String v : WORK_VERBS) if (msg.contains(v)) { verb = true; break; }
        if (!verb) return false;

        WorkJob.Kind kind = null;
        String ore = null;
        int want;
        if (msg.contains("дерев") || msg.contains("бревн") || msg.contains("брёвн") || msg.contains("древесин") || msg.contains("дров")) kind = WorkJob.Kind.WOOD;
        else if (msg.contains("земл") || msg.contains("грязь") || msg.contains("грязи")) kind = WorkJob.Kind.DIRT;
        else if (msg.contains("песок") || msg.contains("песк") || msg.contains("песочк")) kind = WorkJob.Kind.SAND;
        else if (msg.contains("гравий") || msg.contains("гравия") || msg.contains("гравия")) kind = WorkJob.Kind.GRAVEL;
        else if (msg.contains("глин")) kind = WorkJob.Kind.CLAY;
        else if (msg.contains("цвет")) kind = WorkJob.Kind.FLOWERS;
        else if (msg.contains("камн") || msg.contains("камен") || msg.contains("камень") || msg.contains("булыжн")) kind = WorkJob.Kind.STONE;
        else if (msg.contains("вещи") || msg.contains("предмет") || msg.contains("лут") || msg.contains("дроп") || msg.contains("всё с земли") || msg.contains("все с земли")) kind = WorkJob.Kind.ITEMS;
        else {
            String[][] ores = {{"угл", "coal"}, {"уголь", "coal"}, {"желез", "iron"}, {"медь", "copper"}, {"меди", "copper"}, {"медн", "copper"}, {"золот", "gold"},
                    {"алмаз", "diamond"}, {"изумруд", "emerald"}, {"редстоун", "redstone"}, {"красн", "redstone"},
                    {"лазурит", "lapis"}, {"кварц", "quartz"}, {"обломк", "ancient_debris"}, {"незерит", "ancient_debris"}, {"руд", null}};
            for (String[] o : ores) {
                if (msg.contains(o[0])) {
                    kind = WorkJob.Kind.ORE;
                    ore = o[1];
                    break;
                }
            }
        }
        if (kind == null) return false;

        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(\\d{1,3})").matcher(msg);
        if (m.find()) want = Math.max(1, Math.min(128, Integer.parseInt(m.group(1))));
        else want = switch (kind) {
            case WOOD -> 16;
            case DIRT, SAND, STONE -> 32;
            case GRAVEL, CLAY -> 16;
            case ORE -> 12;
            case FLOWERS -> 8;
            case ITEMS -> 999;
        };
        final WorkJob.Kind k = kind;
        final String oreF = ore;
        final int w = want;
        HaroldManager.schedule(delay, () -> {
            if (h.isRemoved()) return;
            String res = b.startJob(k, oreF, w, false);
            if (res != null) Talk.say(h, res, Talk.P.REPLY, "what", k.gen, "n", String.valueOf(w));
        });
        return true;
    }

    /** На что смотрит игрок: моб или блок (название). */
    private static String lookingAt(ServerPlayer p) {
        net.minecraft.world.phys.Vec3 eye = p.getEyePosition();
        net.minecraft.world.phys.Vec3 end = eye.add(p.getViewVector(1f).scale(24));
        net.minecraft.world.entity.Entity best = null;
        double bd = Double.MAX_VALUE;
        for (net.minecraft.world.entity.Entity e : p.level().getEntities(p, p.getBoundingBox().inflate(24))) {
            var hit = e.getBoundingBox().inflate(0.3).clip(eye, end);
            if (hit.isPresent()) {
                double d = eye.distanceToSqr(hit.get());
                if (d < bd) {
                    bd = d;
                    best = e;
                }
            }
        }
        var bh = p.level().clip(new net.minecraft.world.level.ClipContext(eye, end, net.minecraft.world.level.ClipContext.Block.OUTLINE,
                net.minecraft.world.level.ClipContext.Fluid.NONE, p));
        boolean blockFirst = bh.getType() != net.minecraft.world.phys.HitResult.Type.MISS && eye.distanceToSqr(bh.getLocation()) < bd;
        if (best != null && !blockFirst) {
            if (best instanceof HaroldEntity) return "я. самый красивый кот";
            if (best instanceof ServerPlayer other) return "игрок " + other.getGameProfile().getName();
            if (best instanceof net.minecraft.world.entity.item.ItemEntity ie) return ie.getItem().getHoverName().getString().toLowerCase();
            return WorldWatcher.mobName(best);
        }
        if (blockFirst) {
            var state = p.level().getBlockState(bh.getBlockPos());
            return state.getBlock().getName().getString().toLowerCase();
        }
        return null;
    }

    private static boolean b0(HaroldEntity h) {
        return h.brain.job == null && h.brain.pendingAct == null && h.brain.eatTicks == 0;
    }

    static boolean stemMatchPublic(String msg, String stem) {
        return stemMatch(msg, stem);
    }

    private static String howAreYou(HaroldBrain b) {
        if (b.isSulking()) return "chat.howareyou.sulk";
        if (b.hunger > 60) return "chat.howareyou.hungry";
        if (b.mood == Mood.HAPPY || b.mood == Mood.PLAYFUL) return "chat.howareyou.good";
        if (b.mood.isBad()) return "chat.howareyou.bad";
        return "chat.howareyou";
    }

    /** "слово~" — начало слова; короткие (до 4 букв) — только целым словом; остальные — вхождение. */
    private static boolean stemMatch(String msg, String stem) {
        if (stem.endsWith("~")) {
            String s = stem.substring(0, stem.length() - 1);
            return java.util.regex.Pattern.compile("(?<![\\p{L}])" + java.util.regex.Pattern.quote(s)).matcher(msg).find();
        }
        if (stem.length() <= 4 && !stem.contains(" ")) {
            return java.util.regex.Pattern.compile("(?<![\\p{L}])" + java.util.regex.Pattern.quote(stem) + "(?![\\p{L}])").matcher(msg).find();
        }
        return msg.contains(stem);
    }

    private static void reply(HaroldEntity h, String group, int delay) {
        HaroldManager.schedule(delay, () -> {
            if (!h.isRemoved()) Talk.say(h, group, Talk.P.REPLY);
        });
    }
}
