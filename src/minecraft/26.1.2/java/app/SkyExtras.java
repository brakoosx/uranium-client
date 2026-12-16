package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.item.ItemStack;

/** Small panel helpers for things that keep catching players out. */
final class SkyExtras {
    private SkyExtras() {}

    /** Drill fuel left on the held drill, red under a fifth. */
    static final class DrillFuel extends SkyBlock.Feature {
        private static final Pattern FUEL = Pattern.compile("Fuel: ([0-9,]+)/([0-9,.]+[kK]?)");
        private boolean warned;

        DrillFuel() {
            super("drillFuel", "Drill Fuel", "Fuel left on the drill in your hand; a warning when it runs low");
        }

        private static double[] fuel(Minecraft minecraft) {
            if (minecraft.player == null) {
                return null;
            }
            for (String line : SkyBlock.lore(minecraft.player.getMainHandItem())) {
                Matcher match = FUEL.matcher(line);
                if (match.find()) {
                    return new double[] {SkyBlock.number(match.group(1)), SkyBlock.number(match.group(2))};
                }
            }
            return null;
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            double[] fuel = fuel(minecraft);
            if (fuel == null || fuel[1] <= 0) {
                return;
            }
            boolean low = fuel[0] / fuel[1] < 0.2;
            if (low && !warned) {
                SkyBlock.banner(minecraft, "Drill fuel low: " + SkyBlock.shortNumber(fuel[0]), 0xFFAA00);
            }
            warned = low;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            double[] fuel = fuel(minecraft);
            if (fuel != null && fuel[1] > 0) {
                out.add((fuel[0] / fuel[1] < 0.2 ? "§cFuel " : "§2Fuel §f") + SkyBlock.shortNumber(fuel[0]) + "§7/"
                        + SkyBlock.shortNumber(fuel[1]));
            }
        }
    }

    /** A banner the moment your inventory fills up, so drops stop going nowhere. */
    static final class FullInventory extends SkyBlock.Feature {
        private boolean full;

        FullInventory() {
            super("fullInventory", "Full Inventory", "A banner when your inventory fills up, so drops don't vanish");
        }

        private static int free(LocalPlayer player) {
            int free = 0;
            for (int i = 0; i < 36; i++) {
                if (player.getInventory().getItem(i).isEmpty()) {
                    free++;
                }
            }
            return free;
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (minecraft.player == null) {
                return;
            }
            boolean nowFull = free(minecraft.player) == 0;
            if (nowFull && !full) {
                SkyBlock.banner(minecraft, "Inventory full", 0xFF5555);
            }
            full = nowFull;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (minecraft.player != null) {
                int free = free(minecraft.player);
                if (free <= 3) {
                    out.add(free == 0 ? "§cInventory full" : "§6" + free + " free slot" + (free == 1 ? "" : "s"));
                }
            }
        }
    }

    /**
     * Price alerts from config/uranium-price-alerts.txt, one per line: an item name or id,
     * "below" or "above", and a price ("Enchanted Diamond below 1200", "HYPERION above 600m").
     * A banner once each time the price crosses it.
     */
    static final class PriceAlerts extends SkyBlock.Feature {
        private static final Pattern LINE = Pattern.compile("(?i)^(.+?)\\s+(below|above)\\s+([0-9,.]+[kmb]?)$");
        private final Map<String, Boolean> crossed = new HashMap<>();
        private long nextMs;
        private final List<String> showing = new ArrayList<>();

        PriceAlerts() {
            super("priceAlerts", "Price Alerts", "Your price lines in config/uranium-price-alerts.txt: a banner when one is hit");
        }

