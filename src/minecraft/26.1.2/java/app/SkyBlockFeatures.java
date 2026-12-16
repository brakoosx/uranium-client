package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.ItemStack;

/**
 * Every SkyBlock helper, in menu order. Each one only reads what the game shows you (chat,
 * the sidebar, the tab list, the action bar, the items in a menu you opened) and shows it
 * on your own screen. None of them clicks, moves, sends or plays for you.
 *
 * The chat lines and tab list headings are Hypixel's as Uranium knows them; when Hypixel
 * changes a message, the helper that reads it shows nothing until it's updated.
 */
final class SkyBlockFeatures {
    private SkyBlockFeatures() {}

    static List<SkyBlock.Feature> all() {
        return List.of(
                new BuffTimers(), new BoosterCookie(), new BuffMissing(), new SlayerQuest(), new SlayerSession(),
                new DryStreak(), new RareDrops(), new DungeonScore(), new DungeonParty(), new DungeonLog(),
                new SkillRate(), new Commissions(), new MiningEvents(), new Powders(), new GardenVisitors(),
                new Pests(), new Currencies(), new CoinRate(), new PurseStatement(), new SpendWarning(),
                new CoinGoal(), new Stats(), new PetDisplay(), new Cooldowns(), new ForgeTimers(),
                new AuctionTimers(), new Timeline(), new MarketAlerts(), new TradeLog(), new Deaths(),
                new Fishing(), new KuudraTimer(), new RiftTime(), new ServerWarnings(), new Stash(),
                new AreaTime(), new Reminders(), new LoginSummary(), new CustomAlerts(), new ChatCleaner(),
                new SuspiciousClicks(), new ScamPhrases(), new Mentions(), new SkyMarket.InventoryWorth(), new SkyWaypoints(),
                new SkyLoot.DropValue(), new SkyLoot.Tracker(), new SkyExtras.DrillFuel(), new SkyExtras.FullInventory(),
                new SkyExtras.PriceAlerts(), new SkyExtras.PriceMoves(), new SkyExtras.Lobby(), new SkyExtras.Idle());
    }

    private static final int GOOD = 0x55FF55;
    private static final int WARN = 0xFFAA00;
    private static final int BAD = 0xFF5555;
    private static final int GOLD = 0xFFD700;

    private static Matcher match(String regex, String text) {
        Matcher matcher = Pattern.compile(regex).matcher(text);
        return matcher.find() ? matcher : null;
    }

    private static void say(Minecraft minecraft, String text) {
        Mc.chat(minecraft).addClientSystemMessage(Component.literal("[SB] " + text).withColor(0x00E5FF));
    }

    private static Path file(Minecraft minecraft, String name) {
        return minecraft.gameDirectory.toPath().resolve("config").resolve(name);
    }

    private static void append(Minecraft minecraft, String name, String line) {
        try {
            Files.writeString(file(minecraft, name), line + System.lineSeparator(), StandardOpenOption.CREATE,
                    StandardOpenOption.APPEND);
        } catch (IOException ignored) {
            // the log just isn't kept
        }
    }

    /** Per hour, from a count over a time. */
    private static String perHour(double amount, long ms) {
        return ms < 10_000 ? "-" : SkyBlock.shortNumber(amount * 3_600_000.0 / ms) + "/h";
    }

    // ---------------------------------------------------------------- buffs

    /** Active potion and other effects from the tab list, with time left. */
    static final class BuffTimers extends SkyBlock.Feature {
        BuffTimers() {
            super("buffs", "Buff Timers", "Your active effects from the tab list with time left; red under a minute");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> effects = SkyBlock.tabBlock("Active Effects");
            if (effects.isEmpty()) {
                return;
            }
            out.add("§bEffects");
            for (String effect : effects) {
                long left = SkyBlock.duration(effect);
                out.add((left >= 0 && left < 60_000 ? "§c " : "§7 ") + effect);
            }
        }
    }

    /** The booster cookie's time left, warned before it runs out. */
    static final class BoosterCookie extends SkyBlock.Feature {
        private long warnedAt;

        BoosterCookie() {
            super("cookie", "Booster Cookie", "Time left on your booster cookie, warned under an hour");
        }

        private String left() {
            List<String> block = SkyBlock.tabBlock("Cookie Buff");
            return block.isEmpty() ? "" : block.get(0);
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            long left = SkyBlock.duration(left());
            if (left > 0) {
                SkyBlock.timer("cookie", "Booster Cookie", now + left);
                if (left < 3_600_000 && now - warnedAt > 1_800_000) {
                    warnedAt = now;
                    SkyBlock.banner(minecraft, "Booster Cookie: " + SkyBlock.clock(left) + " left", WARN);
                }
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            String left = left();
            if (!left.isEmpty()) {
                out.add("§6Cookie §f" + left);
            }
        }
    }

    /** Warns when an effect you had running is gone. */
    static final class BuffMissing extends SkyBlock.Feature {
        private final Map<String, Long> seen = new LinkedHashMap<>();
        private final Map<String, Long> missingSince = new LinkedHashMap<>();

        BuffMissing() {
            super("buffMissing", "Buff Missing Warning", "Warns when an effect you kept up this session runs out");
        }

        private static String effectName(String line) {
            return line.replaceAll("[0-9:]+[dhms]?", "").replaceAll("\\s+[IVX]+\\s*$", "").trim();
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            List<String> active = new ArrayList<>();
            for (String effect : SkyBlock.tabBlock("Active Effects")) {
                String name = effectName(effect);
                if (!name.isEmpty() && !name.startsWith("No ")) {
                    active.add(name);
                    seen.put(name, now);
                    missingSince.remove(name);
                }
            }
            if (SkyBlock.tabBlock("Active Effects").isEmpty()) {
                return; // the tab list doesn't show effects here
            }
            for (String name : seen.keySet()) {
                if (!active.contains(name) && !missingSince.containsKey(name)) {
                    missingSince.put(name, now);
                    SkyBlock.banner(minecraft, name + " ran out", BAD);
                }
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            for (String name : missingSince.keySet()) {
                out.add("§c" + name + " is off");
            }
        }

        @Override
        void clear() {
            seen.clear();
            missingSince.clear();
        }
    }

    // ---------------------------------------------------------------- slayer

