package app;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.gui.screens.inventory.MenuAccess;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.decoration.ItemFrame;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.LecternMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.BundleContents;
import net.minecraft.world.item.component.ItemContainerContents;
import net.minecraft.world.item.component.WrittenBookContent;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.entity.SignText;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * Archive: remembers what you read and what you looked into, and finds it again by words.
 * - Signs in every chunk that loads (both sides, hanging signs too); newest text kept.
 * - Written books in your inventory, containers you open, item frames and lecterns you open.
 * - What's in each container you open (and the shulker boxes and bundles inside), your own
 *   inventory and your ender chest, so "where's my totem?" has an answer.
 * Kept per server (signs and places per dimension) in config/uranium-archive.
 */
final class Archive {
    private static final int MAX_SIGNS = 50_000;
    private static final int MAX_BOOK_PAGES = 50;
    private static final long SAVE_MS = 60_000;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");

    record Sign(String text, long firstMs, long lastMs) {}

    record Book(String title, String author, String where, long atMs, List<String> pages) {}

    record Place(String label, long atMs, List<String> items) {}

    private static volatile boolean enabled;
    // Render thread only.
    private static String key = "";
    private static String server = "";
    private static final LinkedHashMap<Long, Sign> SIGNS = new LinkedHashMap<>();
    private static final Map<Integer, Book> BOOKS = new LinkedHashMap<>();
    private static final Map<String, Place> PLACES = new LinkedHashMap<>();
    private static final Map<String, Place> MINE = new LinkedHashMap<>();
    private static boolean signsDirty;
    private static boolean booksDirty;
    private static boolean placesDirty;
    private static long nextSaveMs;
    private static long nextLookMs;
    private static long nextInventoryMs;
    private static String lookedAt = "";

    private Archive() {}

