package com.harold.brain;

import com.harold.HaroldMod;

import java.io.BufferedReader;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.util.*;

/**
 * Банк реплик. Формат файла harold_lines.txt:
 * [группа]
 * реплика
 * реплика
 * Повторы не идут подряд: у каждой группы свой "мешок" — пока все реплики не прозвучат, ни одна не повторится.
 */
public final class Lines {
    private static final Map<String, List<String>> GROUPS = new HashMap<>();
    private static final Map<String, Deque<Integer>> BAGS = new HashMap<>();
    private static final Map<String, Integer> LAST = new HashMap<>();
    private static final Random RNG = new Random();

    private Lines() {}

    public static void load() {
        GROUPS.clear();
        try (InputStream in = Lines.class.getResourceAsStream("/assets/harold/harold_lines.txt")) {
            if (in == null) {
                HaroldMod.LOG.error("harold_lines.txt не найден — Гарольд будет молчать");
                return;
            }
            BufferedReader r = new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8));
            String group = null;
            String line;
            while ((line = r.readLine()) != null) {
                String t = line.trim();
                if (t.isEmpty() || t.startsWith("#")) continue;
                if (t.startsWith("[") && t.endsWith("]")) {
                    group = t.substring(1, t.length() - 1).trim();
                    GROUPS.computeIfAbsent(group, k -> new ArrayList<>());
                    continue;
                }
                if (group != null) GROUPS.get(group).add(t);
            }
            int total = GROUPS.values().stream().mapToInt(List::size).sum();
            HaroldMod.LOG.info("Гарольд выучил {} реплик в {} группах", total, GROUPS.size());
        } catch (Exception e) {
            HaroldMod.LOG.error("Не смог прочитать реплики Гарольда", e);
        }
    }

    public static boolean has(String group) {
        List<String> l = GROUPS.get(group);
        return l != null && !l.isEmpty();
    }

    /** Последние сказанные фразы — чтобы одна и та же не звучала снова, даже из другой группы. */
    private static final Deque<String> RECENT = new ArrayDeque<>();
    private static final int RECENT_SIZE = 80;

    /** Реплика, которая давно не звучала (смотрит несколько вариантов из мешка). */
    public static String pick(String group) {
        List<String> list = GROUPS.get(group);
        if (list == null || list.isEmpty()) return null;
        String chosen = null;
        int tries = Math.min(list.size(), 6);
        for (int i = 0; i < tries; i++) {
            String c = pickFromBag(group);
            if (chosen == null) chosen = c;
            if (!RECENT.contains(c)) {
                chosen = c;
                break;
            }
        }
        RECENT.addLast(chosen);
        while (RECENT.size() > RECENT_SIZE) RECENT.pollFirst();
        return chosen;
    }

    private static String pickFromBag(String group) {
        List<String> list = GROUPS.get(group);
        if (list == null || list.isEmpty()) return null;
        Deque<Integer> bag = BAGS.computeIfAbsent(group, k -> new ArrayDeque<>());
        if (bag.isEmpty()) {
            List<Integer> idx = new ArrayList<>();
            for (int i = 0; i < list.size(); i++) idx.add(i);
            Collections.shuffle(idx, RNG);
            Integer last = LAST.get(group);
            if (last != null && idx.size() > 1 && idx.get(0).equals(last)) {
                Collections.swap(idx, 0, idx.size() - 1);
            }
            bag.addAll(idx);
        }
        int i = bag.poll();
        if (i >= list.size()) i = RNG.nextInt(list.size());
        LAST.put(group, i);
        return list.get(i);
    }

    public static String format(String text, Map<String, String> vars) {
        if (text == null) return null;
        String out = text;
        for (Map.Entry<String, String> e : vars.entrySet()) {
            out = out.replace("{" + e.getKey() + "}", e.getValue());
        }
        return out;
    }
}
