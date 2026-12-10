package com.harold.brain;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.ListTag;
import net.minecraft.nbt.StringTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.saveddata.SavedData;

import java.util.*;

/**
 * Долгая память Гарольда (сохраняется вместе с миром).
 * На каждого игрока — свой профиль: отношения, что было в прошлой сессии,
 * что Гарольд уже узнал о мире, и запоминающиеся события.
 */
public class HaroldMemory extends SavedData {
    public static final SavedData.Factory<HaroldMemory> FACTORY =
            new SavedData.Factory<>(HaroldMemory::new, HaroldMemory::load, null);

    private final Map<UUID, Profile> profiles = new HashMap<>();

    public static HaroldMemory get(MinecraftServer server) {
        return server.overworld().getDataStorage().computeIfAbsent(FACTORY, "harold_memory");
    }

    public Profile profile(UUID owner, String name) {
        Profile p = profiles.computeIfAbsent(owner, Profile::new);
        if (name != null) p.name = name;
        return p;
    }

    public Profile find(UUID owner) {
        return profiles.get(owner);
    }

    public static final class Profile {
        public final UUID owner;
        public String name = "";
        public boolean met;
        public int affection = 10;          // -100..100
        public int sessions;
        public long lastLogoutMs;
        public long playTicks;

        // счётчики за всё время
        public int totalHits, pets, fishEaten, playerDeaths, haroldDeaths, killsSeen;
        // текущая сессия
        public int sessionHits, sessionFish, sessionPlayerDeaths;
        public boolean sessionHaroldDied, sessionKilledByOwner;
        public String sessionDeathCause = "";
        // прошлая сессия (для приветствия)
        public int lastHits, lastFish, lastPlayerDeaths;
        public boolean lastHaroldDied, lastKilledByOwner, lastLeftAtNight, lastSulking;
        public String lastDeathCause = "";

        // навыки Гарольда
        public int haroldLevel, haroldXp, skillPoints;
        public final Set<String> skills = new LinkedHashSet<>();
        public long lastAngelDay = -1;
        public transient int pendingXp;

        public final Set<String> known = new LinkedHashSet<>();
        public final List<String> events = new ArrayList<>();   // "ключ|значение|день"
        public CompoundTag haroldData;                         // снимок Гарольда, пока игрока нет

        Profile(UUID owner) {
            this.owner = owner;
        }

        public void addAffection(int delta) {
            affection = Math.max(-100, Math.min(100, affection + delta));
        }

        /** true, если Гарольд узнал что-то новое. */
        public boolean learn(String key) {
            boolean added = known.add(key);
            if (added) pendingXp += 3;
            return added;
        }

        public boolean has(String skill) {
            return skills.contains(skill);
        }

        public boolean knows(String key) {
            return known.contains(key);
        }

        public void remember(String key, String value, long day) {
            events.add(key + "|" + (value == null ? "" : value.replace("|", "/")) + "|" + day);
            while (events.size() > 60) events.remove(0);
        }

        public boolean rememberedEver(String key) {
            for (String e : events) if (e.startsWith(key + "|")) return true;
            return false;
        }

        void endSession(boolean night, boolean sulking) {
            lastHits = sessionHits;
            lastFish = sessionFish;
            lastPlayerDeaths = sessionPlayerDeaths;
            lastHaroldDied = sessionHaroldDied;
            lastKilledByOwner = sessionKilledByOwner;
            lastDeathCause = sessionDeathCause;
            lastLeftAtNight = night;
            lastSulking = sulking;
            sessionHits = sessionFish = sessionPlayerDeaths = 0;
            sessionHaroldDied = sessionKilledByOwner = false;
            sessionDeathCause = "";
            lastLogoutMs = System.currentTimeMillis();
        }

