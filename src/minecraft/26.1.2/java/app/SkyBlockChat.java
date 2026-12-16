package app;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.network.chat.ClickEvent;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.HoverEvent;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/**
 * SkyBlock Chat Helper: type ?question in the normal chat box (?where is the dwarven mines,
 * ?how do i get a hyperion, ?what was the old meta) and it answers in your chat, on your
 * screen only. Nothing you type after ? is sent to the server.
 *
 * It answers like someone who has played since SkyBlock came out: what a thing is, where it
 * is, how to get or do it, and what it used to be. "?this" asks about the item in your
 * hand; "?where" or "?how" alone asks about the last thing you asked. Commands in an answer
 * (like /warp forge) can be clicked: they go into your chat box for you to send yourself.
 *
 * The knowledge comes with Uranium; you can add your own (same format) in
 * config/uranium-skyblock.txt, which is read on top and wins on the same keyword. Its
 * knowledge stops where Uranium's was written, so newer updates can make an answer wrong.
 */
final class SkyBlockChat {
    private static final String BUILT_IN = "/uranium/skyblock-knowledge.txt";
    private static final String OWN_FILE = "uranium-skyblock.txt";
    private static final Pattern COMMAND = Pattern.compile("/[a-z][a-z0-9_]*(?: [a-z0-9_]+)?");
    private static final int ACCENT = 0x39FF14;
    private static final int GREY = 0xA0A0A0;
    private static volatile boolean enabled;
    private static List<Entry> entries;
    private static Entry last;
    private static String lastIntent;
    private static long lastAskedMs;
    // Built from the knowledge on load: how rare each keyword word is, every keyword word,
    // and keyword phrases written without spaces ("seacreature" -> "sea creature").
    private static Map<String, Double> weights = Map.of();
    private static java.util.Set<String> vocabulary = java.util.Set.of();
    private static Map<String, String> joined = Map.of();
    /** Player shorthand folded into the words the knowledge uses. */
    private static final Map<String, String> SLANG = Map.ofEntries(
            Map.entry("bz", "bazaar"), Map.entry("ah", "auction house"), Map.entry("mp", "magical power"),
            Map.entry("coins", "money"), Map.entry("cash", "money"), Map.entry("coin", "money"),
            Map.entry("moneymaking", "money making"), Map.entry("make money", "money making"),
            Map.entry("dungeon", "catacombs"), Map.entry("dungeons", "catacombs"), Map.entry("lvl", "level"),
            Map.entry("lv", "level"), Map.entry("xp", "experience"), Map.entry("exp", "experience"),
            Map.entry("dmg", "damage"), Map.entry("str", "strength"), Map.entry("cc", "crit chance"),
            Map.entry("cd", "crit damage"), Map.entry("int", "intelligence"), Map.entry("def", "defense"),
            Map.entry("ehp", "effective health"), Map.entry("mf", "magic find"), Map.entry("ff", "farming fortune"),
            Map.entry("mf ", "magic find"), Map.entry("wep", "weapon"), Map.entry("weap", "weapon"),
            Map.entry("armour", "armor"), Map.entry("sword", "weapon"), Map.entry("swords", "weapon"),
            Map.entry("ench", "enchantment"), Map.entry("enchants", "enchantments"), Map.entry("acc", "accessory"),
            Map.entry("accs", "accessories"), Map.entry("talisman", "accessory"), Map.entry("talismans", "accessories"),
            Map.entry("talis", "accessory"), Map.entry("minion", "minions"), Map.entry("mins", "minions"),
            Map.entry("isle", "island"), Map.entry("ci", "crimson isle"), Map.entry("cookies", "booster cookie"),
            Map.entry("cookie", "booster cookie"), Map.entry("diana", "mythological ritual"));
    // The last "did you mean" list: ?1, ?2... picks from it.
    private static List<Entry> lastChoices = List.of();
    private static final String[] MONTHS = {"Early Spring", "Spring", "Late Spring", "Early Summer", "Summer",
            "Late Summer", "Early Autumn", "Autumn", "Late Autumn", "Early Winter", "Winter", "Late Winter"};
    // SkyBlock year 1 began here; a SkyBlock day is 20 real minutes, a month 31 days.
    private static final long SKYBLOCK_EPOCH_MS = 1_560_275_700_000L;
    private static final long DAY_MS = 20 * 60_000L;

    /** One thing it knows: the words people type for it and what to say. */
    record Entry(List<String> keys, Map<String, String> fields) {
        String name() {
            return keys.isEmpty() ? "?" : keys.get(0);
        }
    }

    private SkyBlockChat() {}

    /**
     * From the key listener: Enter in the chat box with ?text answers here instead of sending.
     * True when it took the press.
     */
    static boolean onChatEnter(Minecraft minecraft, int key) {
        if (!enabled || (key != GLFW.GLFW_KEY_ENTER && key != GLFW.GLFW_KEY_KP_ENTER)
                || !(Mc.screen(minecraft) instanceof ChatScreen screen)) {
            return false;
        }
        EditBox box = null;
        for (GuiEventListener child : screen.children()) {
            if (child instanceof EditBox edit) {
                box = edit;
            }
        }
        if (box == null) {
            return false;
        }
        String typed = box.getValue().trim();
        if (!typed.startsWith("?") || typed.startsWith("??")) {
            return false; // ?? sends a real question mark to the server
        }
        Mc.chat(minecraft).addRecentChat(typed);
        box.setValue("");
        Mc.setScreen(minecraft, null);
        try {
            answer(minecraft, typed.substring(1).trim());
        } catch (RuntimeException exception) {
            say(minecraft, Component.literal("Couldn't answer that: " + exception.getMessage()).withColor(GREY));
        }
        return true;
    }