    /** Your slayer quest from the sidebar. */
    static final class SlayerQuest extends SkyBlock.Feature {
        SlayerQuest() {
            super("slayerQuest", "Slayer Quest", "Your slayer boss, tier and progress from the sidebar in one box");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> quest = SkyBlock.sidebarBlock("Slayer Quest", 2);
            if (!quest.isEmpty()) {
                out.add("§5Slayer §f" + quest.get(0));
                if (quest.size() > 1) {
                    out.add("§7 " + quest.get(1));
                }
            }
        }
    }

    /** Bosses this session: count, kill times, bosses per hour. */
    static final class SlayerSession extends SkyBlock.Feature {
        private long questStart = -1;
        private long spawn = -1;
        private long sessionStart = -1;
        private final List<Long> kills = new ArrayList<>();

        SlayerSession() {
            super("slayerSession", "Slayer Session", "Bosses killed, average kill time and bosses per hour this session");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.trim();
            if (t.startsWith("SLAYER QUEST STARTED")) {
                questStart = now;
                spawn = -1;
                if (sessionStart < 0) {
                    sessionStart = now;
                }
            } else if (t.startsWith("NICE! SLAYER BOSS SLAIN") || t.startsWith("SLAYER QUEST COMPLETE")) {
                if (questStart >= 0) {
                    kills.add(now - (spawn >= 0 ? spawn : questStart));
                    questStart = -1;
                }
            }
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (spawn < 0 && questStart >= 0 && String.join(" ", SkyBlock.sidebar()).contains("Slay the boss")) {
                spawn = now;
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (kills.isEmpty()) {
                return;
            }
            long sum = 0;
            for (long k : kills) {
                sum += k;
            }
            out.add("§5Bosses §f" + kills.size() + " §7avg " + SkyBlock.clock(sum / kills.size()) + " §7"
                    + perHour(kills.size(), now - sessionStart));
        }

        @Override
        void clear() {
            kills.clear();
            questStart = spawn = sessionStart = -1;
        }
    }

    /** Bosses and kills since your last rare drop. */
    static final class DryStreak extends SkyBlock.Feature {
        private int bosses;
        private String lastDrop = "";

        DryStreak() {
            super("dryStreak", "Dry Streak", "Slayer bosses since your last rare drop, and what it was");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.trim();
            if (t.startsWith("NICE! SLAYER BOSS SLAIN") || t.startsWith("SLAYER QUEST COMPLETE")) {
                bosses++;
            } else if (RareDrops.isRare(t)) {
                lastDrop = t.replaceAll("^[A-Z !]+DROP!\\s*", "").replaceAll("\\(.*\\)", "").trim();
                if (bosses > 0) {
                    say(minecraft, lastDrop + " after " + bosses + " bosses");
                }
                bosses = 0;
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (bosses > 0) {
                out.add("§dDry §f" + bosses + " bosses" + (lastDrop.isEmpty() ? "" : " §7since " + lastDrop));
            }
        }

        @Override
        void clear() {
            bosses = 0;
            lastDrop = "";
        }
    }

    /** A banner and sound for rare drops, and the last few. */
    static final class RareDrops extends SkyBlock.Feature {
        private final Deque<String> recent = new ArrayDeque<>();

        RareDrops() {
            super("rareDrops", "Rare Drop Banner", "A big banner and a ding for rare drops; the last three on the panel");
        }

        static boolean isRare(String t) {
            return t.startsWith("RARE DROP!") || t.startsWith("VERY RARE DROP!") || t.startsWith("CRAZY RARE DROP!")
                    || t.startsWith("INSANE DROP!") || t.startsWith("PET DROP!") || t.startsWith("RNGESUS");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.trim();
            if (isRare(t)) {
                String item = t.replaceAll("^[A-Z !]+DROP!\\s*", "").trim();
                int color = t.startsWith("CRAZY") || t.startsWith("INSANE") || t.startsWith("RNGESUS") ? 0xFF55FF
                        : t.startsWith("VERY") || t.startsWith("PET") ? GOLD : 0x55FFFF;
                SkyBlock.banner(minecraft, item.replaceAll("\\(.*\\)", "").trim(), color);
                recent.addFirst(item);
                while (recent.size() > 3) {
                    recent.removeLast();
                }
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            for (String drop : recent) {
                out.add("§d✦ §f" + drop);
            }
        }

        @Override
        void clear() {
            recent.clear();
        }
    }

    // ---------------------------------------------------------------- dungeons

    /** Cleared %, secrets, crypts and deaths, and what's still missing for S+. */
    static final class DungeonScore extends SkyBlock.Feature {
        DungeonScore() {
            super("dungeonScore", "Dungeon Score", "Cleared, secrets, crypts and deaths in one box, with what's missing");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            String cleared = SkyBlock.value("Cleared:");
            if (cleared.isEmpty()) {
                return;
            }
            String secrets = SkyBlock.value("Secrets Found:");
            String crypts = SkyBlock.value("Crypts:");
            String deaths = SkyBlock.value("Deaths:");
            out.add("§cDungeon §fcleared " + cleared);
            if (!secrets.isEmpty()) {
                out.add("§7 secrets " + secrets);
            }
            if (!crypts.isEmpty()) {
                double n = SkyBlock.number(crypts);
                out.add("§7 crypts " + crypts + (n < 5 ? " §e(" + (int) (5 - n) + " more for full bonus)" : " §a✔"));
            }
            if (!deaths.isEmpty()) {
                out.add("§7 deaths " + deaths);
            }
        }
    }

    /** The party's classes and levels from the tab list. */
    static final class DungeonParty extends SkyBlock.Feature {
        private static final Pattern MEMBER = Pattern.compile("(\\w{3,16}) \\((Mage|Archer|Berserk|Tank|Healer|DEAD|EMPTY)"
                + "( [IVXLC0-9]+)?\\)");

        DungeonParty() {
            super("dungeonParty", "Dungeon Party", "Each party member's class and level from the tab list");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            boolean header = false;
            for (String line : SkyBlock.tab()) {
                Matcher m = MEMBER.matcher(line);
                if (m.find()) {
                    if (!header) {
                        out.add("§cParty");
                        header = true;
                    }
                    out.add("§7 " + m.group(1) + " §f" + m.group(2) + (m.group(3) == null ? "" : m.group(3)));
                }
            }
        }
    }

