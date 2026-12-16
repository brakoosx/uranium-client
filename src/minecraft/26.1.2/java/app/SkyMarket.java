package app;

import java.lang.reflect.Field;
import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.regex.Pattern;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.fabric.api.client.screen.v1.ScreenMouseEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.world.inventory.ChestMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * SkyBlock Mode's market tools, drawn over any open menu (they only show things):
 * - Price box: hover an item to see its bazaar, auction and NPC prices and the best place
 *   to sell it, after fees.
 * - Chest profit: open a dungeon or Kuudra reward chest to see what's inside is worth,
 *   what opening it costs, and your gain or loss.
 * - Price chart: shift + right-click an item for its price as candles on a grid (a day or a
 *   week), with the trend and whether it's near its low or high.
 */
final class SkyMarket {
    private static final int BACK = 0xF0101214;
    private static final int EDGE = 0xFF2A2F36;
    private static final int ACCENT = 0xFF4ADE80;
    private static final int UP = 0xFF4ADE80;
    private static final int DOWN = 0xFFF87171;
    private static final int GRID = 0x22FFFFFF;
    private static final Pattern REWARD_CHEST = Pattern.compile(
            "(?i)\\b(wood|wooden|gold|diamond|emerald|obsidian|bedrock|paid|free)\\s+chest\\b");
    private static final Pattern STORAGE = Pattern.compile(
            "(?i)(backpack|ender chest|^chest$|large chest|minion|sack|storage|personal vault|accessory bag)");
    private static final AtomicBoolean REGISTERED = new AtomicBoolean();
    /** The smaller tools drawn on menu slots: saved id, menu label, on. */
    static final String[][] TOOLS = {
            {"containerWorth", "Container worth"},
            {"auctionBadges", "Auction deal badges"},
            {"bazaarMargins", "Bazaar margins on slots"},
            {"npcFlips", "NPC shop flips"},
            {"bazaarOrders", "Bazaar order check"},
            {"bookLabels", "Book labels"},
            {"itemLabels", "Item labels (pet level, stars, minion tier)"},
            {"currencyValue", "Coins per bit, copper, mote"},
            {"tradeValue", "Trade window value"},
            {"auctionHelp", "Auction price helper"}};
    static final boolean[] TOOL_ON = {true, true, true, true, true, true, true, true, true, true};
    private static final Pattern PET_LEVEL = Pattern.compile("^\\[Lvl (\\d+)]");
    private static final Pattern MINION_TIER = Pattern.compile("_GENERATOR_(\\d+)$");
    private static final Pattern CURRENCY = Pattern.compile("^([0-9,.]+[kKmM]?) (Bits|Copper|Motes|Gems|North Stars)$");
    private static volatile boolean active;
    private static volatile boolean priceBox = true;
    private static volatile boolean chestProfit = true;
    private static volatile boolean chart = true;
    // Render thread only.
    private static SkyPrices.Key chartKey;
    private static Screen chartScreen;
    private static String chartRange = "week";
    private static int[] chartArea = new int[4];
    private static final List<int[]> RANGE_BUTTONS = new ArrayList<>();
    private static Field hoveredSlot;
    private static Field leftPos;
    private static Field topPos;
    private static Field imageWidth;

    private SkyMarket() {}