    static void answer(Minecraft minecraft, String question) {
        List<Entry> all = entries();
        String q = normal(question);
        if (command(minecraft, question.trim(), q)) {
            return;
        }
        if (q.isEmpty() || q.equals("help")) {
            say(minecraft, title("SkyBlock helper").append(Component.literal(
                    " Ask anything: ?where is the forge, ?how to get aspect of the end, ?what is magical power, "
                            + "?this (the item in your hand), ?where / ?how (about the last answer), ?here, ?that (the last "
                            + "message), ?when (events), ?calc 1.5m*3, ?fee 25m, ?odds 1/400 mf 200 runs 300, "
                            + "?need x, x vs y, ?next, ?pace, ?coins, ?gear, ?pet, ?lever, ?why, ?wrong, ?missed, "
                            + "?teach x = y, ?forget x. "
                            + all.size() + " things known.").withColor(0xFFFFFF)));
            return;
        }
        // Rule-breaking asks get one calm line, never an answer.
        for (Object[] rule : RULES) {
            if (((Pattern) rule[0]).matcher(q).find()) {
                say(minecraft, title("Can't help with that").append(Component.literal(" " + rule[1]
                        + " It breaks Hypixel's rules and gets accounts banned.").withColor(0xFFFFFF)));
                return;
            }
        }
        String intent = intent(q);
        String topic = prepare(strip(q));
        // "and the helmet?" after "where do i get dragon armor": same kind of question, new topic.
        boolean fragment = intent.equals("what") && lastIntent != null
                && System.nanoTime() / 1_000_000 - lastAskedMs < 180_000
                && (q.matches("^(and|also|what about|how about|or|then|same for)\\b.*") || q.split(" ").length <= 3)
                && !q.startsWith("what is") && !q.startsWith("whats");
        if (fragment) {
            intent = lastIntent;
        }
        if (topic.equals("this") || topic.equals("it") && last == null || topic.contains("my item")
                || topic.contains("holding")) {
            ItemStack held = minecraft.player == null ? ItemStack.EMPTY : minecraft.player.getMainHandItem();
            topic = held.isEmpty() ? "" : normal(ChatFormatting.stripFormatting(held.getHoverName().getString()));
        }
        Entry best = null;
        List<Entry> close = new ArrayList<>();
        Map<Entry, Double> scores = new LinkedHashMap<>();
        double bestScore = 0;
        if (topic.isEmpty() || topic.equals("it") || topic.equals("that")) {
            best = last;
        } else {
            String key = learnKey(topic);
            Map<String, Integer> learned = learned().getOrDefault(key, Map.of());
            for (Entry entry : all) {
                double score = score(entry, topic);
                if (score > 0) {
                    // what you picked or turned down for these words before
                    int votes = Math.max(-3, Math.min(3, learned.getOrDefault(entry.name(), 0)));
                    score *= 1 + 0.2 * votes;
                    scores.put(entry, score);
                }
            }
            // A close call is settled by where you are and what you hold and wear.
            List<Double> ranked = scores.values().stream().sorted(java.util.Comparator.reverseOrder()).toList();
            if (ranked.size() > 1 && ranked.get(1) >= ranked.get(0) * 0.75 && ranked.get(0) < 100) {
                java.util.Set<String> context = contextWords(minecraft);
                for (var e : scores.entrySet()) {
                    int overlap = 0;
                    for (String k : e.getKey().keys()) {
                        for (String word : k.split(" ")) {
                            if (context.contains(word)) {
                                overlap++;
                            }
                        }
                    }
                    e.setValue(e.getValue() * (1 + 0.15 * Math.min(2, overlap)));
                }
            }
            for (var e : scores.entrySet()) {
                if (e.getValue() > bestScore) {
                    bestScore = e.getValue();
                    best = e.getKey();
                }
            }
            lastKey = key;
            // Asked the same thing again soon after: the first answer didn't help, so the next one.
            long nowMs = System.nanoTime() / 1_000_000;
            Repeat repeat = REPEATS.get(topic);
            if (repeat == null || nowMs - repeat.ms > 600_000) {
                repeat = new Repeat();
                REPEATS.put(topic, repeat);
            }
            repeat.count++;
            repeat.ms = nowMs;
            if (repeat.count >= 4) {
                return; // the same thing over and over: stay quiet
            }
            if (repeat.count >= 2 && best != null) {
                Entry next = null;
                double nextScore = 0;
                for (var e : scores.entrySet()) {
                    if (!repeat.shown.contains(e.getKey().name()) && e.getValue() > nextScore) {
                        nextScore = e.getValue();
                        next = e.getKey();
                    }
                }
                if (repeat.count == 3 || next == null || nextScore < 1.5) {
                    say(minecraft, title("Still stuck?").append(Component.literal(" I've shown "
                            + String.join(", ", repeat.shown) + ". Try ").withColor(0xFFFFFF)).append(wiki(topic)));
                    return;
                }
                say(minecraft, Component.literal("» Same question again, so here's the next closest. Wrong? ?wrong")
                        .withColor(GREY));
                best = next;
                bestScore = nextScore;
            }
            if (best != null) {
                repeat.shown.add(best.name());
            }
            // Another Hypixel game: say so instead of a stretched SkyBlock answer.
            String mode = otherMode(q);
            if (mode != null && bestScore < 100) {
                say(minecraft, title("That's " + mode).append(Component.literal(
                        " I only know SkyBlock. For " + mode + ", the Hypixel forums and wiki are your friend.")
                        .withColor(0xFFFFFF)));
                return;
            }
            double top = bestScore;
            scores.entrySet().stream().filter(e -> e.getValue() >= top * 0.8 && e.getValue() > 0)
                    .sorted((a, b) -> Double.compare(b.getValue(), a.getValue()))
                    .limit(4).forEach(e -> close.add(e.getKey()));
            close.remove(best);
            lastChoices = new ArrayList<>(close);
            if (bestScore < 1.5) {
                best = null;
            }
        }
        if (best == null) {
            if (OFF_TOPIC.matcher(q).find()) {
                say(minecraft, title("Off topic").append(Component.literal(" I only know Hypixel SkyBlock. "
                        + "?help shows what I can do.").withColor(0xFFFFFF)));
                return;
            }
            // Nothing sure: the closest topics as ?1 ?2, and a wiki search.
            List<Entry> near = scores.entrySet().stream().filter(e -> e.getValue() >= 0.6)
                    .sorted((a, b) -> Double.compare(b.getValue(), a.getValue())).limit(2).map(Map.Entry::getKey)
                    .toList();
            MutableComponent reply = title("Not sure").append(Component.literal(" No exact answer for \""
                    + question + "\". ").withColor(0xFFFFFF));
            if (!near.isEmpty()) {
                lastChoices = new ArrayList<>(near);
                reply.append(Component.literal("Maybe: ").withColor(0xFFFFFF));
                for (int i = 0; i < near.size(); i++) {
                    String name = (i + 1) + ". " + near.get(i).name();
                    reply.append(Component.literal(name).withStyle(Style.EMPTY.withColor(ACCENT)
                            .withClickEvent(new ClickEvent.SuggestCommand("?" + (i + 1)))));
                    reply.append(Component.literal(i < near.size() - 1 ? ", " : ". ").withColor(0xFFFFFF));
                }
            }
            reply.append(Component.literal("Or try ").withColor(0xFFFFFF)).append(wiki(topic));
            say(minecraft, reply);
            return;
        }
        last = best;
        if (!fragment) {
            lastIntent = intent;
        }
        lastAskedMs = System.nanoTime() / 1_000_000;
        say(minecraft, title(cap(best.name())));
        Map<String, String> f = best.fields();
        boolean any = false;
        if (intent.equals("where") && f.containsKey("where")) {
            line(minecraft, "Where", f.get("where"));
            any = true;
        } else if (intent.equals("how") && f.containsKey("how")) {
            line(minecraft, "How", f.get("how"));
            any = true;
        } else if (intent.equals("was") && f.containsKey("was")) {
            line(minecraft, "Back then", f.get("was"));
            any = true;
        }
        if (!any) {
            for (String field : List.of("what", "where", "how")) {
                if (f.containsKey(field)) {
                    line(minecraft, cap(field), f.get(field));
                }
            }
        }
        if (!intent.equals("was") && f.containsKey("was")) {
            say(minecraft, Component.literal("» Old-timer note: " + f.get("was")).withColor(GREY));
        }
        if (!close.isEmpty()) {
            MutableComponent more = Component.literal("» Or did you mean (?1, ?2...): ").withColor(GREY);
            for (int i = 0; i < close.size(); i++) {
                String name = (i + 1) + ". " + close.get(i).name();
                more.append(Component.literal(name).withStyle(Style.EMPTY.withColor(ACCENT)
                        .withClickEvent(new ClickEvent.SuggestCommand("?" + (i + 1)))
                        .withHoverEvent(new HoverEvent.ShowText(Component.literal("Click to ask about " + name)))));
                if (i < close.size() - 1) {
                    more.append(Component.literal(", ").withColor(GREY));
                }
            }
            say(minecraft, more);
        }
    }

    /** The helper's own commands; true if the question was one. */
    private static boolean command(Minecraft minecraft, String raw, String q) {
        String lower = raw.toLowerCase(Locale.ROOT);
        if (q.matches("[1-9]") && Integer.parseInt(q) <= lastChoices.size()) {
            Entry pick = lastChoices.get(Integer.parseInt(q) - 1);
            lastChoices = List.of();
            // learn: for these words, this one and not the first answer
            vote(lastKey, pick.name(), 1);
            if (last != null) {
                vote(lastKey, last.name(), -1);
            }
            String keep = lastKey;
            answer(minecraft, pick.name());
            lastKey = keep;
            return true;
        }
        if (q.equals("lever") || q.startsWith("what stat") || q.equals("stats advice")) {
            lever(minecraft);
            return true;
        }
        if (q.equals("pet") || q.equals("my pet") || q.startsWith("which pet should i")) {
            pet(minecraft, true);
            return true;
        }
        if (q.equals("pace") || q.equals("eta") || q.startsWith("how long to level")) {
            pace(minecraft);
            return true;
        }
        if (q.equals("why") || q.startsWith("why did my") || q.startsWith("why are my stats")) {
            why(minecraft);
            return true;
        }
        if (lower.startsWith("odds ")) {
            odds(minecraft, lower.substring(5));
            return true;
        }
        if (lower.equals("audit")) {
            say(minecraft, title("Knowledge check"));
            for (String line : audit(entries(), 8)) {
                say(minecraft, Component.literal("» " + line).withColor(0xFFFFFF));
            }
            return true;
        }
        Matcher needs = Pattern.compile("^(?:need |what do i need (?:before|for|to get|to unlock) |"
                + "requirements? (?:for )?|prereqs? (?:for )?)(.+)$").matcher(q);
        if (needs.find()) {
            need(minecraft, needs.group(1));
            return true;
        }
        Matcher versus = Pattern.compile("^(?:vs |compare )?(.+?)(?: vs | versus | or | compared to |, )(.+?)$").matcher(q);
        if (versus.find() && (q.contains(" vs ") || q.contains(" versus ") || q.contains(" or ")
                || q.contains(" compared to ") || q.startsWith("vs ") || q.startsWith("compare "))) {
            if (compare(minecraft, q, versus.group(1), versus.group(2))) {
                return true;
            }
        }
        if (q.equals("wrong") || q.equals("no") || q.equals("not that")) {
            if (last == null || lastKey == null) {
                say(minecraft, title("Hmm").append(Component.literal(" Nothing to correct yet.").withColor(0xFFFFFF)));
                return true;
            }
            vote(lastKey, last.name(), -1);
            REPEATS.clear();
            say(minecraft, Component.literal("» Noted, I won't answer that with " + last.name() + " again.")
                    .withColor(GREY));
            if (!lastChoices.isEmpty()) {
                Entry next = lastChoices.get(0);
                vote(lastKey, next.name(), 1);
                String keep = lastKey;
                answer(minecraft, next.name());
                lastKey = keep;
            }
            return true;
        }
        if (q.equals("next") || q.startsWith("what should i do") || q.equals("what next") || q.equals("progress")) {
            next(minecraft);
            return true;
        }
        if (q.equals("coins") || q.startsWith("how much am i making") || q.equals("money rate")) {
            coins(minecraft);
            return true;
        }
        if (q.equals("gear") || q.equals("my armor") || q.equals("my set") || q.startsWith("what should i wear")) {
            gear(minecraft);
            return true;
        }
        if (q.equals("here") || q.equals("where am i")) {
            String area = SkyBlock.area();
            if (area.isEmpty()) {
                say(minecraft, title("Here").append(Component.literal(" Can't tell where you are (no area on the sidebar).")
                        .withColor(0xFFFFFF)));
            } else {
                answer(minecraft, area);
            }
            return true;
        }
        if (q.equals("that") || q.equals("explain that") || q.equals("what was that")) {
            String line = lastServerLine(minecraft);
            if (line.isEmpty()) {
                say(minecraft, title("That").append(Component.literal(" No recent server message to explain.")
                        .withColor(0xFFFFFF)));
            } else {
                say(minecraft, Component.literal("» About: " + line).withColor(GREY));
                answer(minecraft, line);
            }
            return true;
        }
        if (q.equals("missed")) {
            say(minecraft, title("Mentions"));
            if (SkyBlockFeatures.Mentions.MISSED.isEmpty()) {
                say(minecraft, Component.literal("» Nobody said your name (turn on Mentions to keep track).").withColor(GREY));
            }
            for (String line : SkyBlockFeatures.Mentions.MISSED) {
                say(minecraft, Component.literal("» " + line).withColor(0xFFFFFF));
            }
            return true;
        }
        if (q.equals("when") || q.equals("events") || q.equals("calendar") || q.equals("date")) {
            calendar(minecraft);
            return true;
        }
        if (lower.startsWith("calc ") || lower.startsWith("=")) {
            String expression = raw.substring(lower.startsWith("=") ? 1 : 5).trim();
            try {
                double value = new Calc(expression).parse();
                say(minecraft, title("= " + SkyBlock.shortNumber(value)).append(Component.literal(
                        String.format(Locale.ROOT, "  (%,.2f)", value)).withColor(GREY)));
            } catch (RuntimeException exception) {
                say(minecraft, title("Calc").append(Component.literal(" Couldn't work out \"" + expression
                        + "\". Use + - * / ( ) and k, m, b like 1.5m*3.").withColor(0xFFFFFF)));
            }
            return true;
        }
        if (lower.startsWith("fee ") || lower.startsWith("tax ")) {
            double price = Double.NaN;
            try {
                price = new Calc(raw.substring(4).trim()).parse();
            } catch (RuntimeException ignored) {
                // shown below
            }
            if (Double.isNaN(price) || price <= 0) {
                say(minecraft, title("Fee").append(Component.literal(" Give a price, like ?fee 25m").withColor(0xFFFFFF)));
                return true;
            }
            double listing = price * (price < 10e6 ? 0.01 : price < 100e6 ? 0.02 : 0.025);
            double claim = price > 1e6 ? price * 0.01 : 0;
            double bazaar = price * 0.0125;
            say(minecraft, title("Fees on " + SkyBlock.shortNumber(price)));
            say(minecraft, Component.literal("» Auction (BIN): listing ~" + SkyBlock.shortNumber(listing) + " + claim tax ~"
                    + SkyBlock.shortNumber(claim) + " = you keep ~" + SkyBlock.shortNumber(price - listing - claim))
                    .withColor(0xFFFFFF));
            say(minecraft, Component.literal("» Bazaar sell: tax ~" + SkyBlock.shortNumber(bazaar) + " (1.25%, less with "
                    + "the right mayor or upgrades) = ~" + SkyBlock.shortNumber(price - bazaar)).withColor(0xFFFFFF));
            say(minecraft, Component.literal("» Fee rules change now and then; this is how they were last I knew.")
                    .withColor(GREY));
            return true;
        }
        if (lower.startsWith("teach ")) {
            int eq = raw.indexOf('=');
            if (eq < 0) {
                say(minecraft, title("Teach").append(Component.literal(" Like this: ?teach my farm = plot 3, take /warp garden")
                        .withColor(0xFFFFFF)));
                return true;
            }
            String key = raw.substring(6, eq).trim();
            String text = raw.substring(eq + 1).trim();
            teach(minecraft, "k: " + key + System.lineSeparator() + "what: " + text);
            say(minecraft, title("Got it").append(Component.literal(" Ask ?" + key + " any time.").withColor(0xFFFFFF)));
            return true;
        }
        if (lower.startsWith("forget ")) {
            String key = normal(raw.substring(7));
            boolean gone = forget(minecraft, key);
            say(minecraft, title(gone ? "Forgotten" : "Hmm").append(Component.literal(gone ? " " + key
                    : " Only things you taught can be forgotten.").withColor(0xFFFFFF)));
            return true;
        }
        return false;
    }

