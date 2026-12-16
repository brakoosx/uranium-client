package app;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.core.component.DataComponents;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.CustomData;

/**
 * SkyBlock prices from public APIs, fetched in the background (nothing about you is sent,
 * only item names):
 * - Hypixel's bazaar (instant buy and sell for every bazaar item),
 * - Hypixel's item list (what an NPC pays, and item names),
 * - tricked.dev's lowest BIN list (the cheapest Buy It Now for every auction item),
 * - Coflnet's price history (for the candle chart).
 */
final class SkyPrices {
    private static final long BAZAAR_EVERY_MS = 3 * 60_000;
    private static final long BIN_EVERY_MS = 5 * 60_000;
    private static final long HISTORY_KEEP_MS = 5 * 60_000;
    private static final double BAZAAR_TAX = 0.0125;
    private static final Pattern ESSENCE = Pattern.compile("^(\\w+) Essence(?: x(\\d+))?");
    private static final Pattern COUNT_SUFFIX = Pattern.compile("^(.*?) x(\\d+)$");

    /** Instant buy (what you pay now) and instant sell (what you get now) for one bazaar item. */
    record Bazaar(double buy, double sell, long buyWeek, long sellWeek) {}

    /** Where an item's price comes from: its bazaar name, auction name and NPC name. */
    record Key(String bazaar, String auction, String npc, String history, String name) {}

    /** One candle: a stretch of time with its first, highest, lowest and last price. */
    record Candle(long time, double open, double high, double low, double close, double sell) {}

    /** A loaded chart; empty with a message while loading or when there's no history. */
    record History(List<Candle> candles, String message, long loadedMs) {}

    private static volatile Map<String, Bazaar> bazaar = Map.of();
    private static volatile Map<String, Double> bins = Map.of();
    private static volatile Map<String, Double> npc = Map.of();
    private static volatile Map<String, String> idsByName = Map.of();
    private static volatile long bazaarMs = -BAZAAR_EVERY_MS;
    private static volatile long binsMs = -BIN_EVERY_MS;
    private static volatile boolean itemsLoaded;
    private static volatile boolean busy;
    private static volatile String problem = "";
    private static final Map<String, History> HISTORY = new ConcurrentHashMap<>();
    private static final ExecutorService WORKER = Executors.newSingleThreadExecutor(runnable -> {
        Thread thread = new Thread(runnable, "Uranium SkyBlock prices");
        thread.setDaemon(true);
        return thread;
    });
    private static HttpClient http;

    private SkyPrices() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Keeps the prices fresh; called often, fetches only when they're old. */
    static void refresh() {
        long now = now();
        if (busy || now - bazaarMs < BAZAAR_EVERY_MS && now - binsMs < BIN_EVERY_MS && itemsLoaded) {
            return;
        }
        busy = true;
        WORKER.execute(() -> {
            try {
                if (!itemsLoaded) {
                    loadItems();
                }
                if (now() - bazaarMs >= BAZAAR_EVERY_MS) {
                    loadBazaar();
                }
                if (now() - binsMs >= BIN_EVERY_MS) {
                    loadBins();
                }
                problem = "";
            } catch (Exception error) {
                problem = "prices didn't load";
                UraniumLog.log("skyblock prices: " + error);
                bazaarMs = Math.max(bazaarMs, now() - BAZAAR_EVERY_MS + 30_000); // retry in 30 s
                binsMs = Math.max(binsMs, now() - BIN_EVERY_MS + 30_000);
            } finally {
                busy = false;
            }
        });
    }