    static void update(Minecraft minecraft) {
        String now = enabled ? HuntFiles.key(minecraft) : "";
        if (!now.equals(key)) {
            save(minecraft, true);
            key = now;
            String newServer = HuntFiles.server(now);
            boolean serverChanged = !newServer.equals(server);
            server = newServer;
            load(minecraft, serverChanged);
        }
        LocalPlayer player = minecraft.player;
        if (key.isEmpty() || player == null) {
            return;
        }
        long ms = System.currentTimeMillis();
        Screen screen = Mc.screen(minecraft);
        if (screen == null) {
            lookedAt = describeTarget(minecraft);
        } else if (ms >= nextLookMs) {
            // Contents arrive a moment after a container opens: look again every second.
            nextLookMs = ms + 1000;
            lookInside(minecraft, screen, ms);
        }
        if (ms >= nextInventoryMs) {
            nextInventoryMs = ms + 5000;
            List<String> items = new ArrayList<>();
            for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
                ItemStack stack = player.getInventory().getItem(slot);
                addItem(items, stack, null);
                readBook(stack, "your inventory", ms);
            }
            putPlace(MINE, "your inventory", ms, items);
            readItemFrames(minecraft, player, ms);
        }
        if (ms >= nextSaveMs) {
            nextSaveMs = ms + SAVE_MS;
            save(minecraft, false);
        }
    }

    /** What you're looking at, so a container you open has a name and a place. */
    private static String describeTarget(Minecraft minecraft) {
        HitResult hit = minecraft.hitResult;
        if (hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK && minecraft.level != null) {
            BlockPos pos = block.getBlockPos();
            var state = minecraft.level.getBlockState(pos);
            if (state.is(Blocks.ENDER_CHEST)) {
                return "ender chest";
            }
            return state.getBlock().getName().getString() + " at " + pos.getX() + " " + pos.getY() + " " + pos.getZ();
        }
        if (hit instanceof EntityHitResult entityHit) {
            Entity entity = entityHit.getEntity();
            return entity.getName().getString() + " near " + entity.getBlockX() + " " + entity.getBlockY() + " "
                    + entity.getBlockZ();
        }
        return "";
    }

    private static void lookInside(Minecraft minecraft, Screen screen, long ms) {
        if (screen instanceof MenuAccess<?> access && access.getMenu() instanceof LecternMenu lectern) {
            readBook(lectern.getBook(), lookedAt.isEmpty() ? "a lectern" : lookedAt, ms);
            return;
        }
        if (!(screen instanceof AbstractContainerScreen<?> container) || screen instanceof InventoryScreen
                || screen instanceof CreativeModeInventoryScreen || lookedAt.isEmpty()) {
            return;
        }
        String label = lookedAt;
        List<String> items = new ArrayList<>();
        for (Slot slot : container.getMenu().slots) {
            if (slot.container instanceof Inventory) {
                continue; // your own inventory, shown in every container
            }
            ItemStack stack = slot.getItem();
            addItem(items, stack, null);
            readBook(stack, label, ms);
        }
        putPlace(label.equals("ender chest") ? MINE : PLACES, label, ms, items);
    }

    private static void putPlace(Map<String, Place> map, String label, long ms, List<String> items) {
        Place old = map.get(label);
        if (old != null && old.items().equals(items)) {
            return;
        }
        map.put(label, new Place(label, ms, items));
        placesDirty = true;
    }

    /** "12x Totem of Undying [totem_of_undying]", and what's inside shulker boxes and bundles. */
    private static void addItem(List<String> items, ItemStack stack, String inside) {
        if (stack.isEmpty()) {
            return;
        }
        String id = BuiltInRegistries.ITEM.getKey(stack.getItem()).getPath();
        items.add(stack.getCount() + "x " + stack.getHoverName().getString() + " [" + id + "]"
                + (inside == null ? "" : " (in " + inside + ")"));
        if (inside != null) {
            return; // one level deep: a shulker can't hold a shulker
        }
        ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
        if (contents != null) {
            String name = stack.getHoverName().getString();
            contents.nonEmptyItemCopyStream().forEach(inner -> addItem(items, inner, name));
        }
        BundleContents bundle = stack.get(DataComponents.BUNDLE_CONTENTS);
        if (bundle != null) {
            String name = stack.getHoverName().getString();
            bundle.itemCopyStream().forEach(inner -> addItem(items, inner, name));
        }
    }

    private static void readItemFrames(Minecraft minecraft, LocalPlayer player, long ms) {
        if (minecraft.level == null) {
            return;
        }
        for (Entity entity : minecraft.level.getEntities(player, player.getBoundingBox().inflate(64))) {
            if (entity instanceof ItemFrame frame) {
                readBook(frame.getItem(), "item frame at " + frame.getBlockX() + " " + frame.getBlockY() + " "
                        + frame.getBlockZ(), ms);
            }
        }
    }

    private static void readBook(ItemStack stack, String where, long ms) {
        WrittenBookContent book = stack.get(DataComponents.WRITTEN_BOOK_CONTENT);
        if (book == null) {
            ItemContainerContents contents = stack.get(DataComponents.CONTAINER);
            if (contents != null) {
                contents.nonEmptyItemCopyStream().forEach(inner -> readBook(inner, where, ms));
            }
            return;
        }
        List<String> pages = new ArrayList<>();
        for (Component page : book.getPages(false)) {
            if (pages.size() >= MAX_BOOK_PAGES) {
                break;
            }
            pages.add(page.getString().replace('\n', ' ').replace('\t', ' '));
        }
        String title = book.title().raw().replace('\t', ' ');
        String author = book.author().replace('\t', ' ');
        int id = (title + "\u0000" + author + "\u0000" + String.join("\u0000", pages)).hashCode();
        if (!BOOKS.containsKey(id)) {
            BOOKS.put(id, new Book(title, author, where.replace('\t', ' '), ms, pages));
            booksDirty = true;
            UraniumLog.log("archive: book \"" + title + "\" by " + author + " (" + where + ")");
        }
    }

    /** From the chunk scanner: every sign in a chunk that loaded. */
    static void scan(Minecraft minecraft, ClientLevel level, LevelChunk chunk) {
        if (key.isEmpty()) {
            return;
        }
        long ms = System.currentTimeMillis();
        for (BlockEntity entity : chunk.getBlockEntities().values()) {
            if (!(entity instanceof SignBlockEntity sign)) {
                continue;
            }
            String text = (lines(sign.getFrontText()) + " | " + lines(sign.getBackText())).replaceAll("^[ |]+|[ |]+$", "")
                    .replace('\t', ' ');
            if (text.isBlank()) {
                continue;
            }
            long pos = entity.getBlockPos().asLong();
            Sign old = SIGNS.get(pos);
            if (old != null && old.text().equals(text)) {
                continue;
            }
            SIGNS.put(pos, new Sign(text, old == null ? ms : old.firstMs(), ms));
            signsDirty = true;
        }
        while (SIGNS.size() > MAX_SIGNS) {
            SIGNS.remove(SIGNS.keySet().iterator().next());
        }
    }

    private static String lines(SignText text) {
        List<String> out = new ArrayList<>();
        for (int i = 0; i < 4; i++) {
            String line = text.getMessage(i, false).getString().replaceAll("§.", "").trim();
            if (!line.isEmpty()) {
                out.add(line);
            }
        }
        return String.join(" ", out);
    }

    /** Everything that has all the words, newest first, at most {@code limit}. */
    static List<String> search(String query, int limit) {
        String[] words = query.toLowerCase(Locale.ROOT).trim().split("\\s+");
        List<String> out = new ArrayList<>();
        if (query.isBlank()) {
            return out;
        }
        for (Place place : reversed(MINE.values())) {
            matchPlace(out, place, words, limit);
        }
        for (Place place : reversed(PLACES.values())) {
            matchPlace(out, place, words, limit);
        }
        for (Map.Entry<Long, Sign> entry : reversed(SIGNS.entrySet())) {
            if (out.size() >= limit) {
                break;
            }
            Sign sign = entry.getValue();
            if (matches(sign.text(), words)) {
                BlockPos at = BlockPos.of(entry.getKey());
                out.add("§eSign§r " + at.getX() + " " + at.getY() + " " + at.getZ() + ": " + sign.text());
            }
        }
        for (Book book : reversed(BOOKS.values())) {
            if (out.size() >= limit) {
                break;
            }
            String all = book.title() + " " + book.author() + " " + String.join(" ", book.pages());
            if (matches(all, words)) {
                out.add("§bBook§r \"" + book.title() + "\" by " + book.author() + " (" + book.where() + ", "
                        + date(book.atMs()) + ")");
            }
        }
        return out;
    }

    private static void matchPlace(List<String> out, Place place, String[] words, int limit) {
        for (String item : place.items()) {
            if (out.size() >= limit) {
                return;
            }
            if (matches(item, words)) {
                out.add("§aItem§r " + item.replaceAll(" \\[[^]]*]", "") + " - " + place.label() + " (" + ago(place.atMs())
                        + ")");
            }
        }
    }

    private static boolean matches(String text, String[] words) {
        String lower = text.toLowerCase(Locale.ROOT);
        for (String word : words) {
            if (!lower.contains(word)) {
                return false;
            }
        }
        return true;
    }

    private static <T> List<T> reversed(java.util.Collection<T> items) {
        List<T> list = new ArrayList<>(items);
        java.util.Collections.reverse(list);
        return list;
    }

    private static String date(long ms) {
        return LocalDateTime.ofInstant(Instant.ofEpochMilli(ms), ZoneId.systemDefault()).format(DATE);
    }

    private static String ago(long ms) {
        long minutes = (System.currentTimeMillis() - ms) / 60_000;
        return minutes < 1 ? "just now" : minutes < 60 ? minutes + " min ago"
                : minutes < 48 * 60 ? minutes / 60 + " h ago" : minutes / 1440 + " days ago";
    }

    private static void load(Minecraft minecraft, boolean serverChanged) {
        SIGNS.clear();
        PLACES.clear();
        signsDirty = false;
        placesDirty = false;
        if (serverChanged) {
            BOOKS.clear();
            MINE.clear();
            booksDirty = false;
        }
        if (key.isEmpty()) {
            return;
        }
        for (String line : HuntFiles.read(HuntFiles.file(minecraft, "uranium-archive", key + "-signs"))) {
            String[] p = line.split("\t", 4);
            if (p.length < 4 || line.startsWith("#")) {
                continue;
            }
            try {
                String[] xyz = p[0].split(" ");
                SIGNS.put(BlockPos.asLong(Integer.parseInt(xyz[0]), Integer.parseInt(xyz[1]), Integer.parseInt(xyz[2])),
                        new Sign(p[3], Long.parseLong(p[1]), Long.parseLong(p[2])));
            } catch (RuntimeException ignored) {
                // a hand-edited line
            }
        }
        readPlaces(HuntFiles.read(HuntFiles.file(minecraft, "uranium-archive", key + "-places")), PLACES);
        if (serverChanged) {
            readPlaces(HuntFiles.read(HuntFiles.file(minecraft, "uranium-archive", server + "-mine")), MINE);
            readBooks(HuntFiles.read(HuntFiles.file(minecraft, "uranium-archive", server + "-books")));
        }
    }

    private static void readPlaces(List<String> lines, Map<String, Place> into) {
        String label = null;
        long at = 0;
        List<String> items = null;
        for (String line : lines) {
            if (line.startsWith("#PLACE\t")) {
                String[] p = line.split("\t", 3);
                if (label != null) {
                    into.put(label, new Place(label, at, items));
                }
                label = p.length > 2 ? p[2] : "?";
                at = p.length > 1 ? parse(p[1]) : 0;
                items = new ArrayList<>();
            } else if (label != null && line.startsWith("  ")) {
                items.add(line.substring(2));
            }
        }
        if (label != null) {
            into.put(label, new Place(label, at, items));
        }
    }

    private static void readBooks(List<String> lines) {
        String[] head = null;
        List<String> pages = new ArrayList<>();
        for (String line : lines) {
            if (line.startsWith("#BOOK\t")) {
                addBook(head, pages);
                head = line.split("\t", 5);
                pages = new ArrayList<>();
            } else if (head != null && line.startsWith("  ")) {
                pages.add(line.substring(2));
            }
        }
        addBook(head, pages);
    }

    private static void addBook(String[] head, List<String> pages) {
        if (head == null || head.length < 5) {
            return;
        }
        String title = head[1];
        String author = head[2];
        int id = (title + "\u0000" + author + "\u0000" + String.join("\u0000", pages)).hashCode();
        BOOKS.put(id, new Book(title, author, head[4], parse(head[3]), pages));
    }

    private static long parse(String number) {
        try {
            return Long.parseLong(number.trim());
        } catch (NumberFormatException bad) {
            return 0;
        }
    }

    private static void save(Minecraft minecraft, boolean now) {
        if (key.isEmpty()) {
            return;
        }
        if (signsDirty) {
            signsDirty = false;
            StringBuilder out = new StringBuilder("# Uranium archive: signs in " + key + "\n# x y z, first seen, last seen, text\n");
            for (Map.Entry<Long, Sign> entry : SIGNS.entrySet()) {
                BlockPos at = BlockPos.of(entry.getKey());
                Sign sign = entry.getValue();
                out.append(at.getX()).append(' ').append(at.getY()).append(' ').append(at.getZ()).append('\t')
                        .append(sign.firstMs()).append('\t').append(sign.lastMs()).append('\t').append(sign.text())
                        .append('\n');
            }
            HuntFiles.write(HuntFiles.file(minecraft, "uranium-archive", key + "-signs"), out.toString(), now);
        }
        if (placesDirty) {
            placesDirty = false;
            HuntFiles.write(HuntFiles.file(minecraft, "uranium-archive", key + "-places"), places(PLACES), now);
            HuntFiles.write(HuntFiles.file(minecraft, "uranium-archive", server + "-mine"), places(MINE), now);
        }
        if (booksDirty) {
            booksDirty = false;
            StringBuilder out = new StringBuilder("# Uranium archive: books seen on " + server + "\n");
            for (Book book : BOOKS.values()) {
                out.append("#BOOK\t").append(book.title()).append('\t').append(book.author()).append('\t')
                        .append(book.atMs()).append('\t').append(book.where()).append('\n');
                for (String page : book.pages()) {
                    out.append("  ").append(page).append('\n');
                }
            }
            HuntFiles.write(HuntFiles.file(minecraft, "uranium-archive", server + "-books"), out.toString(), now);
        }
    }

    private static String places(Map<String, Place> map) {
        StringBuilder out = new StringBuilder("# Uranium archive: what was inside, when you last looked\n");
        for (Place place : map.values()) {
            out.append("#PLACE\t").append(place.atMs()).append('\t').append(place.label()).append('\n');
            for (String item : place.items()) {
                out.append("  ").append(item).append('\n');
            }
        }
        return out.toString();
    }

    static String label() {
        if (!enabled || key.isEmpty()) {
            return "Search the archive";
        }
        return "Search (" + SIGNS.size() + " signs, " + BOOKS.size() + " books, " + (PLACES.size() + MINE.size())
                + " containers)";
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

    static void reset() {
        save(Minecraft.getInstance(), true);
        enabled = false;
        key = "";
        server = "";
    }
}