    // ---- tricky questions ----

    private static final Object[][] RULES = {
            {Pattern.compile("\\b(dup(e|es|ing|ed)|duplicat\\w*)\\b"), "Duping isn't something I'll explain."},
            {Pattern.compile("\\b(make|get|download|script|set ?up|best|use|code|write)\\b.*\\b(macro|macros|auto ?clicker"
                    + "|afk (bot|script)|farming script|bot)\\b|\\b(macro|auto ?clicker)\\b.*\\b(make|get|download|setup|"
                    + "set up|code|write|undetect\\w*)\\b"), "Macros and auto-clickers are off the table."},
            {Pattern.compile("\\b(sell|buy|rent|trade)\\w* .*\\baccounts?\\b"), "Account trading isn't allowed."},
            {Pattern.compile("(real money|irl money|paypal|cash ?app|venmo|\\$\\d+).*\\bcoins?\\b|\\bcoins?\\b.*"
                    + "(real money|irl money|paypal|cash ?app|venmo|\\$\\d+)"), "Coins for real money (IRL trading) "
                    + "isn't allowed."},
            {Pattern.compile("\\b(hacked client|killaura|x ?ray|xray|esp hack|bypass\\w*|ban evasion|evade (a )?ban|"
                    + "undetected|anticheat|watchdog bypass)\\b"), "Cheats and getting around bans aren't something I help with."}};

    private static final Pattern OFF_TOPIC = Pattern.compile("\\b(homework|essay|weather|forecast|football|soccer|"
            + "nba|nfl|lyrics|recipe for|president|election day|stock market|crypto|bitcoin|python|javascript|"
            + "math homework|girlfriend|boyfriend)\\b");

    private static final String[][] MODES = {{"bedwars", "Bed Wars"}, {"bed wars", "Bed Wars"}, {"skywars", "SkyWars"},
            {"sky wars", "SkyWars"}, {"duels", "Duels"}, {"murder mystery", "Murder Mystery"},
            {"build battle", "Build Battle"}, {"mega walls", "Mega Walls"}, {"megawalls", "Mega Walls"},
            {"arcade", "Arcade"}, {"tnt run", "TNT Games"}, {"tnt games", "TNT Games"}, {"uhc champions", "UHC"},
            {"blitz", "Blitz SG"}, {"the pit", "The Pit"}, {"hypixel pit", "The Pit"}, {"housing", "Housing"},
            {"wool wars", "Wool Wars"}, {"cops and crims", "Cops and Crims"}, {"smash heroes", "Smash Heroes"}};

    /** Another Hypixel game named in the question, or null. */
    private static String otherMode(String q) {
        String padded = " " + q + " ";
        for (String[] mode : MODES) {
            if (padded.contains(" " + mode[0] + " ") && !padded.contains(" skyblock ")) {
                return mode[1];
            }
        }
        return null;
    }

    /** A clickable /wiki search for these words (goes in your chat box to send yourself). */
    private static Component wiki(String topic) {
        String words = String.join(" ", java.util.Arrays.stream(topic.split(" ")).filter(w -> !w.isEmpty())
                .limit(3).toList());
        String command = "/wiki " + words;
        return Component.literal(command).withStyle(Style.EMPTY.withColor(0x55FFFF).withUnderlined(true)
                .withClickEvent(new ClickEvent.SuggestCommand(command)));
    }

    private static final class Repeat {
        int count;
        long ms;
        final java.util.LinkedHashSet<String> shown = new java.util.LinkedHashSet<>();
    }

    private static final Map<String, Repeat> REPEATS = new java.util.HashMap<>();

    // ---- matching without the extras (for vs, need, audit) ----

    /** The best entry for these words, or null. */
    static Entry match(List<Entry> all, String question) {
        String topic = prepare(strip(normal(question)));
        if (topic.isEmpty()) {
            return null;
        }
        Entry best = null;
        double bestScore = 1.5;
        for (Entry entry : all) {
            double s = score(entry, topic);
            if (s > bestScore) {
                bestScore = s;
                best = entry;
            }
        }
        return best;
    }

    /** "x vs y": the same field of both, one under the other. False if it isn't two things. */
    private static boolean compare(Minecraft minecraft, String q, String a, String b) {
        String side = a.replaceAll("^(which is |whats |what is |is )?(better |best )?", "").trim();
        Entry first = match(entries(), side);
        Entry second = match(entries(), b.replaceAll("\\b(better|best)\\b", "").trim());
        if (first == null || second == null || first == second) {
            return false;
        }
        String intent = intent(q);
        String field = intent.equals("what") ? "what" : intent;
        say(minecraft, title(cap(first.name()) + " vs " + cap(second.name())));
        for (Entry entry : List.of(first, second)) {
            String text = entry.fields().getOrDefault(field, entry.fields().getOrDefault("what", "-"));
            line(minecraft, cap(entry.name()), text);
        }
        say(minecraft, Component.literal("» Which is better depends on your stage and budget: ?next and ?gear "
                + "look at yours.").withColor(GREY));
        last = second;
        return true;
    }

    /** ?need x: what to do before it, from need: lines, up to three steps back. */
    private static void need(Minecraft minecraft, String what) {
        Entry target = match(entries(), what);
        if (target == null) {
            say(minecraft, title("Hmm").append(Component.literal(" Don't know " + what + ".").withColor(0xFFFFFF)));
            return;
        }
        say(minecraft, title("Before " + cap(target.name())));
        List<Entry> chain = new ArrayList<>();
        java.util.Set<Entry> seen = new java.util.HashSet<>();
        walk(target, chain, seen, 0);
        if (chain.isEmpty()) {
            String how = target.fields().get("how");
            line(minecraft, "How", how != null ? how : target.fields().getOrDefault("what", "-"));
            return;
        }
        int step = 1;
        for (int i = chain.size() - 1; i >= 0; i--) {
            Entry e = chain.get(i);
            say(minecraft, Component.literal("» " + step++ + ") ").withColor(ACCENT).append(Component.literal(
                    cap(e.name())).withStyle(Style.EMPTY.withColor(0x55FFFF).withClickEvent(new ClickEvent.SuggestCommand(
                    "?" + e.name())))).append(Component.literal(" - " + shorten(e.fields().getOrDefault("what", ""), 90))
                    .withColor(0xFFFFFF)));
        }
        last = target;
    }

    private static void walk(Entry entry, List<Entry> chain, java.util.Set<Entry> seen, int depth) {
        String need = entry.fields().get("need");
        if (need == null || depth >= 3 || !seen.add(entry)) {
            return;
        }
        for (String part : need.split(",")) {
            Entry before = match(entries(), part.trim());
            if (before != null && before != entry && !chain.contains(before)) {
                chain.add(before);
                walk(before, chain, seen, depth + 1);
            }
        }
    }

    private static String shorten(String text, int max) {
        return text.length() <= max ? text : text.substring(0, text.lastIndexOf(' ', max - 1) + 1) + "...";
    }