    /** Every run's floor, time and score, and your best per floor. */
    static final class DungeonLog extends SkyBlock.Feature {
        private final Map<String, String> best = new LinkedHashMap<>();
        private String floor = "";

        DungeonLog() {
            super("dungeonLog", "Dungeon Run Log", "Saves each run's floor, time and score; shows your best on the floor");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            Matcher m = match("\\(([FM][0-7])\\)", SkyBlock.area());
            if (m == null) {
                for (String line : SkyBlock.sidebar()) {
                    m = match("Catacombs \\(([FM][0-7])\\)", line);
                    if (m != null) {
                        break;
                    }
                }
            }
            if (m != null) {
                floor = m.group(1);
            }
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher m = match("Team Score: (\\d+) \\((S\\+|S|A|B|C|D)\\)", line);
            if (m == null) {
                return;
            }
            String time = SkyBlock.value("Time Elapsed:");
            String entry = m.group(1) + " " + m.group(2) + (time.isEmpty() ? "" : " in " + time);
            String key = floor.isEmpty() ? "?" : floor;
            append(minecraft, "uranium-dungeon-runs.txt", java.time.LocalDateTime.now().withNano(0) + " " + key + " "
                    + entry);
            String old = best.get(key);
            if (old == null || Integer.parseInt(old.split(" ")[0]) < Integer.parseInt(m.group(1))) {
                best.put(key, entry);
                say(minecraft, "New best on " + key + ": " + entry);
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            String pb = best.get(floor);
            if (pb != null) {
                out.add("§c" + floor + " best §f" + pb);
            }
        }
    }

    // ---------------------------------------------------------------- skills, mining, garden

    /** Skill XP per hour from the action bar, paused while you're idle. */
    static final class SkillRate extends SkyBlock.Feature {
        private static final Pattern GAIN = Pattern.compile("\\+([0-9,.]+) ([A-Z][a-z]+) \\(([^)]*)\\)");
        private String skill = "";
        private double gained;
        private long activeMs;
        private long lastGain = -1;
        private String lastText = "";
        private String progress = "";

        SkillRate() {
            super("skillRate", "Skill XP Rate", "XP per hour for the skill you're levelling; the clock stops while you're idle");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            String bar = SkyBlock.actionBar(minecraft);
            Matcher m = GAIN.matcher(bar);
            if (!m.find() || bar.equals(lastText)) {
                return;
            }
            lastText = bar;
            if (!m.group(2).equals(skill)) {
                skill = m.group(2);
                gained = 0;
                activeMs = 0;
                lastGain = -1;
            }
            gained += SkyBlock.number(m.group(1));
            if (lastGain >= 0) {
                activeMs += Math.min(now - lastGain, 15_000); // a pause over 15 s doesn't count
            }
            lastGain = now;
            progress = m.group(3);
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (!skill.isEmpty()) {
                out.add("§a" + skill + " §f" + perHour(gained, activeMs) + " §7" + progress);
            }
        }

        @Override
        void clear() {
            skill = "";
            gained = 0;
        }
    }

    /** Commissions with their progress; a banner when one is done. */
    static final class Commissions extends SkyBlock.Feature {
        private final Map<String, Boolean> done = new LinkedHashMap<>();

        Commissions() {
            super("commissions", "Commissions", "Your commissions and their progress; a banner when one is done");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            for (String line : SkyBlock.tabBlock("Commissions")) {
                String name = line.replaceAll(":.*", "").trim();
                boolean complete = line.contains("DONE") || line.contains("100%");
                Boolean before = done.put(name, complete);
                if (complete && Boolean.FALSE.equals(before)) {
                    SkyBlock.banner(minecraft, "Commission done: " + name, GOOD);
                }
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> block = SkyBlock.tabBlock("Commissions");
            if (block.isEmpty()) {
                return;
            }
            out.add("§9Commissions");
            for (String line : block) {
                out.add((line.contains("DONE") ? "§a " : "§7 ") + line);
            }
        }

        @Override
        void clear() {
            done.clear();
        }
    }

    /** Dwarven Mines and Crystal Hollows events from the tab list. */
    static final class MiningEvents extends SkyBlock.Feature {
        private String lastEvent = "";

        MiningEvents() {
            super("miningEvents", "Mining Events", "The running mining event and time left; a banner when a new one starts");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            List<String> event = SkyBlock.tabBlock("Event");
            String name = event.isEmpty() ? "" : event.get(0).replaceAll("\\d.*", "").trim();
            if (!name.isEmpty() && !name.equals(lastEvent)) {
                SkyBlock.banner(minecraft, name, 0x55FFFF);
            }
            lastEvent = name;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> event = SkyBlock.tabBlock("Event");
            if (!event.isEmpty()) {
                out.add("§bEvent §f" + String.join(" ", event));
            }
        }
    }

    /** Mithril, gemstone and glacite powder with the session's gain per hour. */
    static final class Powders extends SkyBlock.Feature {
        private final Map<String, Double> start = new LinkedHashMap<>();
        private long startMs = -1;

        Powders() {
            super("powders", "Powders", "Mithril, gemstone and glacite powder with gain per hour this session");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> block = SkyBlock.tabBlock("Powders");
            for (String line : block) {
                int colon = line.indexOf(':');
                if (colon < 0) {
                    continue;
                }
                String kind = line.substring(0, colon).trim();
                double value = SkyBlock.number(line.substring(colon + 1));
                if (Double.isNaN(value)) {
                    continue;
                }
                if (startMs < 0) {
                    startMs = now;
                }
                start.putIfAbsent(kind, value);
                out.add("§2" + kind + " §f" + SkyBlock.shortNumber(value) + " §7" + perHour(value - start.get(kind),
                        now - startMs));
            }
        }

        @Override
        void clear() {
            start.clear();
            startMs = -1;
        }
    }

    /** Garden visitors waiting and when the next comes. */
    static final class GardenVisitors extends SkyBlock.Feature {
        private int lastCount = -1;

