package app;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.minecraft.world.item.ItemStack;

/** Loot helpers that put coin values on what drops. */
final class SkyLoot {
    private SkyLoot() {}

    /** The coin value of every RARE DROP line, said under it. */
    static final class DropValue extends SkyBlock.Feature {
        private static final Pattern DROP = Pattern.compile(
                "^(?:[A-Z ]*RARE DROP|PET DROP|RARE REWARD)! (?:\\(\\d+x\\) )?(.+?)(?: x(\\d+))?(?: \\(\\+[^)]*\\))?$");

        DropValue() {
            super("dropValue", "Drop Value", "Says what each rare drop is worth, right under the drop line");
        }

        @Override
        void onChat(Minecraft minecraft, String line, long now) {
            Matcher match = DROP.matcher(line.trim());
            if (!match.find()) {
                return;
            }
            String name = match.group(1).trim();
            int count = match.group(2) == null ? 1 : Integer.parseInt(match.group(2));
            SkyPrices.Key key = SkyPrices.keyByName(name);
            double each = key == null ? Double.NaN : SkyPrices.worth(key);
            if (Double.isNaN(each)) {
                return;
            }
            Mc.chat(minecraft).addClientSystemMessage(Component.literal("[SB] " + name + (count > 1 ? " x" + count : "")
                    + " is worth " + SkyMarket.coins(each * count)).withColor(0x4ADE80));
        }
    }

    /**
     * Loot tracker: what you picked up this session and its coin value per hour. It counts
     * items that appear in your inventory while no menu is open (so buying, storage and
     * crafting don't count) at their best sell price.
     */
    static final class Tracker extends SkyBlock.Feature {
        private Map<String, Integer> last;
        private final Map<String, Integer> gained = new HashMap<>();
        private final Map<String, Double> priceOf = new HashMap<>();
        private final Map<String, String> nameOf = new HashMap<>();
        private long startMs;
        private long nextMs;
        private long menuClosedMs;

        Tracker() {
            super("lootTracker", "Loot Tracker", "Coins of loot you picked up this session, and per hour");
        }

        @Override
        List<Modules.Row> rows() {
            return List.of(new Modules.Action(() -> "Reset loot", () -> {
                clear();
                gained.clear();
                startMs = 0;
            }));
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            if (minecraft.player == null) {
                return;
            }
            if (Mc.screen(minecraft) != null) {
                menuClosedMs = now;
                last = null; // whatever changes in a menu is buying, storage or crafting
                return;
            }
            if (now < nextMs || now - menuClosedMs < 1500) {
                return;
            }
            nextMs = now + 1000;
            Map<String, Integer> counts = new HashMap<>();
            var inventory = minecraft.player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                SkyPrices.Key key = SkyPrices.key(stack);
                if (key == null) {
                    continue;
                }
                String id = key.name();
                counts.merge(id, SkyPrices.count(stack), Integer::sum);
                double each = SkyPrices.worth(stack);
                if (!Double.isNaN(each)) {
                    priceOf.put(id, each);
                }
                nameOf.put(id, key.name());
            }
            if (last != null) {
                for (Map.Entry<String, Integer> entry : counts.entrySet()) {
                    int more = entry.getValue() - last.getOrDefault(entry.getKey(), 0);
                    if (more > 0 && priceOf.containsKey(entry.getKey())) {
                        gained.merge(entry.getKey(), more, Integer::sum);
                        if (startMs == 0) {
                            startMs = now;
                        }
                    }
                }
            }
            last = counts;
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            if (gained.isEmpty()) {
                return;
            }
            double total = 0;
            String best = "";
            double bestValue = 0;
            for (Map.Entry<String, Integer> entry : gained.entrySet()) {
                double value = priceOf.getOrDefault(entry.getKey(), 0.0) * entry.getValue();
                total += value;
                if (value > bestValue) {
                    bestValue = value;
                    best = nameOf.getOrDefault(entry.getKey(), entry.getKey()) + " x" + entry.getValue();
                }
            }
            long ms = Math.max(1, now - startMs);
            out.add("§6Loot §f" + SkyMarket.coins(total) + (ms > 60_000
                    ? " §7(" + SkyMarket.coins(total * 3_600_000.0 / ms) + "/h)" : ""));
            if (!best.isEmpty()) {
                out.add("§7 best: " + best);
            }
        }

        @Override
        void clear() {
            last = null; // a lobby change keeps the session's loot
        }
    }
}