    /** ?odds 1/400 mf 250 runs 50: what a drop chance means in runs. */
    private static void odds(Minecraft minecraft, String text) {
        Matcher fraction = Pattern.compile("1\\s*/\\s*([0-9.,]+[km]?)").matcher(text);
        Matcher percent = Pattern.compile("([0-9.]+)\\s*%").matcher(text);
        Matcher mf = Pattern.compile("mf\\s*([0-9.]+)").matcher(text);
        Matcher runs = Pattern.compile("(?:runs?|tries|kills?|done)\\s*([0-9,]+)").matcher(text);
        double p;
        if (fraction.find()) {
            p = 1 / SkyBlock.number(fraction.group(1));
        } else if (percent.find()) {
            p = Double.parseDouble(percent.group(1)) / 100;
        } else {
            say(minecraft, title("Odds").append(Component.literal(" Like this: ?odds 1/400 mf 250 runs 600")
                    .withColor(0xFFFFFF)));
            return;
        }
        if (mf.find()) {
            p = Math.min(1, p * (1 + Double.parseDouble(mf.group(1)) / 100));
        }
        if (!(p > 0) || p > 1) {
            say(minecraft, title("Odds").append(Component.literal(" That chance doesn't make sense.").withColor(0xFFFFFF)));
            return;
        }
        double chance = p;
        java.util.function.DoubleUnaryOperator runsFor = c -> chance >= 1 ? 1
                : Math.ceil(Math.log(1 - c) / Math.log(1 - chance));
        say(minecraft, title(String.format(Locale.ROOT, "1 in %,.0f", 1 / p)));
        say(minecraft, Component.literal(String.format(Locale.ROOT,
                "» On average one drop every %,.0f tries. Half of players have it by %,.0f, 90%% by %,.0f, "
                        + "99%% by %,.0f.", 1 / p, runsFor.applyAsDouble(0.5), runsFor.applyAsDouble(0.9),
                runsFor.applyAsDouble(0.99))).withColor(0xFFFFFF));
        if (runs.find()) {
            int n = Integer.parseInt(runs.group(1).replace(",", ""));
            double had = 1 - Math.pow(1 - p, n);
            say(minecraft, Component.literal(String.format(Locale.ROOT,
                    "» After %,d tries, %.0f%% of players would have it by now, so you're %s. The next try is still "
                            + "1 in %,.0f: past bad luck doesn't carry over.", n, had * 100,
                    had > 0.9 ? "unlucky" : had > 0.6 ? "a bit unlucky" : "about normal", 1 / p)).withColor(0xFFFFFF));
        }
        say(minecraft, Component.literal("» Magic find doesn't boost every drop (most RNG meter drops, "
                + "some boss loot). Check the drop's lore.").withColor(GREY));
    }

    /** Knowledge check: keywords that lead to another entry, and keywords two entries share. */
    static List<String> audit(List<Entry> all, int max) {
        List<String> out = new ArrayList<>();
        Map<String, List<Entry>> owners = new java.util.HashMap<>();
        int wrong = 0;
        List<String> examples = new ArrayList<>();
        for (Entry entry : all) {
            for (String key : entry.keys()) {
                owners.computeIfAbsent(key, k -> new ArrayList<>()).add(entry);
            }
            Entry hit = match(all, entry.name());
            if (hit != entry) {
                wrong++;
                if (examples.size() < max) {
                    examples.add("\"" + entry.name() + "\" finds " + (hit == null ? "nothing" : hit.name()));
                }
            }
        }
        long shared = owners.values().stream().filter(l -> l.size() > 1).count();
        out.add(all.size() + " entries: " + wrong + " can't be found by their own name, " + shared
                + " keywords are used by two or more entries.");
        out.addAll(examples);
        owners.entrySet().stream().filter(e -> e.getValue().size() > 1).limit(Math.max(0, max - examples.size()))
                .forEach(e -> out.add("\"" + e.getKey() + "\" is in " + e.getValue().stream().map(Entry::name)
                        .collect(java.util.stream.Collectors.joining(", "))));
        return out;
    }

    // ---- learning from your picks ----

    private static String lastKey;
    private static Map<String, Map<String, Integer>> learned;

    /** The question's own words, sorted, as the key picks are remembered under. */
    private static String learnKey(String topic) {
        return java.util.Arrays.stream(topic.split(" ")).filter(w -> !w.isEmpty()).sorted()
                .collect(java.util.stream.Collectors.joining(" "));
    }