        GardenVisitors() {
            super("visitors", "Garden Visitors", "Visitors waiting and the time to the next; a ding when the queue is full");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            String visitors = SkyBlock.value("Visitors:");
            Matcher m = match("\\((\\d+)\\)", visitors);
            int count = m == null ? -1 : Integer.parseInt(m.group(1));
            if (count >= 5 && lastCount >= 0 && lastCount < 5) {
                SkyBlock.banner(minecraft, "Visitor queue is full", WARN);
            }
            lastCount = count;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            String visitors = SkyBlock.value("Visitors:");
            String next = SkyBlock.value("Next Visitor:");
            if (!visitors.isEmpty() || !next.isEmpty()) {
                out.add("§aVisitors §f" + visitors + (next.isEmpty() ? "" : " §7next " + next));
            }
        }
    }

    /** Pests on the Garden and where they spawned. */
    static final class Pests extends SkyBlock.Feature {
        private String lastPlot = "";

        Pests() {
            super("pests", "Pests", "How many pests are on your Garden and the plot they spawned in");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher m = match("(?i)pests? (?:have|has) spawned in Plot\\s*-?\\s*(\\S+)", line);
            if (m != null) {
                lastPlot = m.group(1).replaceAll("[!.]", "");
                SkyBlock.banner(minecraft, "Pests in plot " + lastPlot, BAD);
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            Matcher count = null;
            for (String line : SkyBlock.sidebar()) {
                if (line.contains("ൠ")) {
                    count = match("x\\s*(\\d+)", line);
                }
            }
            if (count != null || !lastPlot.isEmpty()) {
                out.add("§2Pests §f" + (count == null ? "?" : count.group(1)) + (lastPlot.isEmpty() ? ""
                        : " §7last in plot " + lastPlot));
            }
        }

        @Override
        void clear() {
            lastPlot = "";
        }
    }

    // ---------------------------------------------------------------- coins

    /** Purse, bank, bits, motes, copper, gems on one line. */
    static final class Currencies extends SkyBlock.Feature {
        Currencies() {
            super("currencies", "Currency Line", "Purse, bits, motes, copper, north stars and gems on one small line");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            StringBuilder line = new StringBuilder();
            for (String[] c : new String[][] {{"Purse:", "§6"}, {"Piggy:", "§6"}, {"Bank:", "§6Bank "}, {"Bits:", "§bBits "},
                    {"Motes:", "§dMotes "}, {"Copper:", "§cCopper "}, {"North Stars:", "§fStars "}, {"Gems:", "§aGems "}}) {
                String value = SkyBlock.value(c[0]);
                double n = SkyBlock.number(value);
                if (!Double.isNaN(n)) {
                    line.append(line.isEmpty() ? "" : " ").append(c[1]).append(SkyBlock.shortNumber(n));
                }
            }
            if (!line.isEmpty()) {
                out.add(line.toString());
            }
        }
    }

    /** The purse read every few seconds, shared by the coin helpers. */
    private static double purse() {
        String value = SkyBlock.value("Purse:");
        if (value.isEmpty()) {
            value = SkyBlock.value("Piggy:");
        }
        return SkyBlock.number(value);
    }

    /** Coins per hour, and each purse change for a moment. */
    static final class CoinRate extends SkyBlock.Feature {
        private double first = Double.NaN;
        private double last = Double.NaN;
        private long firstMs;
        private String change = "";
        private long changeMs;

        CoinRate() {
            super("coinRate", "Coins Per Hour", "Coins gained per hour this session, and each purse change for a moment");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            double purse = purse();
            if (Double.isNaN(purse)) {
                return;
            }
            if (Double.isNaN(first)) {
                first = purse;
                firstMs = now;
            } else if (purse != last && !Double.isNaN(last)) {
                double d = purse - last;
                change = (d > 0 ? "§a+" : "§c") + SkyBlock.shortNumber(d);
                changeMs = now;
            }
            last = purse;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (!Double.isNaN(first)) {
                out.add("§6Coins §f" + perHour(last - first, now - firstMs) + (now - changeMs < 3000 ? " " + change : ""));
            }
        }

        @Override
        void clear() {
            first = last = Double.NaN;
        }
    }

    /** Where your coins went: each purse change put under what caused it. */
    static final class PurseStatement extends SkyBlock.Feature {
        private final Map<String, Double> causes = new LinkedHashMap<>();
        private double last = Double.NaN;
        private String recentCause = "";
        private long recentMs;

        PurseStatement() {
            super("purseStatement", "Purse Statement", "Coins in and out this session by cause (bazaar, auction, NPC, drops)");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.trim();
            String cause = t.startsWith("[Bazaar]") ? "Bazaar" : t.startsWith("[Auction]") || t.contains("Auction")
                    ? "Auction" : t.startsWith("You sold") || t.startsWith("You bought") ? "NPC shop"
                    : t.contains("DROP!") ? "Drops" : t.startsWith("Withdrawing") || t.startsWith("Depositing")
                    || t.contains("bank") ? "Bank" : null;
            if (cause != null) {
                recentCause = cause;
                recentMs = now;
            }
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            double purse = purse();
            if (Double.isNaN(purse)) {
                return;
            }
            if (!Double.isNaN(last) && purse != last) {
                String cause = now - recentMs < 4000 ? recentCause : "Other";
                causes.merge(cause, purse - last, Double::sum);
            }
            last = purse;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (causes.isEmpty()) {
                return;
            }
            out.add("§6Purse statement");
            for (var e : causes.entrySet()) {
                out.add("§7 " + e.getKey() + " " + (e.getValue() >= 0 ? "§a+" : "§c") + SkyBlock.shortNumber(e.getValue()));
            }
        }

        @Override
        void clear() {
            causes.clear();
            last = Double.NaN;
        }
    }

    /** Warns once you've spent more than your cap today. */
    static final class SpendWarning extends SkyBlock.Feature {
        private final Num cap = num("Daily cap (millions)", Num.value(50, 2000, 5, "M"));
        private double spent;
        private double last = Double.NaN;
        private boolean warned;
        private java.time.LocalDate day = java.time.LocalDate.now();