        private static Path file(Minecraft minecraft) {
            return minecraft.gameDirectory.toPath().resolve("config").resolve("uranium-price-alerts.txt");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (now < nextMs) {
                return;
            }
            nextMs = now + 10_000;
            Path path = file(minecraft);
            List<String> lines;
            try {
                if (!Files.exists(path)) {
                    Files.writeString(path, "# One alert per line: item name or id, below or above, price.\n"
                            + "# Enchanted Diamond below 1200\n# HYPERION above 600m\n");
                }
                lines = Files.readAllLines(path);
            } catch (IOException error) {
                return;
            }
            showing.clear();
            for (String raw : lines) {
                Matcher match = LINE.matcher(raw.trim());
                if (raw.startsWith("#") || !match.matches()) {
                    continue;
                }
                String item = match.group(1).trim();
                SkyPrices.Key key = SkyPrices.keyByName(item);
                if (key == null) {
                    String id = item.toUpperCase(Locale.ROOT).replace(' ', '_');
                    key = new SkyPrices.Key(id, id, id, id, item);
                }
                SkyPrices.Bazaar bazaar = SkyPrices.bazaar(key);
                double price = bazaar != null ? bazaar.buy() : SkyPrices.bin(key);
                if (Double.isNaN(price)) {
                    continue;
                }
                boolean below = match.group(2).equalsIgnoreCase("below");
                double limit = SkyBlock.number(match.group(3));
                boolean hit = below ? price < limit : price > limit;
                if (hit && !crossed.getOrDefault(raw, false)) {
                    SkyBlock.banner(minecraft, item + " is " + SkyMarket.coins(price), 0x55FF55);
                }
                crossed.put(raw, hit);
                showing.add((hit ? "§a" : "§7") + item + " §f" + SkyMarket.coins(price) + " §8(" + match.group(2)
                        + " " + match.group(3) + ")");
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (!showing.isEmpty()) {
                out.add("§aPrice alerts");
                for (int i = 0; i < showing.size() && i < 5; i++) {
                    out.add(" " + showing.get(i));
                }
            }
        }
    }

    /** A banner when a bazaar item you carry moves 15% since you first saw it this session. */
    static final class PriceMoves extends SkyBlock.Feature {
        private final Map<String, Double> first = new HashMap<>();
        private final Map<String, Integer> told = new HashMap<>();
        private long nextMs;

        PriceMoves() {
            super("priceMoves", "Price Moves", "A banner when a bazaar item you carry rises or drops 15% this session");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (now < nextMs || minecraft.player == null) {
                return;
            }
            nextMs = now + 30_000;
            for (int i = 0; i < 36; i++) {
                ItemStack stack = minecraft.player.getInventory().getItem(i);
                SkyPrices.Key key = SkyPrices.key(stack);
                SkyPrices.Bazaar bazaar = SkyPrices.bazaar(key);
                if (bazaar == null || bazaar.sell() <= 0) {
                    continue;
                }
                double start = first.computeIfAbsent(key.bazaar(), id -> bazaar.sell());
                double change = (bazaar.sell() - start) / start;
                int step = (int) (change / 0.15);
                if (step != 0 && step != told.getOrDefault(key.bazaar(), 0)) {
                    told.put(key.bazaar(), step);
                    SkyBlock.banner(minecraft, key.name() + (change > 0 ? " up " : " down ")
                            + Math.round(Math.abs(change) * 100) + "%", change > 0 ? 0x55FF55 : 0xFF5555);
                }
            }
        }
    }

    /** Which lobby you're in (from the sidebar) and for how long. */
    static final class Lobby extends SkyBlock.Feature {
        private static final Pattern DATE_LINE = Pattern.compile("\\d{2}/\\d{2}/\\d{2}\\s+(\\S+)");
        private String lobby = "";
        private long sinceMs;

        Lobby() {
            super("lobby", "Lobby", "Which lobby you're in and how long you've been there");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            for (String line : SkyBlock.sidebar()) {
                Matcher match = DATE_LINE.matcher(line);
                if (match.find()) {
                    if (!match.group(1).equals(lobby)) {
                        lobby = match.group(1);
                        sinceMs = now;
                    }
                    return;
                }
            }
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (!lobby.isEmpty()) {
                out.add("§7Lobby §f" + lobby + " §7for " + SkyBlock.clock(now - sinceMs));
            }
        }

        @Override
        void clear() {
            lobby = "";
        }
    }

    /** A banner after 4 minutes without moving or turning, before an idle kick surprises you. */
    static final class Idle extends SkyBlock.Feature {
        private double lastX;
        private double lastZ;
        private float lastYaw;
        private long stillSinceMs;
        private long warnedMs;

        Idle() {
            super("idle", "Idle Warning", "A banner after 4 minutes without moving, before you get sent to limbo");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            LocalPlayer player = minecraft.player;
            if (player == null) {
                return;
            }
            boolean moved = Math.abs(player.getX() - lastX) > 0.1 || Math.abs(player.getZ() - lastZ) > 0.1
                    || Math.abs(player.getYRot() - lastYaw) > 1;
            lastX = player.getX();
            lastZ = player.getZ();
            lastYaw = player.getYRot();
            if (moved || stillSinceMs == 0) {
                stillSinceMs = now;
                return;
            }
            if (now - stillSinceMs > 240_000 && now - warnedMs > 60_000) {
                warnedMs = now;
                SkyBlock.banner(minecraft, "Idle for " + SkyBlock.clock(now - stillSinceMs), 0xFFAA00);
            }
        }
    }
}
