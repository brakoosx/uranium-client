package app;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.ChatFormatting;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.multiplayer.chat.GuiMessage;
import net.minecraft.network.chat.Component;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.scores.DisplaySlot;
import net.minecraft.world.scores.Objective;
import net.minecraft.world.scores.PlayerScoreEntry;
import net.minecraft.world.scores.PlayerTeam;
import net.minecraft.world.scores.Scoreboard;

/**
 * What the SkyBlock helpers read, and where they show. Everything here only reads what the
 * game already shows you (the sidebar, the tab list, chat, your inventory) and draws text on
 * your own screen. Nothing here clicks, moves, sends or plays for you.
 *
 * Each helper is a Feature: it gets every new chat line, a tick, and adds its lines to the
 * SkyBlock panel (left side of the screen). The panel only draws while you are on SkyBlock.
 */
final class SkyBlock {
    /** One SkyBlock helper module. */
    abstract static class Feature {
        private final String id;
        private final String name;
        private final String about;
        private volatile boolean enabled;
        private final Map<String, Num> nums = new LinkedHashMap<>();

        Feature(String id, String name, String about) {
            this.id = id;
            this.name = name;
            this.about = about;
        }

        /** A slider this helper has, saved with its settings. */
        Num num(String key, Num num) {
            nums.put(key, num);
            return num;
        }

        String id() {
            return id;
        }

        String name() {
            return name;
        }

        String about() {
            return about;
        }

        Map<String, Num> nums() {
            return nums;
        }

        boolean isEnabled() {
            return enabled;
        }

        void setEnabled(boolean on) {
            enabled = on;
            if (!on) {
                clear();
            }
        }

        void toggle() {
            setEnabled(!enabled);
        }

        /** Extra menu rows beyond its sliders. */
        List<Modules.Row> rows() {
            return List.of();
        }

        /** A new chat line (colours taken out). */
        void onChat(Minecraft minecraft, String line, long nowMs) {}

        /** About four times a second while on SkyBlock. */
        void tick(Minecraft minecraft, long nowMs) {}

        /** Its lines for the panel; empty for nothing. */
        void lines(Minecraft minecraft, long nowMs, List<String> out) {}

        /** Forget what it tracked (turned off, changed server, unloaded). */
        void clear() {}

        /** A chest menu is open: its title and the items in its own slots (not your inventory). */
        void onMenu(Minecraft minecraft, String title, List<ItemStack> items, long nowMs) {}
    }

    // ---- banners, timers, action bar, menus ----

    private static String bannerText = "";
    private static int bannerColor;
    private static long bannerUntilMs;
    /** A running countdown the helpers know: its label and end time. */
    record Timer(String label, long endMs) {}

    static final Map<String, Timer> TIMERS = new java.util.concurrent.ConcurrentHashMap<>();
    private static Field overlayMessage;
    private static final Map<String, Long> TIMERS_DONE_WARNED = new java.util.concurrent.ConcurrentHashMap<>();