        SpendWarning() {
            super("spend", "Spend Warning", "Warns once your purse has gone down more than your cap today");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (!java.time.LocalDate.now().equals(day)) {
                day = java.time.LocalDate.now();
                spent = 0;
                warned = false;
            }
            double purse = purse();
            if (Double.isNaN(purse)) {
                return;
            }
            if (!Double.isNaN(last) && purse < last) {
                spent += last - purse;
            }
            last = purse;
            if (!warned && spent > cap.low() * 1e6) {
                warned = true;
                SkyBlock.banner(minecraft, "Spent " + SkyBlock.shortNumber(spent) + " today", BAD);
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (warned || spent >= cap.low() * 1e6 * 0.5) { // quiet until you're halfway to the cap
                out.add((warned ? "§c" : "§7") + "Spent today " + SkyBlock.shortNumber(spent) + " / " + cap.low() + "M");
            }
        }
    }

    /** When you reach a coin goal at your pace. */
    static final class CoinGoal extends SkyBlock.Feature {
        private final Num goal = num("Goal (millions)", Num.value(100, 5000, 10, "M"));
        private double first = Double.NaN;
        private long firstMs;

        CoinGoal() {
            super("coinGoal", "Coin Goal", "How long until your purse reaches your goal at this session's pace");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            double purse = purse();
            if (Double.isNaN(purse)) {
                return;
            }
            if (Double.isNaN(first)) {
                first = purse;
                firstMs = now;
            }
            if (goal.low() <= 0) {
                return; // no goal set
            }
            double target = goal.low() * 1e6;
            double rate = (purse - first) / Math.max(1, now - firstMs);
            String eta = purse >= target ? "§areached" : rate <= 0 || now - firstMs < 60_000 ? "§7measuring"
                    : "§f" + SkyBlock.clock((long) ((target - purse) / rate));
            out.add("§6Goal " + goal.low() + "M " + eta);
        }

        @Override
        void clear() {
            first = Double.NaN;
        }
    }

    // ---------------------------------------------------------------- you

    /** Your stats from the tab list. */
    static final class Stats extends SkyBlock.Feature {
        Stats() {
            super("stats", "Stats", "Your stats from the tab list on the panel");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> block = SkyBlock.tabBlock("Stats");
            if (!block.isEmpty()) {
                out.add("§eStats");
                for (String line : block) {
                    out.add("§7 " + line);
                }
            }
        }
    }

    /** Your pet, its level and XP; a warning with no held item. */
    static final class PetDisplay extends SkyBlock.Feature {
        PetDisplay() {
            super("pet", "Pet Display", "Your active pet, level and progress from the tab list");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            List<String> block = SkyBlock.tabBlock("Pet");
            if (!block.isEmpty()) {
                out.add("§dPet §f" + String.join(" §7", block));
            }
        }
    }

    /** Ability cooldowns, from the item lore and the action bar. */
    static final class Cooldowns extends SkyBlock.Feature {
        private final Map<String, Long> ready = new LinkedHashMap<>();
        private String lastBar = "";

        Cooldowns() {
            super("cooldowns", "Ability Cooldowns", "Every ability cooldown you have running; a ding when one is ready");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            String bar = SkyBlock.actionBar(minecraft);
            if (!bar.equals(lastBar)) {
                lastBar = bar;
                Matcher m = match("\\(([A-Z][A-Za-z ]+)\\)", bar);
                if (m != null && minecraft.player != null) {
                    long cd = -1;
                    for (String line : SkyBlock.lore(minecraft.player.getMainHandItem())) {
                        if (line.startsWith("Cooldown:")) {
                            cd = SkyBlock.duration(line.replace("Cooldown:", "").trim());
                        }
                    }
                    if (cd > 0 && !ready.containsKey(m.group(1))) {
                        ready.put(m.group(1), now + cd);
                    }
                }
            }
            ready.entrySet().removeIf(e -> {
                if (e.getValue() <= now) {
                    minecraft.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_BELL.value(), 0.5f, 2f);
                    return true;
                }
                return false;
            });
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            ready.entrySet().stream().sorted(Map.Entry.comparingByValue()).forEach(e -> out.add("§b" + e.getKey() + " §f"
                    + String.format(Locale.ROOT, "%.1fs", (e.getValue() - now) / 1000.0)));
        }

        @Override
        void clear() {
            ready.clear();
        }
    }

    // ---------------------------------------------------------------- timers from menus

    /** Forge slots and when they finish, read when you open the Forge. */
    static final class ForgeTimers extends SkyBlock.Feature {
        ForgeTimers() {
            super("forge", "Forge Timers", "Open the Forge once: each slot's item and time left, and a banner when done");
        }

        @Override
        void onMenu(Minecraft minecraft, String title, List<ItemStack> items, long now) {
            if (!title.contains("Forge")) {
                return;
            }
            for (int slot = 0; slot < items.size(); slot++) {
                ItemStack item = items.get(slot);
                for (String line : SkyBlock.lore(item)) {
                    if (line.startsWith("Time Remaining") || line.startsWith("Time Left")) {
                        long left = SkyBlock.duration(line);
                        if (left > 0) {
                            SkyBlock.timer("forge" + slot, "Forge: " + SkyBlock.name(item), now + left);
                        }
                    }
                }
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            SkyBlock.TIMERS.entrySet().stream().filter(e -> e.getKey().startsWith("forge"))
                    .sorted((a, b) -> Long.compare(a.getValue().endMs(), b.getValue().endMs())).forEach(e -> {
                        long left = e.getValue().endMs() - now;
                        out.add("§c⚒ §f" + e.getValue().label().replace("Forge: ", "") + " "
                                + (left <= 0 ? "§aready" : "§7" + SkyBlock.clock(left)));
                    });
        }
    }

    /** Your auctions and when they end, read from Manage Auctions. */
    static final class AuctionTimers extends SkyBlock.Feature {
        AuctionTimers() {
            super("auctions", "Auction Timers", "Open Manage Auctions once: when each of your auctions ends");
        }

        @Override
        void onMenu(Minecraft minecraft, String title, List<ItemStack> items, long now) {
            if (!title.contains("Auctions") && !title.contains("Auction View")) {
                return;
            }
            for (ItemStack item : items) {
                for (String line : SkyBlock.lore(item)) {
                    if (line.startsWith("Ends in")) {
                        long left = SkyBlock.duration(line);
                        if (left > 0) {
                            SkyBlock.timer("ah" + SkyBlock.name(item), "Auction: " + SkyBlock.name(item), now + left);
                        }
                    }
                }
            }
        }
    }