    private static Path learnedFile() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("uranium-skyblock-learned.properties");
    }

    private static synchronized Map<String, Map<String, Integer>> learned() {
        if (learned == null) {
            learned = new java.util.HashMap<>();
            java.util.Properties file = new java.util.Properties();
            try {
                if (Files.isRegularFile(learnedFile())) {
                    try (var in = Files.newBufferedReader(learnedFile(), StandardCharsets.UTF_8)) {
                        file.load(in);
                    }
                }
            } catch (IOException | RuntimeException ignored) {
                // nothing learned yet
            }
            for (String name : file.stringPropertyNames()) {
                int bar = name.indexOf('|');
                if (bar > 0) {
                    try {
                        learned.computeIfAbsent(name.substring(0, bar), k -> new java.util.HashMap<>())
                                .put(name.substring(bar + 1), Integer.parseInt(file.getProperty(name)));
                    } catch (NumberFormatException ignored) {
                        // skip a broken line
                    }
                }
            }
        }
        return learned;
    }

    private static synchronized void vote(String key, String entry, int amount) {
        if (key == null || key.isEmpty()) {
            return;
        }
        learned().computeIfAbsent(key, k -> new java.util.HashMap<>()).merge(entry, amount, Integer::sum);
        java.util.Properties file = new java.util.Properties();
        for (var e : learned.entrySet()) {
            for (var v : e.getValue().entrySet()) {
                file.setProperty(e.getKey() + "|" + v.getKey(), String.valueOf(v.getValue()));
            }
        }
        try (var out = Files.newBufferedWriter(learnedFile(), StandardCharsets.UTF_8)) {
            file.store(out, "What the SkyBlock helper learned from your ?1 ?2 picks and ?wrong");
        } catch (IOException ignored) {
            // kept for this session only
        }
    }

    // ---- what it can see about you ----

    /** Words for where you are, what you hold and what you wear. */
    private static java.util.Set<String> contextWords(Minecraft minecraft) {
        java.util.Set<String> words = new java.util.HashSet<>();
        for (String word : normal(SkyBlock.area()).split(" ")) {
            words.add(word);
        }
        if (minecraft.player != null) {
            List<ItemStack> items = new ArrayList<>();
            items.add(minecraft.player.getMainHandItem());
            for (var slot : new net.minecraft.world.entity.EquipmentSlot[] {net.minecraft.world.entity.EquipmentSlot.HEAD,
                    net.minecraft.world.entity.EquipmentSlot.CHEST, net.minecraft.world.entity.EquipmentSlot.LEGS,
                    net.minecraft.world.entity.EquipmentSlot.FEET}) {
                items.add(minecraft.player.getItemBySlot(slot));
            }
            for (ItemStack item : items) {
                for (String word : normal(SkyBlock.name(item)).split(" ")) {
                    if (word.length() > 2) {
                        words.add(word);
                    }
                }
            }
        }
        words.remove("");
        return words;
    }

    private static final Pattern SKILL = Pattern.compile("([A-Z][a-z]+) (\\d+): ([0-9.]+)%");

    /** ?next: the skills closest to their next level, and the one lagging behind. */
    private static void next(Minecraft minecraft) {
        Map<String, double[]> skills = new LinkedHashMap<>();
        for (String line : SkyBlock.tab()) {
            Matcher m = SKILL.matcher(line);
            if (m.find()) {
                skills.put(m.group(1), new double[] {Integer.parseInt(m.group(2)), Double.parseDouble(m.group(3))});
            }
        }
        say(minecraft, title("What next"));
        if (skills.isEmpty()) {
            say(minecraft, Component.literal("» I can't see your skills: turn on the Skills widget in your tab list "
                    + "(/tablist), then ask again.").withColor(0xFFFFFF));
            return;
        }
        skills.entrySet().stream().sorted((a, b) -> Double.compare(b.getValue()[1], a.getValue()[1])).limit(2)
                .forEach(e -> say(minecraft, Component.literal(String.format(Locale.ROOT,
                        "» %s %d is %.0f%% of the way to %d: a quick level.", e.getKey(), (int) e.getValue()[0],
                        e.getValue()[1], (int) e.getValue()[0] + 1)).withColor(0xFFFFFF)));
        double average = skills.values().stream().mapToDouble(v -> v[0]).average().orElse(0);
        skills.entrySet().stream().min((a, b) -> Double.compare(a.getValue()[0], b.getValue()[0]))
                .filter(e -> e.getValue()[0] <= average - 8).ifPresent(e -> say(minecraft, Component.literal(
                        String.format(Locale.ROOT, "» %s %d is well behind your average (%.0f): skill average "
                                + "counts every skill, so it's the cheapest gain.", e.getKey(), (int) e.getValue()[0],
                                average)).withColor(0xFFFFFF)));
    }

    // ---- ?coins ----

    private static double coinsFirst = Double.NaN;
    private static double coinsLast = Double.NaN;
    private static double coinsEarned;
    private static double coinsLumps;
    private static double coinsSpent;
    private static long coinsActiveMs;
    private static long coinsLastChangeMs;
    private static long coinsLastSampleMs;
    private static final Map<String, double[]> COINS_BY_AREA = new LinkedHashMap<>();

    /** Once a second: the purse, so ?coins can tell what you're making. */
    static void tick(Minecraft minecraft) {
        if (!enabled) {
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        if (now - coinsLastSampleMs < 1000) {
            return;
        }
        long step = coinsLastSampleMs == 0 ? 0 : now - coinsLastSampleMs;
        coinsLastSampleMs = now;
        sampleSkills(now);
        if (now - lastSnapshotMs >= 60_000) {
            lastSnapshotMs = now;
            SNAPSHOTS.addLast(snapshot(minecraft, now));
            while (SNAPSHOTS.size() > 16) {
                SNAPSHOTS.removeFirst();
            }
        }
        String text = SkyBlock.value("Purse:");
        if (text.isEmpty()) {
            text = SkyBlock.value("Piggy:");
        }
        double purse = SkyBlock.number(text);
        if (Double.isNaN(purse)) {
            return;
        }
        if (Double.isNaN(coinsFirst)) {
            coinsFirst = purse;
            coinsLast = purse;
            return;
        }
        double delta = purse - coinsLast;
        coinsLast = purse;
        String area = SkyBlock.area().isEmpty() ? "?" : SkyBlock.area();
        if (delta != 0) {
            coinsLastChangeMs = now;
        }
        if (delta > 1e6) {
            coinsLumps += delta;
        } else if (delta > 0) {
            coinsEarned += delta;
            COINS_BY_AREA.computeIfAbsent(area, k -> new double[2])[1] += delta;
        } else if (delta < 0) {
            coinsSpent -= delta;
        }
        if (now - coinsLastChangeMs < 300_000) {
            coinsActiveMs += step;
            COINS_BY_AREA.computeIfAbsent(area, k -> new double[2])[0] += step;
        }
    }

    private static void coins(Minecraft minecraft) {
        say(minecraft, title("Coins this session"));
        if (Double.isNaN(coinsFirst)) {
            say(minecraft, Component.literal("» Nothing yet: I watch your purse while the Chat Helper is on.")
                    .withColor(0xFFFFFF));
            return;
        }
        double hours = Math.max(1, coinsActiveMs) / 3_600_000.0;
        say(minecraft, Component.literal("» Earned " + SkyBlock.shortNumber(coinsEarned) + " in "
                + SkyBlock.clock(coinsActiveMs) + " of activity = " + SkyBlock.shortNumber(coinsEarned / hours)
                + "/h").withColor(0xFFFFFF));
        if (coinsLumps > 0) {
            say(minecraft, Component.literal("» Plus " + SkyBlock.shortNumber(coinsLumps)
                    + " in big one-off payments (sales, claims), left out of the rate").withColor(0xFFFFFF));
        }
        if (coinsSpent > 0) {
            say(minecraft, Component.literal("» Spent " + SkyBlock.shortNumber(coinsSpent)).withColor(0xFFFFFF));
        }
        COINS_BY_AREA.entrySet().stream().filter(e -> e.getValue()[0] >= 180_000)
                .max((a, b) -> Double.compare(a.getValue()[1] / a.getValue()[0], b.getValue()[1] / b.getValue()[0]))
                .ifPresent(e -> say(minecraft, Component.literal("» Best spot: " + e.getKey() + " at "
                        + SkyBlock.shortNumber(e.getValue()[1] / (e.getValue()[0] / 3_600_000.0)) + "/h")
                        .withColor(0xFFFFFF)));
    }

    // ---- ?lever, ?pet, ?pace, ?why ----

    /** A stat from the tab list's Stats block (NaN if not shown). */
    private static double stat(String name) {
        for (String line : SkyBlock.tab()) {
            String t = line.trim();
            if (t.startsWith(name + ":")) {
                return SkyBlock.number(t.substring(name.length() + 1));
            }
        }
        return Double.NaN;
    }

    private static void lever(Minecraft minecraft) {
        double s = stat("Strength");
        double cc = stat("Crit Chance");
        double cd = stat("Crit Damage");
        double def = stat("Defense");
        double hp = stat("Health");
        say(minecraft, title("Your best stat to raise"));
        if (Double.isNaN(s) || Double.isNaN(cc) || Double.isNaN(cd)) {
            say(minecraft, Component.literal("» I can't read Strength / Crit Chance / Crit Damage: turn on the Stats "
                    + "widget in your tab list (/tablist).").withColor(0xFFFFFF));
        } else {
            java.util.function.DoubleBinaryOperator crit = (c, d) -> 1 + Math.min(c, 100) / 100 * d / 100;
            double now = (1 + s / 100) * crit.applyAsDouble(cc, cd);
            double plusS = (1 + (s + 10) / 100) * crit.applyAsDouble(cc, cd) / now - 1;
            double plusCc = cc >= 100 ? 0 : (1 + s / 100) * crit.applyAsDouble(cc + 10, cd) / now - 1;
            double plusCd = (1 + s / 100) * crit.applyAsDouble(cc, cd + 10) / now - 1;
            String best = plusS >= plusCc && plusS >= plusCd ? "Strength" : plusCc >= plusCd ? "Crit Chance" : "Crit Damage";
            say(minecraft, Component.literal(String.format(Locale.ROOT, "» +10 of each, average hit: Strength +%.1f%%, "
                    + "Crit Chance +%.1f%%%s, Crit Damage +%.1f%%. Best: %s.", plusS * 100, plusCc * 100,
                    cc >= 100 ? " (already 100%, wasted)" : "", plusCd * 100, best)).withColor(0xFFFFFF));
            say(minecraft, Component.literal("» Rough: it leaves out your weapon's own damage and ability damage, "
                    + "and mage builds scale off Intelligence instead.").withColor(GREY));
        }
        if (!Double.isNaN(def)) {
            say(minecraft, Component.literal(String.format(Locale.ROOT, "» Defense %.0f blocks %.0f%% of hits%s.",
                    def, def / (def + 100) * 100, Double.isNaN(hp) ? "" : String.format(Locale.ROOT,
                            "; with %.0f Health that's about %s effective health", hp,
                            SkyBlock.shortNumber(hp * (1 + def / 100))))).withColor(0xFFFFFF));
        }
    }

    // Well-known pets for each skill; a pet not listed is never called wrong.
    private static final Map<String, List<String>> PETS = Map.of(
            "farming", List.of("elephant", "mooshroom cow", "bee", "rabbit", "slug", "hedgehog"),
            "mining", List.of("rock", "armadillo", "silverfish", "mithril golem", "bal", "scatha", "snail", "glacite golem"),
            "fishing", List.of("flying fish", "blue whale", "dolphin", "squid", "megalodon", "baby yeti", "ammonite",
                    "reindeer", "penguin", "spinosaurus"),
            "combat", List.of("lion", "tiger", "ender dragon", "golden dragon", "griffin", "wolf", "enderman",
                    "black cat", "blaze", "phoenix", "spider", "tarantula", "baby yeti", "skeleton horse"),
            "foraging", List.of("monkey", "giraffe", "ocelot"));

    private static String areaSkill() {
        String area = SkyBlock.area().toLowerCase(Locale.ROOT);
        if (area.contains("mine") || area.contains("hollow") || area.contains("cavern") || area.contains("glacite")
                || area.contains("mineshaft") || area.contains("dwarven")) {
            return "mining";
        }
        if (area.contains("garden") || area.contains("barn") || area.contains("farm") || area.contains("mushroom")
                || area.contains("plot")) {
            return "farming";
        }
        if (area.contains("park") || area.contains("forest") || area.contains("birch") || area.contains("spruce")
                || area.contains("jungle") || area.contains("savanna") || area.contains("dark thicket")) {
            return "foraging";
        }
        if (area.contains("spider") || area.contains("end") || area.contains("dragon") || area.contains("crimson")
                || area.contains("graveyard") || area.contains("howling") || area.contains("catacomb")
                || area.contains("kuudra") || area.contains("burning") || area.contains("blazing")) {
            return "combat";
        }
        return null;
    }

    /** ?pet: does your pet fit what you're doing here. */
    private static void pet(Minecraft minecraft, boolean asked) {
        List<String> block = SkyBlock.tabBlock("Pet");
        String pet = block.isEmpty() ? "" : normal(block.get(0)).replaceAll("^lvl \\d+ ", "")
                .replaceAll("\\b(common|uncommon|rare|epic|legendary|mythic)\\b", "").trim();
        String skill = areaSkill();
        if (asked) {
            say(minecraft, title("Your pet"));
        }
        if (block.isEmpty()) {
            if (asked) {
                say(minecraft, Component.literal("» I can't see your pet: turn on the Pet widget in your tab list.")
                        .withColor(0xFFFFFF));
            }
            return;
        }
        if (pet.isEmpty() || pet.contains("no pet") || pet.equals("none")) {
            say(minecraft, Component.literal("» No pet out" + (skill == null ? "." : ": a " + skill + " pet ("
                    + String.join(", ", PETS.get(skill).subList(0, 3)) + ") would help here.")).withColor(0xFFAA00));
            return;
        }
        String petSkill = null;
        for (var e : PETS.entrySet()) {
            for (String name : e.getValue()) {
                if (pet.contains(name)) {
                    petSkill = e.getKey();
                }
            }
        }
        if (skill == null || petSkill == null) {
            if (asked) {
                say(minecraft, Component.literal("» " + cap(pet) + (skill == null ? "." : ": I don't know that pet well "
                        + "enough to judge it for " + skill + ".")).withColor(0xFFFFFF));
            }
        } else if (!petSkill.equals(skill) && !PETS.get(skill).stream().anyMatch(pet::contains)) {
            say(minecraft, Component.literal("» Your " + cap(pet) + " is a " + petSkill + " pet, but you're "
                    + skill + " here: try " + String.join(", ", PETS.get(skill).subList(0, 3)) + ".").withColor(0xFFAA00));
        } else if (asked) {
            say(minecraft, Component.literal("» " + cap(pet) + " is a good fit for " + skill + ".").withColor(0x55FF55));
        }
    }

    private static final Map<String, double[]> SKILL_START = new LinkedHashMap<>();
    private static final Map<String, Double> SKILL_NOW = new LinkedHashMap<>();

    private static void sampleSkills(long now) {
        for (String line : SkyBlock.tab()) {
            Matcher m = SKILL.matcher(line);
            if (m.find()) {
                double total = Integer.parseInt(m.group(2)) * 100 + Double.parseDouble(m.group(3));
                SKILL_START.putIfAbsent(m.group(1), new double[] {now, total});
                SKILL_NOW.put(m.group(1), total);
            }
        }
    }

    /** ?pace: when you'll level each skill you're training, at this session's speed. */
    private static void pace(Minecraft minecraft) {
        say(minecraft, title("Your pace"));
        long now = System.nanoTime() / 1_000_000;
        boolean any = false;
        List<String[]> rows = new ArrayList<>();
        for (var e : SKILL_START.entrySet()) {
            double minutes = (now - e.getValue()[0]) / 60_000.0;
            double gained = SKILL_NOW.getOrDefault(e.getKey(), e.getValue()[1]) - e.getValue()[1];
            if (minutes < 3 || gained <= 0) {
                continue;
            }
            double total = SKILL_NOW.get(e.getKey());
            int level = (int) (total / 100);
            double left = 100 - total % 100;
            double eta = left / (gained / minutes);
            rows.add(new String[] {String.format(Locale.ROOT, "%08.1f", eta), String.format(Locale.ROOT,
                    "» %s %d -> %d in about %s", e.getKey(), level, level + 1, SkyBlock.clock((long) (eta * 60_000)))});
        }
        rows.sort((a, b) -> a[0].compareTo(b[0]));
        for (String[] row : rows) {
            say(minecraft, Component.literal(row[1]).withColor(0xFFFFFF));
            any = true;
        }
        if (!any) {
            say(minecraft, Component.literal("» Nothing measured yet: I need a few minutes of a skill moving "
                    + "(with the Skills widget in your tab list).").withColor(0xFFFFFF));
        }
    }

    /** What you wore, held and had running at one moment. */
    private record Snapshot(long ms, Map<String, Double> stats, List<String> armor, String held, String pet,
            java.util.Set<String> effects) {}

    private static final java.util.ArrayDeque<Snapshot> SNAPSHOTS = new java.util.ArrayDeque<>();
    private static long lastSnapshotMs;

    private static Snapshot snapshot(Minecraft minecraft, long now) {
        Map<String, Double> stats = new LinkedHashMap<>();
        for (String line : SkyBlock.tabBlock("Stats")) {
            int colon = line.indexOf(':');
            if (colon > 0) {
                double v = SkyBlock.number(line.substring(colon + 1));
                if (!Double.isNaN(v)) {
                    stats.put(line.substring(0, colon).trim(), v);
                }
            }
        }
        List<String> armor = new ArrayList<>();
        if (minecraft.player != null) {
            for (var slot : new net.minecraft.world.entity.EquipmentSlot[] {net.minecraft.world.entity.EquipmentSlot.HEAD,
                    net.minecraft.world.entity.EquipmentSlot.CHEST, net.minecraft.world.entity.EquipmentSlot.LEGS,
                    net.minecraft.world.entity.EquipmentSlot.FEET}) {
                armor.add(SkyBlock.name(minecraft.player.getItemBySlot(slot)));
            }
        }
        List<String> pet = SkyBlock.tabBlock("Pet");
        java.util.Set<String> effects = new java.util.TreeSet<>();
        for (String effect : SkyBlock.tabBlock("Active Effects")) {
            effects.add(effect.replaceAll("[0-9:]+[dhms]?", "").trim());
        }
        return new Snapshot(now, stats, armor, minecraft.player == null ? "" : SkyBlock.name(minecraft.player
                .getMainHandItem()), pet.isEmpty() ? "" : pet.get(0), effects);
    }

    /** ?why: what changed in your stats lately, and the visible changes that explain it. */
    private static void why(Minecraft minecraft) {
        long now = System.nanoTime() / 1_000_000;
        Snapshot current = snapshot(minecraft, now);
        Snapshot before = null;
        for (Snapshot s : SNAPSHOTS) {
            if (now - s.ms() <= 15 * 60_000) {
                before = s;
                break;
            }
        }
        say(minecraft, title("What changed"));
        if (before == null) {
            say(minecraft, Component.literal("» Give me a few minutes: I look back up to 15 minutes, once a minute "
                    + "(with the Chat Helper on).").withColor(0xFFFFFF));
            return;
        }
        String ago = SkyBlock.clock(now - before.ms());
        List<String> moved = new ArrayList<>();
        for (var e : current.stats().entrySet()) {
            Double old = before.stats().get(e.getKey());
            if (old != null && Math.abs(e.getValue() - old) >= 1) {
                moved.add(String.format(Locale.ROOT, "%s %s%.0f", e.getKey(), e.getValue() > old ? "+" : "",
                        e.getValue() - old));
            }
        }
        say(minecraft, Component.literal("» Since " + ago + " ago: " + (moved.isEmpty() ? "no stat moved"
                : String.join(", ", moved)) + ".").withColor(0xFFFFFF));
        String[] slots = {"helmet", "chestplate", "leggings", "boots"};
        boolean cause = false;
        for (int i = 0; i < Math.min(current.armor().size(), before.armor().size()); i++) {
            if (!current.armor().get(i).equals(before.armor().get(i))) {
                say(minecraft, Component.literal("» Your " + slots[i] + " changed: " + or(before.armor().get(i))
                        + " -> " + or(current.armor().get(i))).withColor(0xFFFFFF));
                cause = true;
            }
        }
        if (!current.held().equals(before.held())) {
            say(minecraft, Component.literal("» You're holding " + or(current.held()) + " instead of "
                    + or(before.held())).withColor(0xFFFFFF));
            cause = true;
        }
        if (!current.pet().equals(before.pet())) {
            say(minecraft, Component.literal("» Pet: " + or(before.pet()) + " -> " + or(current.pet())).withColor(0xFFFFFF));
            cause = true;
        }
        for (String effect : before.effects()) {
            if (!current.effects().contains(effect)) {
                say(minecraft, Component.literal("» " + effect + " wore off").withColor(0xFFFFFF));
                cause = true;
            }
        }
        for (String effect : current.effects()) {
            if (!before.effects().contains(effect)) {
                say(minecraft, Component.literal("» " + effect + " started").withColor(0xFFFFFF));
                cause = true;
            }
        }
        if (!moved.isEmpty() && !cause) {
            say(minecraft, Component.literal("» Nothing I can see changed: it may be accessories, a mayor perk or "
                    + "the area you're in.").withColor(GREY));
        }
    }

    private static String or(String text) {
        return text.isEmpty() ? "nothing" : text;
    }

    // ---- ?gear ----

    private static final java.util.Set<String> REFORGES = java.util.Set.of("ancient", "fierce", "necrotic", "pure",
            "renowned", "giant", "spiked", "titanic", "wise", "smart", "clean", "fine", "heavy", "light", "mythic",
            "perfect", "reinforced", "loving", "ridiculous", "submerged", "jaded", "empowered", "festive", "hyper",
            "cubic", "warped", "undead", "bustling", "mossy", "blooming", "rooted", "strong", "candied", "salty",
            "treacherous", "lucky", "stiff", "bloody", "shiny", "dirty", "fruitful", "glistening", "strengthened",
            "waxed", "fortified", "squeaky", "snowy", "hurtful", "keen", "superior", "unpleasant", "godly", "legendary",
            "fabled", "withered", "suspicious", "sharp", "spicy", "epic", "fair", "fast", "gentle", "odd",
            "rapid", "unreal", "awkward", "rich", "precise", "spiritual", "headstrong", "grand", "silky", "bloodsoaked");

    private static void gear(Minecraft minecraft) {
        if (minecraft.player == null) {
            return;
        }
        say(minecraft, title("Your gear"));
        String[] slots = {"Helmet", "Chestplate", "Leggings", "Boots"};
        var equipment = new net.minecraft.world.entity.EquipmentSlot[] {net.minecraft.world.entity.EquipmentSlot.HEAD,
                net.minecraft.world.entity.EquipmentSlot.CHEST, net.minecraft.world.entity.EquipmentSlot.LEGS,
                net.minecraft.world.entity.EquipmentSlot.FEET};
        Map<String, Integer> sets = new LinkedHashMap<>();
        String[] setOf = new String[4];
        for (int i = 0; i < 4; i++) {
            String name = normal(SkyBlock.name(minecraft.player.getItemBySlot(equipment[i])))
                    .replaceAll("\\b[0-9]+\\b", "").trim();
            if (name.isEmpty()) {
                say(minecraft, Component.literal("» No " + slots[i].toLowerCase(Locale.ROOT) + " on.").withColor(0xFFAA00));
                continue;
            }
            List<String> words = new ArrayList<>(List.of(name.split(" ")));
            while (!words.isEmpty() && REFORGES.contains(words.get(0))) {
                words.remove(0);
            }
            if (!words.isEmpty()) {
                words.remove(words.size() - 1); // the slot word
            }
            setOf[i] = String.join(" ", words);
            sets.merge(setOf[i], 1, Integer::sum);
        }
        if (sets.isEmpty()) {
            say(minecraft, Component.literal("» You're not wearing any armor.").withColor(0xFFAA00));
            return;
        }
        String main = sets.entrySet().stream().max(Map.Entry.comparingByValue()).get().getKey();
        if (sets.size() == 1 && sets.get(main) == 4) {
            say(minecraft, Component.literal("» Full " + cap(main) + " set: the full set bonus is on.").withColor(0x55FF55));
        } else {
            say(minecraft, Component.literal("» Mostly " + cap(main) + " (" + sets.get(main) + "/4).").withColor(0xFFFFFF));
            for (int i = 0; i < 4; i++) {
                if (setOf[i] != null && !setOf[i].equals(main)) {
                    say(minecraft, Component.literal("» Your " + slots[i].toLowerCase(Locale.ROOT) + " is "
                            + cap(setOf[i]) + ": most set bonuses need all four pieces of one set.").withColor(0xFFAA00));
                }
            }
        }
        pet(minecraft, false);
        String area = SkyBlock.area().toLowerCase(Locale.ROOT);
        String held = SkyBlock.name(minecraft.player.getMainHandItem()).toLowerCase(Locale.ROOT);
        String want = area.contains("mine") || area.contains("hollows") || area.contains("cavern")
                || area.contains("glacite") ? "pickaxe or drill"
                : area.contains("garden") || area.contains("barn") || area.contains("farm") ? "hoe or farming tool" : null;
        if (want != null && !held.contains("pickaxe") && !held.contains("drill") && !held.contains("gauntlet")
                && !held.contains("hoe") && !held.contains("dicer") && !held.contains("chopper")) {
            say(minecraft, Component.literal("» You're in " + SkyBlock.area() + " holding " + (held.isEmpty() ? "nothing"
                    : held) + ": a " + want + " is what you'd want here.").withColor(GREY));
        }
    }

    /** The newest chat line that isn't ours. */
    @SuppressWarnings("unchecked")
    private static String lastServerLine(Minecraft minecraft) {
        try {
            var field = net.minecraft.client.gui.components.ChatComponent.class.getDeclaredField("allMessages");
            field.setAccessible(true);
            for (var message : (List<net.minecraft.client.multiplayer.chat.GuiMessage>) field.get(Mc.chat(minecraft))) {
                String text = SkyBlock.plain(message.content()).trim();
                if (!text.startsWith("[SB]") && !text.startsWith("»") && !text.isEmpty()) {
                    return text;
                }
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // nothing
        }
        return "";
    }

    /** The SkyBlock date and when the regular events come next. */
    private static void calendar(Minecraft minecraft) {
        long now = System.currentTimeMillis();
        long since = now - SKYBLOCK_EPOCH_MS;
        long dayIndex = since / DAY_MS;
        long year = dayIndex / 372 + 1;
        int dayOfYear = (int) (dayIndex % 372);
        int month = dayOfYear / 31;
        int day = dayOfYear % 31 + 1;
        say(minecraft, title("SkyBlock calendar").append(Component.literal(String.format(Locale.ROOT,
                " %s %d, Year %d", MONTHS[month], day, year)).withColor(0xFFFFFF)));
        java.time.ZonedDateTime local = java.time.ZonedDateTime.now();
        int minute = local.getMinute();
        int jacob = (15 - minute + 60) % 60;
        int dark = (55 - minute + 60) % 60;
        say(minecraft, Component.literal("» Jacob's farming contest: in about " + (jacob == 0 ? "now" : jacob + " min")
                + " (every hour at :15)").withColor(0xFFFFFF));
        say(minecraft, Component.literal("» Dark Auction: in about " + (dark == 0 ? "now" : dark + " min")
                + " (every hour at :55)").withColor(0xFFFFFF));
        event(minecraft, "Traveling Zoo", dayIndex, new int[] {3 * 31, 9 * 31}, 3);
        event(minecraft, "Spooky Festival", dayIndex, new int[] {7 * 31 + 28}, 3);
        event(minecraft, "Season of Jerry", dayIndex, new int[] {11 * 31 + 23}, 8);
        event(minecraft, "New Year Celebration", dayIndex, new int[] {11 * 31 + 28}, 3);
        say(minecraft, Component.literal("» Event days are how they've been for years; Hypixel can move them.")
                .withColor(GREY));
    }

    private static void event(Minecraft minecraft, String name, long dayIndex, int[] starts, int length) {
        int dayOfYear = (int) (dayIndex % 372);
        long best = Long.MAX_VALUE;
        for (int start : starts) {
            if (dayOfYear >= start && dayOfYear < start + length) {
                best = 0;
            }
            long until = (start - dayOfYear + 372) % 372;
            best = Math.min(best, until);
        }
        long ms = best * DAY_MS - (System.currentTimeMillis() - SKYBLOCK_EPOCH_MS) % DAY_MS;
        say(minecraft, Component.literal("» " + name + ": " + (best == 0 ? "on now" : "in about "
                + SkyBlock.clock(Math.max(0, ms)))).withColor(0xFFFFFF));
    }

    private static Path ownFile() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(OWN_FILE);
    }

    private static void teach(Minecraft minecraft, String entry) {
        try {
            Files.writeString(ownFile(), System.lineSeparator() + entry + System.lineSeparator(),
                    java.nio.file.StandardOpenOption.CREATE, java.nio.file.StandardOpenOption.APPEND);
        } catch (IOException exception) {
            say(minecraft, Component.literal("» Couldn't save it: " + exception.getMessage()).withColor(GREY));
        }
        reload();
    }

    private static boolean forget(Minecraft minecraft, String key) {
        try {
            if (!Files.isRegularFile(ownFile())) {
                return false;
            }
            String[] blocks = Files.readString(ownFile()).split("\\R\\s*\\R");
            StringBuilder kept = new StringBuilder();
            boolean removed = false;
            for (String block : blocks) {
                boolean match = false;
                for (String line : block.split("\\R")) {
                    if (line.startsWith("k:") && java.util.Arrays.stream(line.substring(2).split(","))
                            .anyMatch(k -> normal(k).equals(key))) {
                        match = true;
                    }
                }
                if (match) {
                    removed = true;
                } else if (!block.isBlank()) {
                    kept.append(block.trim()).append(System.lineSeparator()).append(System.lineSeparator());
                }
            }
            Files.writeString(ownFile(), kept.toString());
            reload();
            return removed;
        } catch (IOException exception) {
            return false;
        }
    }

    /** A small calculator: + - * / ( ) and 1.5k, 2m, 3b. */
    private static final class Calc {
        private final String s;
        private int at;

        Calc(String text) {
            s = text.toLowerCase(Locale.ROOT).replace(",", "").replace(" ", "").replace("x", "*");
        }

        double parse() {
            double value = sum();
            if (at != s.length()) {
                throw new IllegalArgumentException("left over");
            }
            return value;
        }

        private double sum() {
            double value = product();
            while (at < s.length() && (s.charAt(at) == '+' || s.charAt(at) == '-')) {
                value = s.charAt(at++) == '+' ? value + product() : value - product();
            }
            return value;
        }

        private double product() {
            double value = atom();
            while (at < s.length() && (s.charAt(at) == '*' || s.charAt(at) == '/')) {
                value = s.charAt(at++) == '*' ? value * atom() : value / atom();
            }
            return value;
        }

        private double atom() {
            if (at < s.length() && s.charAt(at) == '-') {
                at++;
                return -atom();
            }
            if (at < s.length() && s.charAt(at) == '(') {
                at++;
                double value = sum();
                at++;
                return value;
            }
            int start = at;
            while (at < s.length() && (Character.isDigit(s.charAt(at)) || s.charAt(at) == '.')) {
                at++;
            }
            double value = Double.parseDouble(s.substring(start, at));
            if (at < s.length()) {
                switch (s.charAt(at)) {
                    case 'k' -> { value *= 1e3; at++; }
                    case 'm' -> { value *= 1e6; at++; }
                    case 'b' -> { value *= 1e9; at++; }
                    case '%' -> { value /= 100; at++; }
                    default -> { }
                }
            }
            return value;
        }
    }

    private static void line(Minecraft minecraft, String label, String text) {
        MutableComponent out = Component.literal("» " + label + ": ").withColor(ACCENT);
        Matcher matcher = COMMAND.matcher(text);
        int at = 0;
        while (matcher.find()) {
            out.append(Component.literal(text.substring(at, matcher.start())).withColor(0xFFFFFF));
            String command = matcher.group();
            out.append(Component.literal(command).withStyle(Style.EMPTY.withColor(0x55FFFF).withUnderlined(true)
                    .withClickEvent(new ClickEvent.SuggestCommand(command))
                    .withHoverEvent(new HoverEvent.ShowText(Component.literal("Click: puts " + command
                            + " in your chat box to send yourself")))));
            at = matcher.end();
        }
        out.append(Component.literal(text.substring(at)).withColor(0xFFFFFF));
        say(minecraft, out);
    }

    private static MutableComponent title(String text) {
        return Component.literal("[SB] ").withColor(ACCENT).append(Component.literal(text)
                .withStyle(ChatFormatting.BOLD).withColor(0xFFFFFF));
    }

    private static void say(Minecraft minecraft, Component text) {
        Mc.chat(minecraft).addClientSystemMessage(text);
    }

    /** What kind of answer they want: where, how, was (history) or what. */
    static String intent(String q) {
        if (q.startsWith("where") || q.contains(" where ") || q.contains("location") || q.contains("find ")) {
            return "where";
        }
        if (q.contains("used to") || q.contains("before the") || q.contains("history") || q.startsWith("was ")
                || q.contains(" old ") || q.startsWith("old ") || q.contains("back then") || q.contains("removed")
                || q.contains("nerf")) {
            return "was";
        }
        if (q.startsWith("how") || q.contains(" how ") || q.contains("get ") || q.contains("craft")
                || q.contains("unlock") || q.contains("make ")) {
            return "how";
        }
        return "what";
    }

    private static final java.util.Set<String> FILLER = java.util.Set.of("what", "whats", "who", "whos", "where",
            "wheres", "how", "do", "does", "did", "i", "you", "a", "an", "the", "is", "are", "was", "were", "to",
            "get", "find", "can", "of", "in", "on", "for", "about", "tell", "me", "my", "it", "used", "be", "go",
            "make", "craft", "unlock", "location", "old", "history", "back", "then", "removed", "nerf", "nerfed",
            "please", "pls", "plz", "u", "ur", "there", "thing", "s", "and", "or", "best", "good", "worth",
            "before", "when", "why", "more", "some", "really", "very", "fast", "faster", "quick", "quickly", "easy",
            "easily", "way", "ways", "any", "much", "many", "which", "should", "need", "want", "lot", "lots",
            "im", "am", "this", "that", "with", "at", "from", "by", "as", "if", "so", "just", "still", "now",
            "use", "using");

    /** The question with the question words taken out: what it is about. */
    static String strip(String q) {
        StringBuilder out = new StringBuilder();
        for (String word : q.split(" ")) {
            if (!word.isEmpty() && !FILLER.contains(word)) {
                out.append(out.isEmpty() ? "" : " ").append(word);
            }
        }
        String rest = out.toString();
        return rest.isEmpty() && q.contains("this") ? "this" : rest;
    }

    /**
     * The topic tidied before matching: shorthand folded (bz -> bazaar), words written
     * together split back ("seacreature"), and words split apart joined ("dia mond").
     */
    static String prepare(String topic) {
        List<String> words = new ArrayList<>(List.of(topic.split(" ")));
        words.removeIf(String::isEmpty);
        // two-word shorthand first, then single words
        for (int i = 0; i + 1 < words.size(); i++) {
            String pair = SLANG.get(words.get(i) + " " + words.get(i + 1));
            if (pair != null) {
                words.set(i, pair);
                words.remove(i + 1);
            }
        }
        for (int i = 0; i < words.size(); i++) {
            String one = SLANG.get(words.get(i));
            if (one != null && !vocabulary.contains(words.get(i))) {
                words.set(i, one);
            }
        }
        // split words written together back into their keyword phrase
        for (int i = 0; i < words.size(); i++) {
            String phrase = joined.get(words.get(i));
            if (phrase != null && !vocabulary.contains(words.get(i))) {
                words.set(i, phrase);
            }
        }
        // join two or three pieces that together are a known word or phrase
        for (int size = 3; size >= 2; size--) {
            for (int i = 0; i + size <= words.size(); i++) {
                String glued = String.join("", words.subList(i, i + size));
                String hit = vocabulary.contains(glued) ? glued : joined.get(glued);
                boolean piecesKnown = true;
                for (String piece : words.subList(i, i + size)) {
                    piecesKnown &= vocabulary.contains(piece);
                }
                if (hit != null && !piecesKnown) {
                    for (int k = 1; k < size; k++) {
                        words.remove(i + 1);
                    }
                    words.set(i, hit);
                }
            }
        }
        return String.join(" ", words);
    }

    /** Words in the knowledge that few entries use count more than common ones. */
    /** Entries written twice under the same name become one: keywords and text joined. */
    static List<Entry> merge(List<Entry> all) {
        Map<String, Entry> byName = new LinkedHashMap<>();
        for (Entry entry : all) {
            Entry had = byName.get(entry.name());
            if (had == null) {
                byName.put(entry.name(), entry);
                continue;
            }
            java.util.LinkedHashSet<String> keys = new java.util.LinkedHashSet<>(had.keys());
            keys.addAll(entry.keys());
            Map<String, String> fields = new LinkedHashMap<>(had.fields());
            entry.fields().forEach((k, v) -> fields.merge(k, v, (a, b) -> a.contains(b) ? a : a + " " + b));
            byName.put(entry.name(), new Entry(List.copyOf(keys), Map.copyOf(fields)));
        }
        return new ArrayList<>(byName.values());
    }

    static void index(List<Entry> all) {
        Map<String, Integer> df = new java.util.HashMap<>();
        java.util.Set<String> vocab = new java.util.HashSet<>();
        Map<String, String> glued = new java.util.HashMap<>();
        for (Entry entry : all) {
            java.util.Set<String> seen = new java.util.HashSet<>();
            for (String key : entry.keys()) {
                for (String word : key.split(" ")) {
                    if (!word.isEmpty()) {
                        seen.add(word);
                    }
                }
                if (key.contains(" ")) {
                    glued.putIfAbsent(key.replace(" ", ""), key);
                }
            }
            vocab.addAll(seen);
            for (String word : seen) {
                df.merge(word, 1, Integer::sum);
            }
        }
        Map<String, Double> w = new java.util.HashMap<>();
        int n = Math.max(1, all.size());
        for (var e : df.entrySet()) {
            w.put(e.getKey(), Math.max(0.2, Math.log((n + 1.0) / (e.getValue() + 0.5)) / Math.log(n / 3.0 + 1)));
        }
        weights = w;
        vocabulary = vocab;
        joined = glued;
    }

    private static final Map<String, String> KEY_CORE = new java.util.concurrent.ConcurrentHashMap<>();

    private static double weight(String word) {
        return weights.getOrDefault(word, 1.0);
    }

    /**
     * How well an entry fits the topic. A whole keyword phrase counts most; rare words count
     * more than common ones; and an entry that explains more of the question beats one
     * that only matches one word of it.
     */
    static double score(Entry entry, String topic) {
        String padded = " " + topic + " ";
        String[] words = topic.split(" ");
        // not: words that mean the question is about something else; must: one has to be there
        String not = entry.fields().get("not");
        if (not != null) {
            for (String word : normal(not.replace(',', ' ')).split(" ")) {
                if (!word.isEmpty() && padded.contains(" " + word + " ")) {
                    return 0;
                }
            }
        }
        String must = entry.fields().get("must");
        if (must != null) {
            boolean found = false;
            for (String word : normal(must.replace(',', ' ')).split(" ")) {
                found |= !word.isEmpty() && padded.contains(" " + word + " ");
            }
            if (!found) {
                return 0;
            }
        }
        double total = 0;
        for (String word : words) {
            total += weight(word);
        }
        double best = 0;
        for (String fullKey : entry.keys()) {
            // the keyword without question words, the same way the question loses them
            String key = KEY_CORE.computeIfAbsent(fullKey, k -> {
                String core = strip(k);
                return core.isEmpty() ? k : core;
            });
            if (key.isEmpty()) {
                continue;
            }
            if (topic.equals(key)) {
                return fullKey.equals(entry.name()) ? 101 : 100; // its own name beats sharing a nickname
            }
            String[] keyWords = key.split(" ");
            double score = 0;
            double covered = 0;
            if (padded.contains(" " + key + " ")) {
                double sum = 0;
                for (String keyWord : keyWords) {
                    sum += weight(keyWord);
                }
                score = 3 + 2 * sum + key.length() / 4.0;
                covered = sum;
            } else {
                double hitWeight = 0;
                int hit = 0;
                for (String keyWord : keyWords) {
                    for (String word : words) {
                        if (near(word, keyWord)) {
                            hit++;
                            hitWeight += weight(keyWord);
                            covered += weight(word);
                            break;
                        }
                    }
                }
                if (hit > 0) {
                    score = 2.0 * hit / keyWords.length + hitWeight * 1.2 - 0.3 * Math.max(0, words.length - hit);
                }
            }
            if (score > 0 && total > 0) {
                score *= 0.5 + 0.5 * Math.min(1, covered / total);
            }
            best = Math.max(best, score);
        }
        return best;
    }

    /**
     * Same word, or close enough to be a typo: never "corrects" a word the knowledge
     * already uses, short words must be exact, and the first letter has to match.
     */
    private static boolean near(String a, String b) {
        if (a.equals(b)) {
            return true;
        }
        if (vocabulary.contains(a) || a.isEmpty() || b.isEmpty() || a.charAt(0) != b.charAt(0)) {
            return a.length() >= 5 && b.startsWith(a) && !vocabulary.contains(a)
                    || b.length() >= 5 && a.startsWith(b) && a.length() - b.length() <= 2; // plural/-ing
        }
        if (a.length() >= 5 && b.startsWith(a) || b.length() >= 5 && a.startsWith(b)) {
            return true; // "hyper" for "hyperion", "golems" for "golem"
        }
        int length = Math.min(a.length(), b.length());
        int allowed = length <= 4 ? 0 : length <= 7 ? 1 : 2;
        return allowed > 0 && distance(a, b) <= allowed;
    }

    private static int distance(String a, String b) {
        if (Math.abs(a.length() - b.length()) > 2) {
            return 99;
        }
        // Edit distance where swapping two letters next to each other counts as one edit.
        int[][] d = new int[a.length() + 1][b.length() + 1];
        for (int i = 0; i <= a.length(); i++) {
            d[i][0] = i;
        }
        for (int j = 0; j <= b.length(); j++) {
            d[0][j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                d[i][j] = Math.min(Math.min(d[i - 1][j] + 1, d[i][j - 1] + 1), d[i - 1][j - 1] + cost);
                if (i > 1 && j > 1 && a.charAt(i - 1) == b.charAt(j - 2) && a.charAt(i - 2) == b.charAt(j - 1)) {
                    d[i][j] = Math.min(d[i][j], d[i - 2][j - 2] + 1);
                }
            }
        }
        return d[a.length()][b.length()];
    }

    static String normal(String text) {
        return text.toLowerCase(Locale.ROOT).replace("'", "").replaceAll("[^a-z0-9 ]", " ")
                .replaceAll(" +", " ").trim();
    }

    private static String cap(String text) {
        return text.isEmpty() ? text : Character.toUpperCase(text.charAt(0)) + text.substring(1);
    }

    static synchronized List<Entry> entries() {
        if (entries == null) {
            List<Entry> loaded = new ArrayList<>();
            Path own = Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve(OWN_FILE);
            if (Files.isRegularFile(own)) {
                try (BufferedReader reader = Files.newBufferedReader(own, StandardCharsets.UTF_8)) {
                    loaded.addAll(parse(reader));
                } catch (IOException ignored) {
                    // your own file couldn't be read: the built-in knowledge still works
                }
            }
            try (InputStream in = SkyBlockChat.class.getResourceAsStream(BUILT_IN)) {
                if (in != null) {
                    loaded.addAll(parse(new BufferedReader(new InputStreamReader(in, StandardCharsets.UTF_8))));
                }
            } catch (IOException ignored) {
                // nothing built in
            }
            loaded = merge(loaded);
            entries = loaded;
            index(loaded);
            UraniumLog.log("skyblock chat: knows " + loaded.size() + " things");
        }
        return entries;
    }

    /** Entries separated by blank lines: k: keywords, then what: where: how: was: lines. */
    static List<Entry> parse(BufferedReader reader) throws IOException {
        List<Entry> out = new ArrayList<>();
        List<String> keys = new ArrayList<>();
        Map<String, String> fields = new LinkedHashMap<>();
        String line;
        while (true) {
            line = reader.readLine();
            if (line == null || line.isBlank()) {
                if (!keys.isEmpty() && !fields.isEmpty()) {
                    out.add(new Entry(List.copyOf(keys), Map.copyOf(fields)));
                }
                keys.clear();
                fields.clear();
                if (line == null) {
                    return out;
                }
                continue;
            }
            int colon = line.indexOf(':');
            if (colon <= 0 || line.startsWith("#")) {
                continue;
            }
            String name = line.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String value = line.substring(colon + 1).trim();
            if (name.equals("k")) {
                for (String key : value.split(",")) {
                    String clean = normal(key);
                    if (!clean.isEmpty()) {
                        keys.add(clean);
                    }
                }
            } else if (!value.isEmpty()) {
                fields.merge(name, value, (a, b) -> a + " " + b);
            }
        }
    }

    static boolean isEnabled() {
        return enabled;
    }

    static void setEnabled(boolean on) {
        enabled = on;
    }

    static void toggleEnabled() {
        enabled = !enabled;
    }

    /** Read the knowledge again (after you edit your own file). */
    static void reload() {
        synchronized (SkyBlockChat.class) {
            entries = null;
        }
        last = null;
    }

    static void reset() {
        enabled = false;
        last = null;
    }
}
