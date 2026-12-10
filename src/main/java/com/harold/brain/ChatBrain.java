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