    /** A big line across the top of your screen for a few seconds, with a ding. */
    static void banner(Minecraft minecraft, String text, int color) {
        bannerText = text;
        bannerColor = color;
        bannerUntilMs = nowMs() + 3500;
        if (minecraft.player != null) {
            minecraft.player.playSound(net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), 0.8f, 1.6f);
        }
    }

    /** Starts (or moves) a countdown the Timeline and Login Summary show. */
    static void timer(String key, String label, long endMs) {
        Timer old = TIMERS.get(key);
        if (old != null && Math.abs(old.endMs() - endMs) < 90_000 && old.label().equals(label)) {
            return; // the same timer read again
        }
        TIMERS.put(key, new Timer(label, endMs));
        TIMERS_DONE_WARNED.remove(key);
        saveTimers();
    }

    /** The action bar text right now (the line above your hotbar), colours taken out. */
    static String actionBar(Minecraft minecraft) {
        try {
            if (overlayMessage == null) {
                overlayMessage = net.minecraft.client.gui.Gui.class.getDeclaredField("overlayMessageString");
                overlayMessage.setAccessible(true);
            }
            Object value = overlayMessage.get(minecraft.gui);
            return value instanceof Component component ? plain(component) : "";
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return "";
        }
    }

    /** An item's lore lines, colours taken out. */
    static List<String> lore(ItemStack stack) {
        List<String> out = new ArrayList<>();
        net.minecraft.world.item.component.ItemLore lore = stack.get(net.minecraft.core.component.DataComponents.LORE);
        if (lore != null) {
            for (Component line : lore.lines()) {
                out.add(plain(line));
            }
        }
        return out;
    }

    static String name(ItemStack stack) {
        return stack.isEmpty() ? "" : plain(stack.getHoverName());
    }

    /** "1h 2m 3s", "2d 5h", "12:34" or "45s" as milliseconds (-1 if none). */
    static long duration(String text) {
        java.util.regex.Matcher part = java.util.regex.Pattern.compile("(\\d+)\\s*([dhms])\\b").matcher(text);
        long ms = 0;
        boolean found = false;
        while (part.find()) {
            found = true;
            long n = Long.parseLong(part.group(1));
            ms += switch (part.group(2)) {
                case "d" -> n * 86_400_000L;
                case "h" -> n * 3_600_000L;
                case "m" -> n * 60_000L;
                default -> n * 1000L;
            };
        }
        if (found) {
            return ms;
        }
        java.util.regex.Matcher clock = java.util.regex.Pattern.compile("(\\d+):(\\d{2})(?::(\\d{2}))?").matcher(text);
        if (clock.find()) {
            long a = Long.parseLong(clock.group(1));
            long b = Long.parseLong(clock.group(2));
            return clock.group(3) == null ? (a * 60 + b) * 1000
                    : (a * 3600 + b * 60 + Long.parseLong(clock.group(3))) * 1000;
        }
        return -1;
    }

    /** The tab list block under a heading (like "Commissions:"): the lines after it, up to a blank one. */
    static List<String> tabBlock(String heading) {
        List<String> out = new ArrayList<>();
        boolean in = false;
        for (String line : tab) {
            String t = line.trim();
            if (!in) {
                if (t.startsWith(heading)) {
                    in = true;
                    String rest = t.substring(heading.length()).replaceFirst("^:", "").trim();
                    if (!rest.isEmpty() && !rest.matches("\\(\\d+\\)")) {
                        out.add(rest);
                    }
                }
                continue;
            }
            if (t.isEmpty() || t.matches("^[A-Z][A-Za-z ]+:$") || t.startsWith("Area:") || t.startsWith("Server:")) {
                break;
            }
            out.add(t);
        }
        return out;
    }

    /** The sidebar lines after one that starts with this heading, up to a blank one. */
    static List<String> sidebarBlock(String heading, int max) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < sidebar.size(); i++) {
            if (sidebar.get(i).trim().startsWith(heading)) {
                for (int j = i + 1; j < sidebar.size() && out.size() < max; j++) {
                    String t = sidebar.get(j).trim();
                    if (t.isEmpty()) {
                        break;
                    }
                    out.add(t);
                }
                break;
            }
        }
        return out;
    }

    private static Path timersFile() {
        return Minecraft.getInstance().gameDirectory.toPath().resolve("config").resolve("uranium-skyblock-timers.txt");
    }

    private static void saveTimers() {
        try {
            StringBuilder out = new StringBuilder();
            long offset = System.currentTimeMillis() - nowMs();
            for (var e : TIMERS.entrySet()) {
                out.append(e.getKey().replace('\t', ' ')).append('\t').append(e.getValue().label().replace('\t', ' '))
                        .append('\t').append(e.getValue().endMs() + offset).append('\n');
            }
            Files.writeString(timersFile(), out.toString());
        } catch (IOException | RuntimeException ignored) {
            // timers just aren't kept for next time
        }
    }

    /** Timers saved last time, with their end moved onto this session's clock. */
    static Map<String, Timer> savedTimers() {
        Map<String, Timer> out = new LinkedHashMap<>();
        try {
            if (Files.isRegularFile(timersFile())) {
                long offset = nowMs() - System.currentTimeMillis();
                for (String line : Files.readAllLines(timersFile())) {
                    String[] p = line.split("\t");
                    if (p.length == 3) {
                        out.put(p[0], new Timer(p[1], Long.parseLong(p[2]) + offset));
                    }
                }
            }
        } catch (IOException | RuntimeException ignored) {
            // nothing saved
        }
        return out;
    }

    static long nowMs() {
        return System.nanoTime() / 1_000_000;
    }

    private static void checkTimers(Minecraft minecraft, long now) {
        for (var e : TIMERS.entrySet()) {
            if (e.getValue().endMs() <= now && now - e.getValue().endMs() < 60_000
                    && !TIMERS_DONE_WARNED.containsKey(e.getKey())) {
                TIMERS_DONE_WARNED.put(e.getKey(), now);
                banner(minecraft, e.getValue().label() + " is done", 0x55FF55);
            }
        }
    }

    private static void readMenu(Minecraft minecraft, long now) {
        if (!(Mc.screen(minecraft) instanceof net.minecraft.client.gui.screens.inventory.AbstractContainerScreen<?> screen)) {
            return;
        }
        var menu = screen.getMenu();
        if (!(menu instanceof net.minecraft.world.inventory.ChestMenu chest)) {
            return;
        }
        int own = chest.getRowCount() * 9;
        List<ItemStack> items = new ArrayList<>(own);
        for (int i = 0; i < own && i < menu.slots.size(); i++) {
            items.add(menu.slots.get(i).getItem());
        }
        String title = plain(screen.getTitle());
        for (Feature feature : features()) {
            if (feature.isEnabled()) {
                try {
                    feature.onMenu(minecraft, title, items, now);
                } catch (RuntimeException exception) {
                    UraniumLog.log("skyblock: " + feature.name() + " failed on a menu: " + exception);
                }
            }
        }
    }

    private static List<Feature> features;
    // What the game shows, read four times a second.
    private static boolean onSkyBlock;
    private static String area = "";
    private static List<String> sidebar = List.of();
    private static List<String> tab = List.of();
    private static long lastReadMs;
    private static GuiMessage lastSeen;
    private static Field allMessages;
    private static String server = "";

    private SkyBlock() {}

    static synchronized List<Feature> features() {
        if (features == null) {
            features = SkyBlockFeatures.all();
        }
        return features;
    }

    static boolean anyOn() {
        for (Feature feature : features()) {
            if (feature.isEnabled()) {
                return true;
            }
        }
        return false;
    }

    /** Every frame. */
    static void update(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.level == null || !anyOn() && !SkyBlockChat.isEnabled()) {
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        String here = Settings.currentServer(minecraft);
        if (!here.equals(server)) {
            server = here;
            for (Feature feature : features()) {
                feature.clear();
            }
        }
        readChat(minecraft, now);
        if (now - lastReadMs >= 250) {
            lastReadMs = now;
            read(minecraft);
            readMenu(minecraft, now);
            checkTimers(minecraft, now);
            if (onSkyBlock) {
                for (Feature feature : features()) {
                    if (feature.isEnabled()) {
                        try {
                            feature.tick(minecraft, now);
                        } catch (RuntimeException exception) {
                            UraniumLog.log("skyblock: " + feature.name() + " failed: " + exception);
                        }
                    }
                }
            }
        }
    }

    private static void read(Minecraft minecraft) {
        Scoreboard scoreboard = minecraft.level.getScoreboard();
        Objective objective = scoreboard.getDisplayObjective(DisplaySlot.SIDEBAR);
        List<String> lines = new ArrayList<>();
        String title = "";
        if (objective != null) {
            title = plain(objective.getDisplayName());
            List<PlayerScoreEntry> entries = new ArrayList<>(scoreboard.listPlayerScores(objective));
            entries.removeIf(PlayerScoreEntry::isHidden);
            entries.sort((a, b) -> Integer.compare(b.value(), a.value()));
            for (PlayerScoreEntry entry : entries) {
                PlayerTeam team = scoreboard.getPlayersTeam(entry.owner());
                lines.add(plain(PlayerTeam.formatNameForTeam(team, entry.ownerName())));
            }
        }
        sidebar = lines;
        onSkyBlock = title.toUpperCase(Locale.ROOT).contains("SKYBLOCK") || title.toUpperCase(Locale.ROOT)
                .contains("SKIBLOCK");
        area = "";
        for (String line : lines) {
            int at = line.indexOf('⏣');
            if (at < 0) {
                at = line.indexOf('ф');
            }
            if (at >= 0) {
                area = line.substring(at + 1).trim();
            }
        }
        List<String> tabLines = new ArrayList<>();
        if (minecraft.getConnection() != null) {
            Collection<PlayerInfo> players = minecraft.getConnection().getListedOnlinePlayers();
            for (PlayerInfo info : players) {
                Component name = info.getTabListDisplayName();
                if (name != null) {
                    tabLines.add(plain(name));
                }
            }
        }
        tab = tabLines;
    }

    @SuppressWarnings("unchecked")
    private static void readChat(Minecraft minecraft, long now) {
        List<GuiMessage> messages;
        try {
            if (allMessages == null) {
                allMessages = net.minecraft.client.gui.components.ChatComponent.class.getDeclaredField("allMessages");
                allMessages.setAccessible(true);
            }
            messages = (List<GuiMessage>) allMessages.get(Mc.chat(minecraft));
        } catch (ReflectiveOperationException | RuntimeException exception) {
            return;
        }
        if (messages.isEmpty()) {
            lastSeen = null;
            return;
        }
        GuiMessage newest = messages.get(0);
        if (newest == lastSeen) {
            return;
        }
        List<String> fresh = new ArrayList<>();
        for (GuiMessage message : messages) {
            if (message == lastSeen || fresh.size() > 50) {
                break;
            }
            fresh.add(plain(message.content()));
        }
        boolean first = lastSeen == null;
        lastSeen = newest;
        if (first) {
            return; // what was there before you turned it on isn't news
        }
        for (int i = fresh.size() - 1; i >= 0; i--) {
            String line = fresh.get(i);
            if (line.startsWith("[SB] ") || line.startsWith("» ")) {
                continue; // our own answers
            }
            for (Feature feature : features()) {
                if (feature.isEnabled()) {
                    try {
                        feature.onChat(minecraft, line, now);
                    } catch (RuntimeException exception) {
                        UraniumLog.log("skyblock: " + feature.name() + " failed on chat: " + exception);
                    }
                }
            }
        }
    }

    /** The SkyBlock panel, from the HUD. */
    static void draw(GuiGraphicsExtractor graphics, Minecraft minecraft) {
        if (!onSkyBlock || minecraft.player == null || Mc.screen(minecraft) != null || !anyOn()) {
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        if (now < bannerUntilMs) {
            var pose = graphics.pose();
            pose.pushMatrix();
            pose.translate(minecraft.getWindow().getGuiScaledWidth() / 2f, 40);
            pose.scale(2f, 2f);
            graphics.centeredText(minecraft.font, bannerText, 0, 0, 0xFF000000 | bannerColor);
            pose.popMatrix();
        }
        SkyWaypoints.drawArrow(graphics, minecraft);
        drawPanel(graphics, minecraft, false);
    }

    /** Where the panel's title bar was last drawn: x, y, width, height (screen units). */
    static int[] titleBox = new int[4];

    /** The panel; editing (chat open) adds an outline and works with no helper lines yet. */
    static void drawPanel(GuiGraphicsExtractor graphics, Minecraft minecraft, boolean editing) {
        long now = System.nanoTime() / 1_000_000;
        // One block per helper, in one panel: a header, then the blocks split by thin lines,
        // in a second column when they don't fit the screen's height.
        List<List<String>> blocks = new ArrayList<>();
        for (Feature feature : features()) {
            if (feature.isEnabled()) {
                List<String> lines = new ArrayList<>();
                try {
                    feature.lines(minecraft, now, lines);
                } catch (RuntimeException exception) {
                    lines.clear(); // a helper that can't draw just shows nothing this frame
                }
                if (!lines.isEmpty()) {
                    blocks.add(lines);
                }
            }
        }
        if (blocks.isEmpty() && !editing) {
            return;
        }
        var font = minecraft.font;
        float scale = Math.max(0.5f, SkyBlockMode.PANEL_SIZE.low() / 100f);
        int maxWidth = Math.max(100, SkyBlockMode.PANEL_WIDTH.low());
        // Long lines are cut to the panel's width so one long line can't stretch it.
        for (List<String> block : blocks) {
            for (int i = 0; i < block.size(); i++) {
                String line = block.get(i);
                if (font.width(line) > maxWidth) {
                    block.set(i, font.plainSubstrByWidth(line, maxWidth - font.width("...")) + "§7...");
                }
            }
        }
        int maxHeight = (int) (minecraft.getWindow().getGuiScaledHeight() / scale) - 40;
        List<List<List<String>>> columns = new ArrayList<>();
        List<List<String>> column = new ArrayList<>();
        int used = 14;
        for (List<String> block : blocks) {
            int height = block.size() * 10 + 5;
            if (used + height > maxHeight && !column.isEmpty()) {
                columns.add(column);
                column = new ArrayList<>();
                used = 0;
            }
            column.add(block);
            used += height;
        }
        columns.add(column);
        String title = "SkyBlock" + (area.isEmpty() ? "" : " §7" + area)
                + (SkyBlockMode.isFolded() ? " §8[+]" : "");
        if (SkyBlockMode.isFolded()) {
            columns.clear();
            columns.add(new ArrayList<>());
        }
        var pose = graphics.pose();
        pose.pushMatrix();
        int screenWidth = minecraft.getWindow().getGuiScaledWidth();
        int screenHeightGui = minecraft.getWindow().getGuiScaledHeight();
        // Clean-minimal palette.
        int bg = 0xC80C0D10; // flat, semi-transparent body
        int border = 0x1AFFFFFF; // subtle 1px edge for definition
        int accent = 0xFF4ADE80; // used only for the title + its underline
        int sep = 0x14FFFFFF; // very faint divider between blocks
        int textColor = 0xFFE6E8EA; // soft off-white, easier on the eyes
        int pad = 6;
        // Measure every column first, so the whole panel can be kept on screen.
        int cols = columns.size();
        int[] colWidth = new int[cols];
        int[] colHeight = new int[cols];
        for (int c = 0; c < cols; c++) {
            int width = c == 0 ? font.width(title) : 0;
            int height = c == 0 ? 15 : 0; // title row + underline + gap
            for (List<String> block : columns.get(c)) {
                for (String line : block) {
                    width = Math.max(width, font.width(line));
                }
                height += block.size() * 10 + 5;
            }
            colWidth[c] = width + pad * 2;
            colHeight[c] = height + pad;
        }
        int totalWidth = 0;
        int maxColHeight = 0;
        for (int c = 0; c < cols; c++) {
            totalWidth += colWidth[c] + (c > 0 ? 4 : 0);
            maxColHeight = Math.max(maxColHeight, colHeight[c]);
        }
        // Fix: clamp by the panel's real size so right/bottom columns never clip off-edge.
        int panelW = Math.round(totalWidth * scale);
        int panelH = Math.round(maxColHeight * scale);
        int left = Math.max(0, Math.min(SkyBlockMode.panelX(), screenWidth - panelW));
        int topY = Math.max(0, Math.min(SkyBlockMode.panelY(), screenHeightGui - panelH));
        pose.translate(left, topY);
        pose.scale(scale, scale);
        int x = 0;
        for (int c = 0; c < cols; c++) {
            int width = colWidth[c];
            int height = colHeight[c];
            graphics.fill(x, 0, x + width, height, bg);
            graphics.outline(x, 0, width, height, border);
            int y = pad;
            if (c == 0) {
                graphics.text(font, title, x + pad, y, accent, false);
                y += 11;
                graphics.fill(x + pad, y, x + width - pad, y + 1, accent);
                y += 4;
            }
            boolean firstBlock = true;
            for (List<String> block : columns.get(c)) {
                if (!firstBlock) {
                    graphics.fill(x + pad, y, x + width - pad, y + 1, sep);
                }
                firstBlock = false;
                y += 3;
                for (String line : block) {
                    graphics.text(font, line, x + pad, y, textColor, true);
                    y += 10;
                }
                y += 2;
            }
            if (c == 0) {
                titleBox = new int[] {left, topY, Math.round(width * scale), Math.round((pad + 11) * scale)};
            }
            if (editing) {
                graphics.outline(x, 0, width, height, accent);
            }
            x += width + 4;
        }
        pose.popMatrix();
        if (editing) {
            graphics.text(font, "§7Drag the title to move it, click the title to fold it", left,
                    topY >= 11 ? topY - 10 : topY + Math.round(17 * scale) + 2, 0xFFFFFFFF, true);
        }
    }

    static String plain(Component component) {
        String text = ChatFormatting.stripFormatting(component.getString());
        return text == null ? "" : text;
    }

    static String plainText(String text) {
        String out = ChatFormatting.stripFormatting(text);
        return out == null ? "" : out;
    }

    static boolean onSkyBlock() {
        return onSkyBlock;
    }

    /** Where you are, from the sidebar (like "Dwarven Village"); empty if unknown. */
    static String area() {
        return area;
    }

    static List<String> sidebar() {
        return sidebar;
    }

    static List<String> tab() {
        return tab;
    }

    /** The first sidebar or tab line starting with this (like "Purse:"), its rest; or "". */
    static String value(String label) {
        for (List<String> lines : List.of(sidebar, tab)) {
            for (String line : lines) {
                String trimmed = line.trim();
                if (trimmed.startsWith(label)) {
                    return trimmed.substring(label.length()).trim();
                }
            }
        }
        return "";
    }

    /** A number from text like "1,234,567.8" or "12.5k" (NaN if none). */
    static double number(String text) {
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("(-?[0-9][0-9,]*\\.?[0-9]*)([kKmMbB]?)")
                .matcher(text);
        if (!m.find()) {
            return Double.NaN;
        }
        double value = Double.parseDouble(m.group(1).replace(",", ""));
        return switch (m.group(2).toLowerCase(Locale.ROOT)) {
            case "k" -> value * 1e3;
            case "m" -> value * 1e6;
            case "b" -> value * 1e9;
            default -> value;
        };
    }

    /** 1234567 as "1.23M". */
    static String shortNumber(double value) {
        double abs = Math.abs(value);
        if (abs >= 1e9) {
            return String.format(Locale.ROOT, "%.2fB", value / 1e9);
        }
        if (abs >= 1e6) {
            return String.format(Locale.ROOT, "%.2fM", value / 1e6);
        }
        if (abs >= 1e3) {
            return String.format(Locale.ROOT, "%.1fk", value / 1e3);
        }
        return String.format(Locale.ROOT, "%.0f", value);
    }

    /** 125 seconds as "2:05". */
    static String clock(long ms) {
        long s = Math.max(0, ms / 1000);
        return s >= 3600 ? String.format(Locale.ROOT, "%d:%02d:%02d", s / 3600, s / 60 % 60, s % 60)
                : String.format(Locale.ROOT, "%d:%02d", s / 60, s % 60);
    }

    static void reset() {
        if (features != null) {
            for (Feature feature : features) {
                feature.setEnabled(false);
            }
        }
        lastSeen = null;
        onSkyBlock = false;
    }
}