        CompoundTag save() {
            CompoundTag t = new CompoundTag();
            t.putUUID("Owner", owner);
            t.putString("Name", name);
            t.putBoolean("Met", met);
            t.putInt("Affection", affection);
            t.putInt("Sessions", sessions);
            t.putLong("LastLogout", lastLogoutMs);
            t.putLong("PlayTicks", playTicks);
            t.putInt("TotalHits", totalHits);
            t.putInt("Pets", pets);
            t.putInt("Fish", fishEaten);
            t.putInt("PlayerDeaths", playerDeaths);
            t.putInt("HaroldDeaths", haroldDeaths);
            t.putInt("KillsSeen", killsSeen);
            t.putInt("SHits", sessionHits);
            t.putInt("SFish", sessionFish);
            t.putInt("SPDeaths", sessionPlayerDeaths);
            t.putBoolean("SHDied", sessionHaroldDied);
            t.putBoolean("SKilledByOwner", sessionKilledByOwner);
            t.putString("SCause", sessionDeathCause);
            t.putInt("LHits", lastHits);
            t.putInt("LFish", lastFish);
            t.putInt("LPDeaths", lastPlayerDeaths);
            t.putBoolean("LHDied", lastHaroldDied);
            t.putBoolean("LKilledByOwner", lastKilledByOwner);
            t.putBoolean("LNight", lastLeftAtNight);
            t.putBoolean("LSulk", lastSulking);
            t.putString("LCause", lastDeathCause);
            t.putInt("HLevel", haroldLevel);
            t.putInt("HXp", haroldXp);
            t.putInt("HPoints", skillPoints);
            t.putLong("AngelDay", lastAngelDay);
            ListTag sk = new ListTag();
            for (String s : skills) sk.add(StringTag.valueOf(s));
            t.put("Skills", sk);
            ListTag k = new ListTag();
            for (String s : known) k.add(StringTag.valueOf(s));
            t.put("Known", k);
            ListTag ev = new ListTag();
            for (String s : events) ev.add(StringTag.valueOf(s));
            t.put("Events", ev);
            if (haroldData != null) t.put("Harold", haroldData);
            return t;
        }

        static Profile load(CompoundTag t) {
            Profile p = new Profile(t.getUUID("Owner"));
            p.name = t.getString("Name");
            p.met = t.getBoolean("Met");
            p.affection = t.getInt("Affection");
            p.sessions = t.getInt("Sessions");
            p.lastLogoutMs = t.getLong("LastLogout");
            p.playTicks = t.getLong("PlayTicks");
            p.totalHits = t.getInt("TotalHits");
            p.pets = t.getInt("Pets");
            p.fishEaten = t.getInt("Fish");
            p.playerDeaths = t.getInt("PlayerDeaths");
            p.haroldDeaths = t.getInt("HaroldDeaths");
            p.killsSeen = t.getInt("KillsSeen");
            p.sessionHits = t.getInt("SHits");
            p.sessionFish = t.getInt("SFish");
            p.sessionPlayerDeaths = t.getInt("SPDeaths");
            p.sessionHaroldDied = t.getBoolean("SHDied");
            p.sessionKilledByOwner = t.getBoolean("SKilledByOwner");
            p.sessionDeathCause = t.getString("SCause");
            p.lastHits = t.getInt("LHits");
            p.lastFish = t.getInt("LFish");
            p.lastPlayerDeaths = t.getInt("LPDeaths");
            p.lastHaroldDied = t.getBoolean("LHDied");
            p.lastKilledByOwner = t.getBoolean("LKilledByOwner");
            p.lastLeftAtNight = t.getBoolean("LNight");
            p.lastSulking = t.getBoolean("LSulk");
            p.lastDeathCause = t.getString("LCause");
            p.haroldLevel = t.getInt("HLevel");
            p.haroldXp = t.getInt("HXp");
            p.skillPoints = t.getInt("HPoints");
            p.lastAngelDay = t.contains("AngelDay") ? t.getLong("AngelDay") : -1;
            ListTag sk = t.getList("Skills", Tag.TAG_STRING);
            for (int i = 0; i < sk.size(); i++) p.skills.add(sk.getString(i));
            ListTag k = t.getList("Known", Tag.TAG_STRING);
            for (int i = 0; i < k.size(); i++) p.known.add(k.getString(i));
            ListTag ev = t.getList("Events", Tag.TAG_STRING);
            for (int i = 0; i < ev.size(); i++) p.events.add(ev.getString(i));
            if (t.contains("Harold", Tag.TAG_COMPOUND)) p.haroldData = t.getCompound("Harold");
            return p;
        }
    }

    @Override
    public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
        ListTag list = new ListTag();
        for (Profile p : profiles.values()) list.add(p.save());
        tag.put("Profiles", list);
        return tag;
    }

    public static HaroldMemory load(CompoundTag tag, HolderLookup.Provider registries) {
        HaroldMemory m = new HaroldMemory();
        ListTag list = tag.getList("Profiles", Tag.TAG_COMPOUND);
        for (int i = 0; i < list.size(); i++) {
            Profile p = Profile.load(list.getCompound(i));
            m.profiles.put(p.owner, p);
        }
        return m;
    }
}