    /** Every timer the helpers know, soonest first. */
    static final class Timeline extends SkyBlock.Feature {
        Timeline() {
            super("timeline", "Timeline", "Forge, auctions, cookie and your reminders in one list, soonest first");
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            SkyBlock.TIMERS.values().stream().filter(t -> t.endMs() > now - 300_000)
                    .sorted((a, b) -> Long.compare(a.endMs(), b.endMs())).limit(8).forEach(t -> out.add("§e⌚ §f"
                            + t.label() + " " + (t.endMs() <= now ? "§adone" : "§7" + SkyBlock.clock(t.endMs() - now))));
        }
    }

    // ---------------------------------------------------------------- chat-driven

    /** Bazaar orders filled and auctions sold or outbid. */
    static final class MarketAlerts extends SkyBlock.Feature {
        MarketAlerts() {
            super("market", "Bazaar & Auction Alerts", "A banner when an order fills, an auction sells or you're outbid");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.trim();
            Matcher m;
            if ((m = match("\\[Bazaar\\] Your (Buy Order|Sell Offer) for (.+?) was filled", t)) != null) {
                SkyBlock.banner(minecraft, m.group(1) + " filled: " + m.group(2), GOOD);
            } else if ((m = match("\\[Auction\\] (\\w+) bought (.+?) for ([0-9,]+) coins", t)) != null) {
                SkyBlock.banner(minecraft, "Sold " + m.group(2) + " for " + m.group(3), GOLD);
            } else if (t.startsWith("[Auction]") && t.contains("outbid you")) {
                SkyBlock.banner(minecraft, "Outbid!", BAD);
            }
        }
    }

    /** Finished trades written to a log. */
    static final class TradeLog extends SkyBlock.Feature {
        private List<String> lastTrade = List.of();

        TradeLog() {
            super("tradeLog", "Trade Log", "Writes each finished trade, with what was in the window, to a log file");
        }

        @Override
        void onMenu(Minecraft minecraft, String title, List<ItemStack> items, long now) {
            if (!title.startsWith("You ")) {
                return;
            }
            List<String> names = new ArrayList<>();
            for (ItemStack item : items) {
                String name = SkyBlock.name(item);
                if (!item.isEmpty() && !name.isBlank() && !name.contains("Trading") && !name.contains("Deal")) {
                    names.add(item.getCount() + "x " + name);
                }
            }
            lastTrade = names;
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher m = match("Trade completed with (?:\\[[^]]+\\] )?(\\w+)", line);
            if (m != null) {
                append(minecraft, "uranium-trades.txt", java.time.LocalDateTime.now().withNano(0) + " with " + m.group(1)
                        + ": " + String.join(", ", lastTrade));
                say(minecraft, "Trade with " + m.group(1) + " saved to config/uranium-trades.txt");
            }
        }
    }

    /** Deaths: how many, what killed you and where. */
    static final class Deaths extends SkyBlock.Feature {
        private int deaths;
        private String last = "";

        Deaths() {
            super("deaths", "Death Log", "How many times you died this session, the last cause and where");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher m = match("☠ You (?:were killed by (.+?)|died)\\.?$", line.trim());
            if (m != null) {
                deaths++;
                last = (m.group(1) == null ? "died" : m.group(1)) + (SkyBlock.area().isEmpty() ? "" : " in "
                        + SkyBlock.area());
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (deaths > 0) {
                out.add("§c☠ §f" + deaths + " §7" + last);
            }
        }

        @Override
        void clear() {
            deaths = 0;
            last = "";
        }
    }

    /** Casts reeled per hour, good catches and trophy fish. */
    static final class Fishing extends SkyBlock.Feature {
        private int reels;
        private int good;
        private int trophies;
        private long firstMs = -1;
        private boolean hooked;

        Fishing() {
            super("fishing", "Fishing Log", "Reels per hour, good and great catches, and trophy fish this session");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            boolean hook = minecraft.player != null && minecraft.player.fishing != null;
            if (hooked && !hook) {
                reels++;
                if (firstMs < 0) {
                    firstMs = now;
                }
            }
            hooked = hook;
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.trim();
            if (t.startsWith("GOOD CATCH!") || t.startsWith("GREAT CATCH!") || t.startsWith("OUTSTANDING CATCH!")) {
                good++;
            } else if (t.startsWith("TROPHY FISH!")) {
                trophies++;
                SkyBlock.banner(minecraft, t.replace("TROPHY FISH!", "").trim(), GOLD);
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (reels > 0) {
                out.add("§3Fishing §f" + reels + " §7(" + perHour(reels, now - firstMs) + ") §egood " + good
                        + " §6trophy " + trophies);
            }
        }

        @Override
        void clear() {
            reels = good = trophies = 0;
            firstMs = -1;
        }
    }

    /** How long a Kuudra run has taken. */
    static final class KuudraTimer extends SkyBlock.Feature {
        private long enteredMs = -1;
        private String lastRun = "";

        KuudraTimer() {
            super("kuudra", "Kuudra Run Timer", "Time in the current Kuudra run, and the last run's time");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            boolean in = SkyBlock.area().contains("Kuudra");
            if (in && enteredMs < 0) {
                enteredMs = now;
            } else if (!in && enteredMs >= 0) {
                lastRun = SkyBlock.clock(now - enteredMs);
                enteredMs = -1;
            }
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            if (line.trim().startsWith("KUUDRA DOWN!") && enteredMs >= 0) {
                lastRun = SkyBlock.clock(now - enteredMs);
                say(minecraft, "Kuudra down in " + lastRun);
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (enteredMs >= 0) {
                out.add("§4Kuudra §f" + SkyBlock.clock(now - enteredMs));
            } else if (!lastRun.isEmpty()) {
                out.add("§4Kuudra last §f" + lastRun);
            }
        }
    }

    /** Rift time left, red under a minute. */
    static final class RiftTime extends SkyBlock.Feature {
        private boolean warned;

        RiftTime() {
            super("rift", "Rift Time", "Your Rift time left from the sidebar, with a warning under a minute");
        }