    /** Hooks into every menu once; unload just switches it off. */
    static void install() {
        active = true;
        if (!REGISTERED.compareAndSet(false, true)) {
            return;
        }
        try {
            ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
                if (screen instanceof net.minecraft.client.gui.screens.ChatScreen) {
                    ScreenEvents.afterExtract(screen).register((s, graphics, mouseX, mouseY, delta) -> {
                        if (active) {
                            try {
                                SkyBlockMode.drawInChat(graphics, mouseX, mouseY);
                            } catch (RuntimeException error) {
                                // never take the chat down
                            }
                        }
                    });
                    ScreenMouseEvents.allowMouseClick(screen).register((s, event) ->
                            !active || !SkyBlockMode.grab(event.x(), event.y(), event.button()));
                }
                if (screen instanceof AbstractContainerScreen<?>) {
                    ScreenEvents.afterExtract(screen).register(SkyMarket::afterDraw);
                    ScreenMouseEvents.allowMouseClick(screen).register(SkyMarket::allowClick);
                }
            });
        } catch (RuntimeException | LinkageError error) {
            UraniumLog.log("skyblock market: Fabric screen events missing, price tools off: " + error);
        }
    }

    static void uninstall() {
        active = false;
        chartKey = null;
        chartScreen = null;
    }

    private static boolean running() {
        return active && SkyBlockMode.isEnabled() && SkyBlock.onSkyBlock();
    }

    // ---------------------------------------------------------------- drawing

    private static void afterDraw(Screen screen, GuiGraphicsExtractor graphics, int mouseX, int mouseY, float delta) {
        if (!running() || !(screen instanceof AbstractContainerScreen<?> container)) {
            chartKey = null;
            return;
        }
        try {
            SkyPrices.refresh();
            Minecraft minecraft = Minecraft.getInstance();
            if (chartKey != null && chartScreen == screen) {
                drawChart(graphics, minecraft.font, screen);
                return;
            }
            chartKey = null;
            if (chestProfit) {
                drawChestProfit(graphics, minecraft.font, container);
            }
            drawSlotTools(graphics, minecraft.font, container);
            Slot slot = hovered(container);
            if (priceBox && slot != null && slot.hasItem()) {
                drawPriceBox(graphics, minecraft.font, container, slot.getItem());
            }
        } catch (RuntimeException error) {
            // a drawing bug never takes the menu down
        }
    }

    private static boolean allowClick(Screen screen, MouseButtonEvent event) {
        if (!running()) {
            return true;
        }
        if (chartKey != null && chartScreen == screen) {
            for (int[] button : RANGE_BUTTONS) {
                if (inside(event.x(), event.y(), button)) {
                    chartRange = button[4] == 0 ? "day" : "week";
                    return false;
                }
            }
            if (!inside(event.x(), event.y(), chartArea)) {
                chartKey = null;
            }
            return false;
        }
        if (chart && event.button() == 1 && event.hasShiftDown()
                && screen instanceof AbstractContainerScreen<?> container) {
            Slot slot = hovered(container);
            SkyPrices.Key key = slot == null || !slot.hasItem() ? null : SkyPrices.key(slot.getItem());
            if (key != null) {
                chartKey = key;
                chartScreen = screen;
                return false;
            }
        }
        return true;
    }

    private static boolean inside(double x, double y, int[] box) {
        return x >= box[0] && x < box[0] + box[2] && y >= box[1] && y < box[1] + box[3];
    }

    /** Coins: "2.3" under 10, else "1.2k", "3.45M". */
    static String coins(double value) {
        if (Double.isNaN(value)) {
            return "-";
        }
        return Math.abs(value) < 10 ? String.format(Locale.ROOT, "%.1f", value) : SkyBlock.shortNumber(value);
    }

    /** A box of lines with a coloured top edge. */
    private static void box(GuiGraphicsExtractor graphics, Font font, int x, int y, List<String> lines) {
        int width = 0;
        for (String line : lines) {
            width = Math.max(width, font.width(line));
        }
        int height = lines.size() * 10 + 6;
        graphics.fill(x, y, x + width + 10, y + height, BACK);
        graphics.fill(x, y, x + width + 10, y + 1, ACCENT);
        graphics.outline(x, y, width + 10, height, EDGE);
        int lineY = y + 4;
        for (String line : lines) {
            graphics.text(font, line, x + 5, lineY, 0xFFFFFFFF, true);
            lineY += 10;
        }
    }

    private static int boxWidth(Font font, List<String> lines) {
        int width = 0;
        for (String line : lines) {
            width = Math.max(width, font.width(line));
        }
        return width + 10;
    }

    private static void drawPriceBox(GuiGraphicsExtractor graphics, Font font, AbstractContainerScreen<?> screen,
            ItemStack stack) {
        SkyPrices.Key key = SkyPrices.key(stack);
        if (key == null) {
            return;
        }
        List<String> lines = new ArrayList<>();
        lines.add("§f" + key.name());
        String problem = SkyPrices.problem();
        if (!problem.isEmpty()) {
            lines.add("§7" + problem);
            place(graphics, font, screen, lines, true);
            return;
        }
        SkyPrices.Bazaar bazaar = SkyPrices.bazaar(key);
        if (bazaar != null) {
            lines.add("§eBazaar §7buy §f" + coins(bazaar.buy()) + " §7sell §f" + coins(bazaar.sell()));
            double margin = (bazaar.buy() - bazaar.sell()) - bazaar.buy() * 0.0125;
            if (bazaar.buy() > 0) {
                lines.add("§7  flip margin " + (margin > 0 ? "§a" : "§c") + coins(margin) + String.format(
                        Locale.ROOT, " §7(%.1f%%)", margin * 100 / bazaar.buy()) + " §7· "
                        + SkyBlock.shortNumber(Math.min(bazaar.buyWeek(), bazaar.sellWeek())) + " a week");
            }
        }
        double bin = SkyPrices.bin(key);
        if (!Double.isNaN(bin)) {
            lines.add("§6Auction §7lowest BIN §f" + coins(bin));
        }
        double npc = SkyPrices.npc(key);
        if (!Double.isNaN(npc)) {
            lines.add("§bNPC §7pays §f" + coins(npc));
        }
        List<SkyPrices.Sale> sales = SkyPrices.sales(key);
        if (sales.isEmpty()) {
            lines.add("§7No price anywhere (can't be sold?)");
        } else {
            SkyPrices.Sale best = sales.get(0);
            lines.add("§aBest: " + best.where() + " §f" + coins(best.each()) + " §7each, " + best.note());
            if (sales.size() > 1 && sales.get(1).each() >= best.each() * 0.95) {
                lines.add("§7  " + sales.get(1).where() + " pays about the same: sell it anywhere");
            }
            int count = SkyPrices.count(stack);
            if (count > 1) {
                lines.add("§7  x" + count + " = §f" + coins(best.each() * count));
            }
            for (SkyPrices.Sale sale : sales) {
                if (sale.where().equals("Bazaar sell offer") && best.where().equals("Bazaar sell offer")
                        && bazaar != null && bazaar.sell() > 0) {
                    lines.add("§7  an offer pays §f" + coins(sale.each() - bazaar.sell() * (1 - 0.0125))
                            + " §7more than selling instantly");
                }
            }
            if (bazaar != null && Math.min(bazaar.buyWeek(), bazaar.sellWeek()) < 1000) {
                lines.add("§c  barely trades: an order may sit for a long time");
            }
            if (bazaar != null && !Double.isNaN(npc) && bazaar.buy() > 0 && bazaar.buy() < npc) {
                lines.add("§aBuy on bazaar, sell to NPC: +" + coins(npc - bazaar.buy()) + " each");
            }
        }
        var data = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (data != null) {
            var tag = data.copyTag();
            int potato = tag.getIntOr("hot_potato_count", -1);
            if (potato >= 0) {
                lines.add("§7Potato books §f" + Math.min(potato, 10) + "/10"
                        + (potato > 10 ? " §7+ fuming §f" + (potato - 10) + "/5" : ""));
            }
            if (tag.getIntOr("rarity_upgrades", 0) > 0) {
                lines.add("§dRecombobulated");
            }
            String id = tag.getStringOr("id", "");
            if (!id.isEmpty()) {
                lines.add("§8" + id);
            }
        }
        if (chart) {
            lines.add("§8Shift + right-click: price chart");
        }
        place(graphics, font, screen, lines, true);
    }

    /** Left of the menu (or right if there's no room). */
    private static void place(GuiGraphicsExtractor graphics, Font font, AbstractContainerScreen<?> screen,
            List<String> lines, boolean left) {
        int width = boxWidth(font, lines);
        int menuLeft = field(screen, "leftPos");
        int menuTop = field(screen, "topPos");
        int menuWidth = field(screen, "imageWidth");
        int x = left ? menuLeft - width - 6 : menuLeft + menuWidth + 6;
        if (x < 2) {
            x = left ? menuLeft + menuWidth + 6 : 2;
        }
        if (x + width > screen.width - 2) {
            x = Math.max(2, screen.width - width - 2);
        }
        box(graphics, font, x, Math.max(2, menuTop), lines);
    }

    private static void drawChestProfit(GuiGraphicsExtractor graphics, Font font, AbstractContainerScreen<?> screen) {
        if (!(screen.getMenu() instanceof ChestMenu menu)
                || !REWARD_CHEST.matcher(SkyBlock.plain(screen.getTitle())).find()) {
            return;
        }
        int own = menu.getRowCount() * 9;
        double cost = Double.NaN;
        double value = 0;
        int unknown = 0;
        record Row(String name, double worth) {}
        List<Row> rows = new ArrayList<>();
        for (int i = 0; i < own && i < menu.slots.size(); i++) {
            ItemStack stack = menu.slots.get(i).getItem();
            String name = SkyBlock.name(stack);
            if (stack.isEmpty() || name.isBlank()) {
                continue;
            }
            List<String> lore = SkyBlock.lore(stack);
            int costAt = lore.indexOf("Cost");
            if (costAt >= 0) {
                cost = 0;
                for (int j = costAt + 1; j < lore.size() && !lore.get(j).isBlank(); j++) {
                    String line = lore.get(j);
                    if (line.contains("Coins")) {
                        cost += Math.max(0, SkyBlock.number(line));
                    } else if (line.contains("Dungeon Chest Key")) {
                        double key = SkyPrices.bazaarInstantBuy("DUNGEON_CHEST_KEY");
                        cost += Double.isNaN(key) ? 0 : key;
                    }
                }
                continue;
            }
            if (name.equals("Close") || name.equals("Go Back") || name.startsWith("Reroll")) {
                continue;
            }
            double each = SkyPrices.worth(stack);
            int count = SkyPrices.count(stack);
            if (Double.isNaN(each)) {
                unknown++;
                rows.add(new Row(name, Double.NaN));
            } else {
                value += each * count;
                rows.add(new Row(name, each * count));
            }
        }
        if (Double.isNaN(cost) || rows.isEmpty()) {
            return; // not a reward chest (no cost to open)
        }
        rows.sort((a, b) -> Double.compare(Double.isNaN(b.worth()) ? -1 : b.worth(),
                Double.isNaN(a.worth()) ? -1 : a.worth()));
        List<String> lines = new ArrayList<>();
        lines.add("§fChest profit");
        String problem = SkyPrices.problem();
        if (!problem.isEmpty()) {
            lines.add("§7" + problem);
        }
        for (Row row : rows) {
            lines.add("§7" + row.name() + " §f" + coins(row.worth()));
        }
        lines.add("§7Value §f" + coins(value) + (unknown > 0 ? " §8(+" + unknown + " unpriced)" : ""));
        lines.add("§7Cost §f" + (cost == 0 ? "free" : coins(cost)));
        double profit = value - cost;
        lines.add((profit >= 0 ? "§aGain +" : "§cLoss ") + coins(profit));
        place(graphics, font, screen, lines, false);
    }

    private static boolean tool(String id) {
        for (int i = 0; i < TOOLS.length; i++) {
            if (TOOLS[i][0].equals(id)) {
                return TOOL_ON[i];
            }
        }
        return false;
    }

    /** Half-size text, for labels on a 16-pixel slot. */
    private static void small(GuiGraphicsExtractor graphics, Font font, String text, int x, int y, int color) {
        var pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(x, y);
        pose.scale(0.5f, 0.5f);
        graphics.text(font, text, 0, 0, color, true);
        pose.popMatrix();
    }

    /** "Price per unit: 1,234.5 coins" style lore value; NaN if missing. */
    private static double loreNumber(List<String> lore, String label) {
        for (String line : lore) {
            if (line.startsWith(label)) {
                return SkyBlock.number(line.substring(label.length()));
            }
        }
        return Double.NaN;
    }

    private static void drawSlotTools(GuiGraphicsExtractor graphics, Font font, AbstractContainerScreen<?> screen) {
        String title = SkyBlock.plain(screen.getTitle());
        int left = field(screen, "leftPos");
        int top = field(screen, "topPos");
        boolean chestMenu = screen.getMenu() instanceof ChestMenu;
        int own = screen.getMenu() instanceof ChestMenu menu ? menu.getRowCount() * 9 : 0;
        boolean auction = chestMenu && title.contains("Auction");
        boolean bazaarMenu = chestMenu && title.startsWith("Bazaar");
        boolean orders = chestMenu && title.contains("Bazaar Orders");
        boolean rewardChest = REWARD_CHEST.matcher(title).find();
        boolean storage = chestMenu && STORAGE.matcher(title).find();
        boolean trade = chestMenu && title.startsWith("You ");
        boolean auctionCreate = chestMenu && title.contains("Create") && title.contains("Auction");
        double give = 0;
        double get = 0;
        int unpricedTrade = 0;
        ItemStack selling = null;
        double containerTotal = 0;
        int priced = 0;
        int outbid = 0;
        int undercut = 0;
        List<Slot> slots = screen.getMenu().slots;
        for (int i = 0; i < slots.size(); i++) {
            Slot slot = slots.get(i);
            ItemStack stack = slot.getItem();
            if (stack.isEmpty()) {
                continue;
            }
            int x = left + slot.x;
            int y = top + slot.y;
            boolean inChest = i < own;
            if (tool("bookLabels") && SkyPrices.skyId(stack).equals("ENCHANTED_BOOK")) {
                String label = bookLabel(stack);
                if (!label.isEmpty()) {
                    small(graphics, font, label, x, y, 0xFFFFD24A);
                }
            }
            if (tool("itemLabels")) {
                String label = itemLabel(stack);
                if (!label.isEmpty()) {
                    small(graphics, font, label, x, y, 0xFFFFD24A);
                }
            }
            if (!inChest) {
                continue;
            }
            List<String> lore = SkyBlock.lore(stack);
            if (storage && tool("containerWorth")) {
                double each = SkyPrices.worth(stack);
                if (!Double.isNaN(each)) {
                    double stored = loreNumber(lore, "Stored:");
                    containerTotal += each * (Double.isNaN(stored) ? SkyPrices.count(stack) : stored);
                    priced++;
                }
            }
            if (auction && tool("auctionBadges")) {
                double price = loreNumber(lore, "Buy it now:");
                double bin = SkyPrices.bin(SkyPrices.key(stack));
                if (!Double.isNaN(price) && !Double.isNaN(bin) && bin > 0 && title.contains("Manage Auctions")) {
                    boolean beaten = price > bin + 0.5;
                    graphics.outline(x - 1, y - 1, 18, 18, beaten ? 0xFFF87171 : 0xFF4ADE80);
                    small(graphics, font, beaten ? "undercut" : "lowest", x, y + 12, beaten ? 0xFFF87171 : 0xFF4ADE80);
                } else if (!Double.isNaN(price) && !Double.isNaN(bin) && bin > 0) {
                    int color = price <= bin * 1.02 ? 0xFF4ADE80 : price >= bin * 1.3 ? 0xFFF87171 : 0;
                    if (color != 0) {
                        graphics.outline(x - 1, y - 1, 18, 18, color);
                        small(graphics, font, price <= bin * 1.02 ? "low" : "+" + Math.round((price / bin - 1) * 100)
                                + "%", x, y + 12, color);
                    }
                }
            }
            if (bazaarMenu && !orders && tool("bazaarMargins")) {
                SkyPrices.Bazaar bazaar = SkyPrices.bazaar(SkyPrices.key(stack));
                if (bazaar != null && bazaar.buy() > 0) {
                    double margin = (bazaar.buy() - bazaar.sell() - bazaar.buy() * 0.0125) / bazaar.buy() * 100;
                    small(graphics, font, String.format(Locale.ROOT, "%.0f%%", margin), x, y + 12,
                            margin > 0 ? 0xFFFFD24A : 0xFF888888);
                }
            }
            if (orders && tool("bazaarOrders")) {
                String name = SkyBlock.name(stack);
                boolean buy = name.startsWith("BUY ");
                if (buy || name.startsWith("SELL ")) {
                    SkyPrices.Bazaar bazaar = SkyPrices.bazaar(SkyPrices.keyByName(name.substring(buy ? 4 : 5)));
                    double price = loreNumber(lore, "Price per unit:");
                    if (bazaar != null && !Double.isNaN(price)) {
                        boolean beaten = buy ? bazaar.sell() > price + 0.05 : bazaar.buy() < price - 0.05;
                        if (beaten) {
                            if (buy) {
                                outbid++;
                            } else {
                                undercut++;
                            }
                        }
                        graphics.outline(x - 1, y - 1, 18, 18, beaten ? 0xFFF87171 : 0xFF4ADE80);
                        small(graphics, font, beaten ? (buy ? "outbid" : "undercut") : "top", x, y + 12,
                                beaten ? 0xFFF87171 : 0xFF4ADE80);
                    }
                }
            }
            if (trade && tool("tradeValue")) {
                int column = i % 9;
                double worth = coinsItem(stack);
                if (Double.isNaN(worth)) {
                    double each = SkyPrices.worth(stack);
                    worth = Double.isNaN(each) ? Double.NaN : each * SkyPrices.count(stack);
                }
                if (column < 4 && !Double.isNaN(worth)) {
                    give += worth;
                } else if (column > 4 && !Double.isNaN(worth)) {
                    get += worth;
                } else if (column != 4 && SkyPrices.key(stack) != null) {
                    unpricedTrade++;
                }
            }
            if (selling == null && auctionCreate && !SkyPrices.skyId(stack).isEmpty()) {
                selling = stack;
            }
            if (tool("currencyValue") && !auction && !bazaarMenu) {
                int costAt = lore.indexOf("Cost");
                if (costAt >= 0 && costAt + 1 < lore.size()) {
                    java.util.regex.Matcher money = CURRENCY.matcher(lore.get(costAt + 1).trim());
                    double each = SkyPrices.worth(stack);
                    if (money.matches() && !Double.isNaN(each)) {
                        double amount = SkyBlock.number(money.group(1));
                        if (amount > 0) {
                            String unit = switch (money.group(2)) {
                                case "Bits" -> "bit";
                                case "Copper" -> "cu";
                                case "Motes" -> "mote";
                                case "Gems" -> "gem";
                                default -> "star";
                            };
                            small(graphics, font, coins(each * stack.getCount() / amount) + "/" + unit, x, y + 12,
                                    0xFF7DD3FC);
                        }
                    }
                }
            }
            if (!rewardChest && !auction && !bazaarMenu && tool("npcFlips")) {
                int costAt = lore.indexOf("Cost");
                if (costAt >= 0 && costAt + 1 < lore.size() && lore.get(costAt + 1).endsWith("Coins")
                        && (costAt + 2 >= lore.size() || lore.get(costAt + 2).isBlank())) {
                    double cost = SkyBlock.number(lore.get(costAt + 1));
                    double each = SkyPrices.worth(stack);
                    double profit = each * stack.getCount() - cost;
                    if (!Double.isNaN(profit) && cost > 0 && profit > Math.max(1, cost * 0.05)) {
                        graphics.outline(x - 1, y - 1, 18, 18, 0xFF4ADE80);
                        small(graphics, font, "+" + coins(profit), x, y + 12, 0xFF4ADE80);
                    }
                }
            }
        }
        if (trade && tool("tradeValue") && give + get > 0) {
            double difference = get - give;
            place(graphics, font, screen, List.of("§fTrade", "§7You give §f" + coins(give), "§7You get §f" + coins(get),
                    (difference >= 0 ? "§aYou gain +" : "§cYou lose ") + coins(difference)
                            + (unpricedTrade > 0 ? " §8(" + unpricedTrade + " unpriced)" : ""),
                    give > 0 && get < give * 0.5 ? "§c§lCheck this trade: you get under half back" : "§8"), false);
        }
        if (selling != null && tool("auctionHelp")) {
            SkyPrices.Key key = SkyPrices.key(selling);
            double bin = SkyPrices.bin(key);
            if (!Double.isNaN(bin)) {
                double ask = Math.max(1, Math.floor(bin * 0.999));
                place(graphics, font, screen, List.of("§f" + key.name(), "§7Lowest BIN §f" + coins(bin),
                        "§7List at §a" + coins(ask) + " §7to be the cheapest",
                        "§7You'd get §f" + coins(ask - SkyPrices.auctionFee(ask)) + " §7after fees"), false);
            }
        }
        if (storage && tool("containerWorth") && priced > 0) {
            place(graphics, font, screen, List.of("§f" + title, "§7Worth §6" + coins(containerTotal),
                    "§8" + priced + " priced stacks"), false);
        }
        if (orders && tool("bazaarOrders") && outbid + undercut > 0) {
            place(graphics, font, screen, List.of("§fYour orders",
                    (outbid > 0 ? "§c" + outbid + " buy order" + (outbid == 1 ? "" : "s") + " outbid" : "§aBuy orders on top"),
                    (undercut > 0 ? "§c" + undercut + " sell offer" + (undercut == 1 ? "" : "s") + " undercut"
                            : "§aSell offers on top")), false);
        }
    }

    /** A coins pile in a trade ("1.5M coins"); NaN if it isn't one. */
    private static double coinsItem(ItemStack stack) {
        String name = SkyBlock.name(stack);
        return name.toLowerCase(Locale.ROOT).endsWith(" coins") ? SkyBlock.number(name) : Double.NaN;
    }

    /** Pet level, dungeon stars and minion tier for a slot corner; "" for none. */
    private static String itemLabel(ItemStack stack) {
        java.util.regex.Matcher pet = PET_LEVEL.matcher(SkyBlock.name(stack));
        if (pet.find()) {
            return pet.group(1);
        }
        String id = SkyPrices.skyId(stack);
        java.util.regex.Matcher minion = MINION_TIER.matcher(id);
        if (minion.find()) {
            return "T" + minion.group(1);
        }
        var data = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (data != null) {
            var tag = data.copyTag();
            int stars = Math.max(tag.getIntOr("upgrade_level", 0), tag.getIntOr("dungeon_item_level", 0));
            if (stars > 0) {
                return stars + "★";
            }
        }
        return "";
    }

    /** "UW5", "Sha6": the book's enchant initials (or first letters) and level. */
    private static String bookLabel(ItemStack stack) {
        var data = stack.get(net.minecraft.core.component.DataComponents.CUSTOM_DATA);
        if (data == null) {
            return "";
        }
        var enchants = data.copyTag().getCompoundOrEmpty("enchantments");
        if (enchants.keySet().size() != 1) {
            return enchants.keySet().isEmpty() ? "" : enchants.keySet().size() + "x";
        }
        String enchant = enchants.keySet().iterator().next();
        String[] words = enchant.split("_");
        StringBuilder label = new StringBuilder();
        if (words.length == 1) {
            label.append(Character.toUpperCase(enchant.charAt(0))).append(enchant, 1, Math.min(3, enchant.length()));
        } else {
            for (String word : words) {
                if (!word.isEmpty()) {
                    label.append(Character.toUpperCase(word.charAt(0)));
                }
            }
        }
        return label.append(enchants.getIntOr(enchant, 1)).toString();
    }

    private static void drawChart(GuiGraphicsExtractor graphics, Font font, Screen screen) {
        int width = Math.min(400, screen.width - 16);
        int height = Math.min(240, screen.height - 16);
        int x = (screen.width - width) / 2;
        int y = (screen.height - height) / 2;
        chartArea = new int[] {x, y, width, height};
        graphics.fill(0, 0, screen.width, screen.height, 0x88000000);
        graphics.fill(x, y, x + width, y + height, 0xF80E1013);
        graphics.fill(x, y, x + width, y + 1, ACCENT);
        graphics.outline(x, y, width, height, EDGE);
        SkyPrices.History history = SkyPrices.history(chartKey, chartRange);
        boolean onBazaar = SkyPrices.bazaar(chartKey) != null;
        graphics.text(font, "§f" + chartKey.name() + " §7" + (onBazaar ? "Bazaar instant buy" : "Auction sales"),
                x + 6, y + 6, 0xFFFFFFFF, true);
        RANGE_BUTTONS.clear();
        String[] ranges = {"Day", "Week"};
        int buttonX = x + width - 6;
        for (int i = ranges.length - 1; i >= 0; i--) {
            int buttonWidth = font.width(ranges[i]) + 8;
            buttonX -= buttonWidth;
            boolean on = chartRange.equals(ranges[i].toLowerCase(Locale.ROOT));
            graphics.fill(buttonX, y + 4, buttonX + buttonWidth, y + 16, on ? 0xFF1F3B2A : 0xFF1A1D22);
            graphics.outline(buttonX, y + 4, buttonWidth, 12, on ? ACCENT : EDGE);
            graphics.text(font, ranges[i], buttonX + 4, y + 6, on ? ACCENT : 0xFFAAAAAA, false);
            RANGE_BUTTONS.add(new int[] {buttonX, y + 4, buttonWidth, 12, i});
            buttonX -= 4;
        }
        int left = x + 44;
        int right = x + width - 8;
        int top = y + 24;
        int bottom = y + height - 44;
        List<SkyPrices.Candle> candles = history.candles();
        if (candles.isEmpty()) {
            graphics.centeredText(font, "§7" + history.message(), x + width / 2, (top + bottom) / 2, 0xFFFFFFFF);
            graphics.text(font, "§8Click outside to close", x + 6, y + height - 12, 0xFFFFFFFF, false);
            return;
        }
        // The price range from the candle bodies, padded, so one crazy sale doesn't flatten it.
        double low = Double.POSITIVE_INFINITY;
        double high = Double.NEGATIVE_INFINITY;
        for (SkyPrices.Candle candle : candles) {
            low = Math.min(low, Math.min(candle.open(), candle.close()));
            high = Math.max(high, Math.max(candle.open(), candle.close()));
            if (!Double.isNaN(candle.sell())) {
                low = Math.min(low, candle.sell());
            }
        }
        double pad = Math.max((high - low) * 0.15, high * 0.01);
        low = Math.max(0, low - pad);
        high += pad;
        final double min = low;
        final double span = Math.max(1e-9, high - low);
        java.util.function.DoubleToIntFunction toY = price -> (int) Math.round(
                bottom - (Math.max(min, Math.min(min + span, price)) - min) / span * (bottom - top));
        // grid: 5 price lines with labels, time lines with labels
        for (int i = 0; i <= 4; i++) {
            int lineY = top + (bottom - top) * i / 4;
            graphics.fill(left, lineY, right, lineY + 1, GRID);
            double price = min + span * (4 - i) / 4;
            String label = coins(price);
            graphics.text(font, "§7" + label, left - 4 - font.width(label), lineY - 4, 0xFFFFFFFF, false);
        }
        int count = candles.size();
        double slot = (right - left) / (double) count;
        DateTimeFormatter format = DateTimeFormatter.ofPattern(chartRange.equals("day") ? "HH:mm" : "EEE",
                Locale.ROOT).withZone(ZoneId.systemDefault());
        int every = Math.max(1, count / 6);
        for (int i = 0; i < count; i += every) {
            int lineX = (int) (left + slot * i + slot / 2);
            graphics.fill(lineX, top, lineX + 1, bottom, GRID);
            String label = format.format(Instant.ofEpochMilli(candles.get(i).time()));
            graphics.text(font, "§7" + label, lineX - font.width(label) / 2, bottom + 3, 0xFFFFFFFF, false);
        }
        graphics.outline(left, top, right - left, bottom - top + 1, 0x44FFFFFF);
        // the instant-sell line (bazaar), under the candles
        int lastX = -1;
        int lastY = -1;
        for (int i = 0; i < count; i++) {
            double sell = candles.get(i).sell();
            if (Double.isNaN(sell)) {
                continue;
            }
            int pointX = (int) (left + slot * i + slot / 2);
            int pointY = toY.applyAsInt(sell);
            if (lastX >= 0) {
                line(graphics, lastX, lastY, pointX, pointY, 0xAA60A5FA);
            }
            lastX = pointX;
            lastY = pointY;
        }
        // candles
        int body = Math.max(1, (int) (slot * 0.6));
        for (int i = 0; i < count; i++) {
            SkyPrices.Candle candle = candles.get(i);
            int center = (int) (left + slot * i + slot / 2);
            int color = candle.close() >= candle.open() ? UP : DOWN;
            graphics.fill(center, toY.applyAsInt(candle.high()), center + 1, toY.applyAsInt(candle.low()) + 1, color);
            int openY = toY.applyAsInt(candle.open());
            int closeY = toY.applyAsInt(candle.close());
            graphics.fill(center - body / 2, Math.min(openY, closeY), center - body / 2 + body,
                    Math.max(openY, closeY) + 1, color);
        }
        // a moving average over 6 candles
        lastX = -1;
        for (int i = 0; i < count; i++) {
            double sum = 0;
            int n = 0;
            for (int j = Math.max(0, i - 5); j <= i; j++) {
                sum += candles.get(j).close();
                n++;
            }
            int pointX = (int) (left + slot * i + slot / 2);
            int pointY = toY.applyAsInt(sum / n);
            if (lastX >= 0) {
                line(graphics, lastX, lastY, pointX, pointY, 0xCCFFD24A);
            }
            lastX = pointX;
            lastY = pointY;
        }
        // the numbers and a plain read of the chart
        double first = candles.get(0).open();
        double last = candles.get(count - 1).close();
        double lowest = Double.POSITIVE_INFINITY;
        double highest = Double.NEGATIVE_INFINITY;
        for (SkyPrices.Candle candle : candles) {
            lowest = Math.min(lowest, candle.close());
            highest = Math.max(highest, candle.close());
        }
        double change = first > 0 ? (last - first) / first * 100 : 0;
        int infoY = bottom + 14;
        graphics.text(font, "§7Now §f" + coins(last) + "  §7" + (chartRange.equals("day") ? "Day" : "Week") + " "
                + (change >= 0 ? "§a+" : "§c") + String.format(Locale.ROOT, "%.1f%%", change) + "  §7Low §f"
                + coins(lowest) + "  §7High §f" + coins(highest)
                + (onBazaar ? "  §9- instant sell" : "") + "  §e- average", x + 6, infoY, 0xFFFFFFFF, false);
        graphics.text(font, read(candles, lowest, highest, last), x + 6, infoY + 11, 0xFFFFFFFF, false);
        graphics.text(font, "§8A read of past prices, not a promise. Click outside to close.", x + 6, infoY + 22,
                0xFFFFFFFF, false);
    }

    /** Rising or falling (a straight-line fit), and near the low or high of the range. */
    private static String read(List<SkyPrices.Candle> candles, double lowest, double highest, double last) {
        int n = candles.size();
        double meanX = (n - 1) / 2.0;
        double meanY = 0;
        for (SkyPrices.Candle candle : candles) {
            meanY += candle.close();
        }
        meanY /= n;
        double top = 0;
        double under = 0;
        for (int i = 0; i < n; i++) {
            top += (i - meanX) * (candles.get(i).close() - meanY);
            under += (i - meanX) * (i - meanX);
        }
        double slope = under == 0 ? 0 : top / under;
        double trend = meanY == 0 ? 0 : slope * n / meanY * 100;
        String way = trend > 3 ? "§aRising" : trend < -3 ? "§cFalling" : "§7Flat";
        double place = highest > lowest ? (last - lowest) / (highest - lowest) : 0.5;
        String where = place < 0.25 ? "§anear its low: a cheap time to buy"
                : place > 0.75 ? "§6near its high: a good time to sell" : "§7in the middle of its range";
        return way + String.format(Locale.ROOT, " (%+.1f%%)", trend) + "§7, now " + where;
    }

    private static void line(GuiGraphicsExtractor graphics, int x0, int y0, int x1, int y1, int color) {
        int steps = Math.max(Math.abs(x1 - x0), Math.abs(y1 - y0));
        for (int i = 0; i <= steps; i++) {
            int px = steps == 0 ? x0 : x0 + (x1 - x0) * i / steps;
            int py = steps == 0 ? y0 : y0 + (y1 - y0) * i / steps;
            graphics.fill(px, py, px + 1, py + 1, color);
        }
    }

    // ---------------------------------------------------------------- menu fields

    private static Slot hovered(AbstractContainerScreen<?> screen) {
        try {
            if (hoveredSlot == null) {
                hoveredSlot = AbstractContainerScreen.class.getDeclaredField("hoveredSlot");
                hoveredSlot.setAccessible(true);
            }
            return (Slot) hoveredSlot.get(screen);
        } catch (ReflectiveOperationException error) {
            return null;
        }
    }

    private static int field(AbstractContainerScreen<?> screen, String name) {
        try {
            Field field = switch (name) {
                case "leftPos" -> leftPos != null ? leftPos : (leftPos = open(name));
                case "topPos" -> topPos != null ? topPos : (topPos = open(name));
                default -> imageWidth != null ? imageWidth : (imageWidth = open(name));
            };
            return field.getInt(screen);
        } catch (ReflectiveOperationException error) {
            return name.equals("imageWidth") ? 176 : name.equals("leftPos") ? (screen.width - 176) / 2
                    : (screen.height - 166) / 2;
        }
    }

    private static Field open(String name) throws NoSuchFieldException {
        Field field = AbstractContainerScreen.class.getDeclaredField(name);
        field.setAccessible(true);
        return field;
    }

    // ---------------------------------------------------------------- settings

    static boolean isPriceBox() {
        return priceBox;
    }

    static void setPriceBox(boolean on) {
        priceBox = on;
    }

    static void togglePriceBox() {
        priceBox = !priceBox;
    }

    static boolean isChestProfit() {
        return chestProfit;
    }

    static void setChestProfit(boolean on) {
        chestProfit = on;
    }

    static void toggleChestProfit() {
        chestProfit = !chestProfit;
    }

    static boolean isChart() {
        return chart;
    }

    static void setChart(boolean on) {
        chart = on;
    }

    static void toggleChart() {
        chart = !chart;
    }

    /** What your inventory sells for, at the best price for each item, on the SkyBlock panel. */
    static final class InventoryWorth extends SkyBlock.Feature {
        private double total = Double.NaN;
        private String top = "";
        private long nextMs;

        InventoryWorth() {
            super("invWorth", "Inventory Worth", "What your inventory sells for, each item at its best price");
        }

        @Override
        void tick(Minecraft minecraft, long now) {
            SkyPrices.refresh();
            if (now < nextMs || minecraft.player == null) {
                return;
            }
            nextMs = now + 2000;
            double sum = 0;
            double best = 0;
            String bestName = "";
            boolean any = false;
            var inventory = minecraft.player.getInventory();
            for (int i = 0; i < inventory.getContainerSize(); i++) {
                ItemStack stack = inventory.getItem(i);
                double each = SkyPrices.worth(stack);
                if (Double.isNaN(each)) {
                    continue;
                }
                double worth = each * SkyPrices.count(stack);
                any = true;
                sum += worth;
                if (worth > best) {
                    best = worth;
                    bestName = SkyBlock.name(stack);
                }
            }
            total = any ? sum : Double.NaN;
            top = bestName.isEmpty() ? "" : bestName + " " + coins(best);
        }

        @Override
        void lines(Minecraft minecraft, long now, List<String> out) {
            String problem = SkyPrices.problem();
            if (!problem.isEmpty()) {
                out.add("§6Inventory §7" + problem);
                return;
            }
            if (Double.isNaN(total)) {
                return;
            }
            out.add("§6Inventory worth §f" + coins(total));
            if (!top.isEmpty()) {
                out.add("§7 most: " + top);
            }
        }

        @Override
        void clear() {
            total = Double.NaN;
            top = "";
        }
    }
}