    private static synchronized HttpClient http() {
        if (http == null) {
            http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10))
                    .followRedirects(HttpClient.Redirect.NORMAL).build();
        }
        return http;
    }

    private static JsonElement get(String url) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(url)).timeout(Duration.ofSeconds(25))
                .header("User-Agent", "Uranium").GET().build();
        HttpResponse<String> response = http().send(request, HttpResponse.BodyHandlers.ofString());
        if (response.statusCode() != 200) {
            throw new IllegalStateException(url + " answered " + response.statusCode());
        }
        return JsonParser.parseString(response.body());
    }

    private static void loadItems() throws Exception {
        JsonArray items = get("https://api.hypixel.net/v2/resources/skyblock/items").getAsJsonObject()
                .getAsJsonArray("items");
        Map<String, Double> prices = new HashMap<>();
        Map<String, String> names = new HashMap<>();
        for (JsonElement element : items) {
            JsonObject item = element.getAsJsonObject();
            String id = item.get("id").getAsString();
            if (item.has("npc_sell_price")) {
                prices.put(id, item.get("npc_sell_price").getAsDouble());
            }
            if (item.has("name")) {
                names.putIfAbsent(SkyBlock.plainText(item.get("name").getAsString()).toLowerCase(Locale.ROOT), id);
            }
        }
        npc = prices;
        idsByName = names;
        itemsLoaded = true;
    }

    private static void loadBazaar() throws Exception {
        JsonObject products = get("https://api.hypixel.net/v2/skyblock/bazaar").getAsJsonObject()
                .getAsJsonObject("products");
        Map<String, Bazaar> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : products.entrySet()) {
            JsonObject status = entry.getValue().getAsJsonObject().getAsJsonObject("quick_status");
            if (status == null) {
                continue;
            }
            out.put(entry.getKey(), new Bazaar(status.get("buyPrice").getAsDouble(),
                    status.get("sellPrice").getAsDouble(), status.get("buyMovingWeek").getAsLong(),
                    status.get("sellMovingWeek").getAsLong()));
        }
        bazaar = out;
        bazaarMs = now();
    }

    private static void loadBins() throws Exception {
        JsonObject all = get("https://lb.tricked.dev/lowestbins").getAsJsonObject();
        Map<String, Double> out = new HashMap<>();
        for (Map.Entry<String, JsonElement> entry : all.entrySet()) {
            out.put(entry.getKey(), entry.getValue().getAsDouble());
        }
        bins = out;
        binsMs = now();
    }

    /** Empty until the first prices arrive; a short note if they failed. */
    static String problem() {
        return bazaar.isEmpty() && bins.isEmpty() ? (problem.isEmpty() ? "loading prices..." : problem) : "";
    }

    // ---------------------------------------------------------------- items

    /** The SkyBlock id inside an item ("" for a plain Minecraft item). */
    static String skyId(ItemStack stack) {
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        return data == null ? "" : data.copyTag().getStringOr("id", "");
    }

    /** How to price this item; null if it has no price anywhere. */
    static Key key(ItemStack stack) {
        if (stack.isEmpty()) {
            return null;
        }
        String name = SkyBlock.name(stack);
        CustomData data = stack.get(DataComponents.CUSTOM_DATA);
        CompoundTag tag = data == null ? new CompoundTag() : data.copyTag();
        String id = tag.getStringOr("id", "");
        if (id.equals("ENCHANTED_BOOK")) {
            CompoundTag enchants = tag.getCompoundOrEmpty("enchantments");
            if (enchants.keySet().size() == 1) {
                String enchant = enchants.keySet().iterator().next();
                int level = enchants.getIntOr(enchant, 1);
                String upper = enchant.toUpperCase(Locale.ROOT);
                return new Key("ENCHANTMENT_" + upper + "_" + level, "ENCHANTED_BOOK-" + upper + "-" + level, id,
                        "ENCHANTMENT_" + upper + "_" + level, name);
            }
            return new Key(null, null, id, null, name);
        }
        if (id.equals("PET")) {
            String info = tag.getStringOr("petInfo", "");
            try {
                JsonObject pet = JsonParser.parseString(info).getAsJsonObject();
                String type = pet.get("type").getAsString();
                String tier = pet.get("tier").getAsString();
                return new Key(null, "PET-" + type + "-" + tier, null, "PET_" + type, name);
            } catch (RuntimeException error) {
                return null;
            }
        }
        if (id.isEmpty()) {
            Matcher essence = ESSENCE.matcher(name);
            if (essence.find()) {
                String product = "ESSENCE_" + essence.group(1).toUpperCase(Locale.ROOT);
                return new Key(product, null, null, product, name);
            }
            Matcher counted = COUNT_SUFFIX.matcher(name);
            String bare = counted.matches() ? counted.group(1) : name;
            id = idsByName.getOrDefault(bare.toLowerCase(Locale.ROOT), "");
            if (id.isEmpty()) {
                return null;
            }
        }
        return new Key(id, id, id, id, name);
    }

    /** An item by its shown name (like "Enchanted Diamond"); null if unknown. */
    static Key keyByName(String name) {
        Matcher essence = ESSENCE.matcher(name);
        if (essence.find()) {
            String product = "ESSENCE_" + essence.group(1).toUpperCase(Locale.ROOT);
            return new Key(product, null, null, product, name);
        }
        String id = idsByName.get(name.trim().toLowerCase(Locale.ROOT));
        return id == null ? null : new Key(id, id, id, id, name.trim());
    }

    /** The best sale value of one, by key; NaN if none. */
    static double worth(Key key) {
        List<Sale> sales = sales(key);
        return sales.isEmpty() ? Double.NaN : sales.get(0).each();
    }

    /** How many of this item there are (the stack, or "x20" in its name). */
    static int count(ItemStack stack) {
        Matcher counted = COUNT_SUFFIX.matcher(SkyBlock.name(stack));
        if (counted.matches()) {
            try {
                return Math.max(stack.getCount(), Integer.parseInt(counted.group(2)));
            } catch (NumberFormatException ignored) {
                // fall through
            }
        }
        return stack.getCount();
    }

    static Bazaar bazaar(Key key) {
        return key == null || key.bazaar() == null ? null : bazaar.get(key.bazaar());
    }

    /** The lowest Buy It Now; NaN if none. */
    static double bin(Key key) {
        if (key == null || key.auction() == null) {
            return Double.NaN;
        }
        Double price = bins.get(key.auction());
        return price == null ? Double.NaN : price;
    }

    /** What an NPC pays; NaN if it can't be sold to one. */
    static double npc(Key key) {
        if (key == null || key.npc() == null) {
            return Double.NaN;
        }
        Double price = npc.get(key.npc());
        return price == null || price <= 0 ? Double.NaN : price;
    }

    static double bazaarInstantBuy(String product) {
        Bazaar entry = bazaar.get(product);
        return entry == null ? Double.NaN : entry.buy();
    }

    /** Auction House fees on a sale at this price (listing and collecting). */
    static double auctionFee(double price) {
        double rate = price < 10_000_000 ? 0.01 : price < 100_000_000 ? 0.02 : 0.025;
        return price * rate + (price > 1_000_000 ? price * 0.01 : 0);
    }

    /** The best way to sell one, after fees. */
    record Sale(String where, double each, String note) {}

    /** Every way to sell one of these, best first. */
    static List<Sale> sales(Key key) {
        List<Sale> out = new ArrayList<>();
        Bazaar entry = bazaar(key);
        if (entry != null) {
            if (entry.sell() > 0) {
                out.add(new Sale("Bazaar instant sell", entry.sell() * (1 - BAZAAR_TAX), "now"));
            }
            if (entry.buy() > 0) {
                out.add(new Sale("Bazaar sell offer", (entry.buy() - 0.1) * (1 - BAZAAR_TAX), "wait for a buyer"));
            }
        }
        double bin = bin(key);
        if (!Double.isNaN(bin)) {
            out.add(new Sale("Auction (BIN)", bin - auctionFee(bin), "list just under the lowest"));
        }
        double npcPrice = npc(key);
        if (!Double.isNaN(npcPrice)) {
            out.add(new Sale("NPC", npcPrice, "now"));
        }
        out.sort((a, b) -> Double.compare(b.each(), a.each()));
        return out;
    }

    /** The best sale value of one item, after fees; NaN if it has no price. */
    static double worth(ItemStack stack) {
        List<Sale> sales = sales(key(stack));
        return sales.isEmpty() ? Double.NaN : sales.get(0).each();
    }

    // ---------------------------------------------------------------- history

    /** "day", "week" or "month" of history for this item, loading it if needed. */
    static History history(Key key, String range) {
        if (key == null || key.history() == null) {
            return new History(List.of(), "no price history for this item", 0);
        }
        boolean onBazaar = key.bazaar() != null && bazaar.containsKey(key.bazaar());
        String id = onBazaar ? key.bazaar() : key.history();
        String cacheKey = (onBazaar ? "bz:" : "ah:") + id + ":" + range;
        History have = HISTORY.get(cacheKey);
        if (have != null && (have.loadedMs() == 0 || now() - have.loadedMs() < HISTORY_KEEP_MS)) {
            return have;
        }
        History loading = new History(have == null ? List.of() : have.candles(), "loading...", 0);
        HISTORY.put(cacheKey, loading);
        WORKER.execute(() -> {
            try {
                String url = onBazaar
                        ? "https://sky.coflnet.com/api/bazaar/" + id + "/history/" + range
                        : "https://sky.coflnet.com/api/item/price/" + id + "/history/" + range;
                List<Candle> candles = candles(get(url).getAsJsonArray(), onBazaar,
                        range.equals("day") ? 48 : range.equals("week") ? 42 : 30);
                HISTORY.put(cacheKey, new History(candles,
                        candles.isEmpty() ? "no sales in this time" : "", now()));
            } catch (Exception error) {
                HISTORY.put(cacheKey, new History(List.of(), "history didn't load", now()));
                UraniumLog.log("skyblock prices: history for " + id + ": " + error);
            }
        });
        return loading;
    }

    private static double num(JsonObject object, String field) {
        JsonElement element = object.get(field);
        return element == null || element.isJsonNull() ? Double.NaN : element.getAsDouble();
    }

    private static long time(JsonObject object, String field) {
        JsonElement element = object.get(field);
        if (element == null || element.isJsonNull()) {
            return 0;
        }
        String text = element.getAsString();
        if (text.endsWith("Z")) {
            text = text.substring(0, text.length() - 1);
        }
        int plus = text.indexOf('+', 10);
        if (plus > 0) {
            text = text.substring(0, plus);
        }
        return LocalDateTime.parse(text).toInstant(ZoneOffset.UTC).toEpochMilli();
    }

    /** Raw points into about this many candles of equal time. */
    private static List<Candle> candles(JsonArray array, boolean onBazaar, int wanted) {
        record Point(long time, double price, double high, double low, double sell) {}
        List<Point> points = new ArrayList<>();
        for (JsonElement element : array) {
            JsonObject object = element.getAsJsonObject();
            long time = onBazaar ? time(object, "timestamp") : time(object, "time");
            double price = onBazaar ? num(object, "buy") : num(object, "avg");
            double high = onBazaar ? num(object, "maxBuy") : num(object, "max");
            double low = onBazaar ? num(object, "minBuy") : num(object, "min");
            double sell = onBazaar ? num(object, "sell") : Double.NaN;
            if (time == 0 || Double.isNaN(price) || price <= 0) {
                continue;
            }
            points.add(new Point(time, price, Double.isNaN(high) ? price : high, Double.isNaN(low) ? price : low,
                    sell));
        }
        points.sort((a, b) -> Long.compare(a.time(), b.time()));
        List<Candle> out = new ArrayList<>();
        if (points.isEmpty()) {
            return out;
        }
        long start = points.get(0).time();
        long end = points.get(points.size() - 1).time() + 1;
        long step = Math.max(1, (end - start) / Math.max(1, Math.min(wanted, points.size())));
        double lastClose = points.get(0).price();
        int i = 0;
        for (long at = start; at < end && i < points.size(); at += step) {
            double open = lastClose;
            double high = Double.NEGATIVE_INFINITY;
            double low = Double.POSITIVE_INFINITY;
            double close = Double.NaN;
            double sell = Double.NaN;
            while (i < points.size() && points.get(i).time() < at + step) {
                Point point = points.get(i++);
                high = Math.max(high, point.high());
                low = Math.min(low, point.low());
                close = point.price();
                if (!Double.isNaN(point.sell())) {
                    sell = point.sell();
                }
            }
            if (Double.isNaN(close)) {
                continue; // nothing sold in this stretch
            }
            high = Math.max(high, Math.max(open, close));
            low = Math.min(low, Math.min(open, close));
            out.add(new Candle(at, open, high, low, close, sell));
            lastClose = close;
        }
        return out;
    }
}