        private static long left() {
            for (String line : SkyBlock.sidebar()) {
                if (line.contains("Left") && line.contains("ф")) {
                    return SkyBlock.duration(line);
                }
            }
            return -1;
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            long left = left();
            if (left > 0 && left < 60_000 && !warned) {
                warned = true;
                SkyBlock.banner(minecraft, "Rift time under a minute", BAD);
            } else if (left > 60_000) {
                warned = false;
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            long left = left();
            if (left >= 0) {
                out.add((left < 60_000 ? "§c" : "§d") + "Rift " + SkyBlock.clock(left));
            }
        }
    }

    /** Restarts, closing servers and limbo. */
    static final class ServerWarnings extends SkyBlock.Feature {
        ServerWarnings() {
            super("serverWarn", "Server Warnings", "A big banner when your server is restarting or closing");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.toLowerCase(Locale.ROOT);
            if (t.contains("server will restart") || t.contains("server closing") || t.contains("evacuating")
                    || t.contains("scheduled reboot") || t.contains("game update")) {
                SkyBlock.banner(minecraft, "Server restarting soon", BAD);
            } else if (t.contains("you were spawned in limbo") || t.contains("you are afk")) {
                SkyBlock.banner(minecraft, "You're in limbo", WARN);
            }
        }
    }

    /** Items waiting in your stash. */
    static final class Stash extends SkyBlock.Feature {
        private String stash = "";

        Stash() {
            super("stash", "Stash Reminder", "Shows how many items wait in your stash until you pick them up");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher m = match("You have (\\d[0-9,]*) (items?|materials?) stashed away", line);
            if (m != null) {
                stash = m.group(1) + " " + m.group(2);
            } else if (line.contains("You picked up") && line.contains("stash")) {
                stash = "";
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (!stash.isEmpty()) {
                out.add("§eStash §f" + stash + " §7(/pickupstash)");
            }
        }
    }

    /** How long you spent in each area. */
    static final class AreaTime extends SkyBlock.Feature {
        private final Map<String, Long> time = new LinkedHashMap<>();
        private String area = "";
        private long since;

        AreaTime() {
            super("areaTime", "Area Time", "How long you've spent in each area this session (top three)");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            String here = SkyBlock.area();
            if (!here.equals(area)) {
                if (!area.isEmpty()) {
                    time.merge(area, now - since, Long::sum);
                }
                area = here;
                since = now;
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            Map<String, Long> all = new LinkedHashMap<>(time);
            if (!area.isEmpty()) {
                all.merge(area, now - since, Long::sum);
            }
            all.entrySet().stream().sorted((a, b) -> Long.compare(b.getValue(), a.getValue())).limit(3)
                    .forEach(e -> out.add("§7" + e.getKey() + " §f" + SkyBlock.clock(e.getValue())));
        }

        @Override
        void clear() {
            time.clear();
            area = "";
        }
    }

    /** Countdown reminders you start from the menu. */
    static final class Reminders extends SkyBlock.Feature {
        Reminders() {
            super("reminders", "Reminders", "Start a 5, 15, 30 or 60 minute reminder; a banner and ding at zero");
        }

        @Override
        List<Modules.Row> rows() {
            List<Modules.Row> rows = new ArrayList<>();
            for (int minutes : new int[] {5, 15, 30, 60}) {
                rows.add(new Modules.Action(() -> "Remind me in " + minutes + " min", () -> SkyBlock.timer(
                        "reminder" + minutes, minutes + " min reminder", SkyBlock.nowMs() + minutes * 60_000L)));
            }
            return rows;
        }
    }

    /** On joining: which timers finished while you were away. */
    static final class LoginSummary extends SkyBlock.Feature {
        private boolean shown;

        LoginSummary() {
            super("loginSummary", "Login Summary", "When you join SkyBlock: which forge items, auctions and timers finished");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (shown) {
                return;
            }
            shown = true;
            Map<String, SkyBlock.Timer> saved = SkyBlock.savedTimers();
            List<String> done = new ArrayList<>();
            for (var e : saved.entrySet()) {
                SkyBlock.TIMERS.putIfAbsent(e.getKey(), e.getValue());
                if (e.getValue().endMs() <= now) {
                    done.add(e.getValue().label());
                }
            }
            if (!done.isEmpty()) {
                say(minecraft, "Finished while you were away: " + String.join(", ", done));
            }
        }

        @Override
        void clear() {
            shown = false;
        }
    }

    /** Your own chat rules: text in config/uranium-alerts.txt makes a banner. */
    static final class CustomAlerts extends SkyBlock.Feature {
        private List<String> rules;

        CustomAlerts() {
            super("customAlerts", "Custom Chat Alerts", "Each line in config/uranium-alerts.txt: chat containing it makes a banner");
        }

        private List<String> rules(Minecraft minecraft) {
            if (rules == null) {
                rules = new ArrayList<>();
                Path path = file(minecraft, "uranium-alerts.txt");
                try {
                    if (!Files.exists(path)) {
                        Files.writeString(path, "# One alert per line: any chat line containing it shows a banner.\n"
                                + "# Lines starting with # are ignored.\nDark Auction\n");
                    }
                    for (String line : Files.readAllLines(path)) {
                        if (!line.isBlank() && !line.startsWith("#")) {
                            rules.add(line.trim().toLowerCase(Locale.ROOT));
                        }
                    }
                } catch (IOException ignored) {
                    // no rules
                }
            }
            return rules;
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            String t = line.toLowerCase(Locale.ROOT);
            for (String rule : rules(minecraft)) {
                if (t.contains(rule)) {
                    SkyBlock.banner(minecraft, line.length() > 40 ? line.substring(0, 40) + "…" : line, 0x55FFFF);
                    return;
                }
            }
        }

        @Override
        void clear() {
            rules = null;
        }
    }

    // ---------------------------------------------------------------- chat display

    /** Hides spam from your chat (only on your screen): repeats, joins and leaves, separators. */
    static final class ChatCleaner extends SkyBlock.Feature {
        private static final Pattern NOISE = Pattern.compile("^(?:[-=▬━]{8,}|.*\\b(?:joined|left) the lobby!?|"
                + ".*\\[Sacks\\].*|Friend > \\w+ (?:joined|left)\\.|Guild > \\w+ (?:joined|left)\\.|"
                + "You are playing on profile:.*|Profile ID:.*)$");
        private final Map<String, GuiMessage> newest = new java.util.concurrent.ConcurrentHashMap<>();
        private boolean installed;

        ChatCleaner() {
            super("chatCleaner", "Chat Cleaner", "Hides repeated lines, join/leave spam, sack messages and separator lines");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (!installed) {
                installed = true;
                Mc.chat(minecraft).setVisibleMessageFilter(this::shows);
            }
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            newest.clear(); // rebuilt from the chat on the next refresh
            Mc.chat(minecraft).setVisibleMessageFilter(this::shows);
        }

        private boolean shows(GuiMessage message) {
            String text = SkyBlock.plain(message.content()).trim();
            if (NOISE.matcher(text).matches()) {
                return false;
            }
            GuiMessage first = newest.putIfAbsent(text, message);
            // Messages come newest first: an older copy of a line shown again is hidden.
            return first == null || first == message || Math.abs(first.addedTime() - message.addedTime()) > 20 * 60;
        }

        @Override
        void clear() {
            if (installed) {
                installed = false;
                try {
                    Mc.chat(Minecraft.getInstance()).setVisibleMessageFilter(message -> true);
                } catch (RuntimeException ignored) {
                    // no chat right now
                }
            }
            newest.clear();
        }
    }

    /** Warns when a clickable chat line would run something other than what it says. */
    static final class SuspiciousClicks extends SkyBlock.Feature {
        private GuiMessage lastChecked;

        SuspiciousClicks() {
            super("suspiciousClicks", "Suspicious Click Warning", "Warns when a clickable chat line runs a risky command or opens an odd link");
        }

        @SuppressWarnings("unchecked")
        @Override
        void tick(Minecraft minecraft, long now) {
            List<GuiMessage> messages;
            try {
                var field = net.minecraft.client.gui.components.ChatComponent.class.getDeclaredField("allMessages");
                field.setAccessible(true);
                messages = (List<GuiMessage>) field.get(Mc.chat(minecraft));
            } catch (ReflectiveOperationException | RuntimeException exception) {
                return;
            }
            for (int i = 0; i < Math.min(10, messages.size()); i++) {
                GuiMessage message = messages.get(i);
                if (message == lastChecked) {
                    break;
                }
                check(minecraft, message.content());
            }
            if (!messages.isEmpty()) {
                lastChecked = messages.get(0);
            }
        }

        private void check(Minecraft minecraft, Component content) {
            String visible = SkyBlock.plain(content).toLowerCase(Locale.ROOT);
            List<String> problems = new ArrayList<>();
            content.visit((Style style, String text) -> {
                ClickEvent click = style.getClickEvent();
                if (click instanceof ClickEvent.RunCommand run) {
                    String command = run.command().toLowerCase(Locale.ROOT);
                    String base = command.split(" ")[0];
                    if (base.matches("/?(coopadd|pay|trade|tip|gift|p|party|is|island|visit|ah|warp)")
                            && !visible.contains(command.replace("/", "").split(" ").length > 1
                            ? command.split(" ")[1] : base.replace("/", ""))) {
                        problems.add("runs " + command);
                    } else if (base.matches("/?coopadd")) {
                        problems.add("runs " + command + " (adds someone to your co-op!)");
                    }
                } else if (click instanceof ClickEvent.OpenUrl url) {
                    String host = url.uri().getHost() == null ? "" : url.uri().getHost().toLowerCase(Locale.ROOT);
                    if (!host.endsWith("hypixel.net") && !host.endsWith("youtube.com") && !host.endsWith("discord.gg")
                            && !visible.contains(host)) {
                        problems.add("opens " + host);
                    }
                }
                return java.util.Optional.empty();
            }, Style.EMPTY);
            if (!problems.isEmpty()) {
                Mc.chat(minecraft).addClientSystemMessage(Component.literal("[SB] ⚠ The line above "
                        + String.join(", ", problems) + ". Don't click it unless you trust it.").withColor(BAD));
            }
        }

        @Override
        void clear() {
            lastChecked = null;
        }
    }

    /** Points out lines with common scam wording. */
    static final class ScamPhrases extends SkyBlock.Feature {
        private static final Pattern SCAM = Pattern.compile("(?i)(free coins|giving away|giveaway.*(?:visit|coopadd)|"
                + "trade me first|you go first|lend me|borrow your|duping|dupe method|hypixel staff here|"
                + "verify your account|log ?in to claim|coopadd|double your coins|send .* and i.?ll send back)");

        ScamPhrases() {
            super("scamPhrases", "Scam Phrase Warning", "Points out chat lines with usual scam wording, with the trick explained");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher m = SCAM.matcher(line);
            if (m.find()) {
                String hit = m.group(1).toLowerCase(Locale.ROOT);
                String why = hit.contains("coopadd") ? "a co-op invite gives them your whole island and items"
                        : hit.contains("first") || hit.contains("lend") || hit.contains("borrow")
                        ? "they keep what you give and never pay back"
                        : hit.contains("verify") || hit.contains("log") ? "it's to steal your account"
                        : hit.contains("staff") ? "real staff never ask in chat" : "nobody gives coins away for free";
                Mc.chat(minecraft).addClientSystemMessage(Component.literal("[SB] ⚠ Looks like a scam: " + why + ".")
                        .withColor(WARN));
            }
        }
    }

    /** A ding when someone says your name, and what you missed. */
    static final class Mentions extends SkyBlock.Feature {
        static final Deque<String> MISSED = new ArrayDeque<>();

        Mentions() {
            super("mentions", "Mentions", "A ding when someone says your name; ?missed lists what they said");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            if (minecraft.player == null) {
                return;
            }
            String me = minecraft.player.getName().getString().toLowerCase(Locale.ROOT);
            String t = line.toLowerCase(Locale.ROOT);
            int colon = t.indexOf(':');
            if (colon > 0 && t.substring(colon).contains(me) && !t.substring(0, colon).contains(me)) {
                minecraft.player.playSound(net.minecraft.sounds.SoundEvents.EXPERIENCE_ORB_PICKUP, 0.7f, 1.2f);
                MISSED.addFirst(java.time.LocalTime.now().withNano(0) + " " + line.trim());
                while (MISSED.size() > 20) {
                    MISSED.removeLast();
                }
            }
        }
    }
}
