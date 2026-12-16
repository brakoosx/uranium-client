package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * World Atlas: a 2b2t-style map of what you've done in each world, kept per server and
 * dimension. Only what your own game already saw, no tricks on the server:
 * - Explored: every chunk your game has had loaded around you.
 * - Travel heat: how long you've spent in each chunk.
 * - Players seen: where other players came into your render distance, who, and how often.
 * Saved under config/uranium-atlas/. The map (AtlasScreen) shows it as heatmaps.
 */
final class WorldAtlas {
    /** One chunk's numbers. */
    static final class Cell {
        int seconds;
        int sightings;
        final Set<String> names = new HashSet<>();
    }

    record Sighting(long atMs, String name, int x, int z) {}

    private static volatile boolean enabled;
    private static volatile boolean trackPlayers = true;
    // Render thread only.
    private static String key = "";
    static final Map<Long, Cell> CELLS = new HashMap<>();
    static final Set<Long> EXPLORED = new HashSet<>();
    static final Deque<Sighting> RECENT = new ArrayDeque<>();
    private static final Map<String, Long> LAST_SEEN = new HashMap<>();
    private static long nextSecondMs;
    private static long nextExploreMs;
    private static long nextSaveMs;
    private static boolean dirty;

    private WorldAtlas() {}

    static long chunkKey(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    static int chunkX(long key) {
        return (int) (key >> 32);
    }

    static int chunkZ(long key) {
        return (int) key;
    }

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.level == null) {
            if (!key.isEmpty()) {
                save(minecraft);
                key = "";
            }
            return;
        }
        String now = Settings.currentServer(minecraft) + "|" + minecraft.level.dimension().identifier().getPath();
        if (!now.equals(key)) {
            save(minecraft);
            key = now;
            load(minecraft);
        }
        long ms = System.currentTimeMillis();
        if (ms >= nextSecondMs) {
            nextSecondMs = ms + 1000;
            int cx = player.chunkPosition().x();
            int cz = player.chunkPosition().z();
            CELLS.computeIfAbsent(chunkKey(cx, cz), k -> new Cell()).seconds++;
            EXPLORED.add(chunkKey(cx, cz));
            dirty = true;
            if (trackPlayers) {
                for (Player other : minecraft.level.players()) {
                    if (other == player) {
                        continue;
                    }
                    String name = other.getName().getString();
                    Long last = LAST_SEEN.put(name, ms);
                    if (last != null && ms - last < 60_000) {
                        continue; // still the same visit
                    }
                    int ox = other.chunkPosition().x();
                    int oz = other.chunkPosition().z();
                    Cell cell = CELLS.computeIfAbsent(chunkKey(ox, oz), k -> new Cell());
                    cell.sightings++;
                    cell.names.add(name);
                    RECENT.addFirst(new Sighting(ms, name, (int) other.getX(), (int) other.getZ()));
                    while (RECENT.size() > 200) {
                        RECENT.removeLast();
                    }
                }
            }
        }
        if (ms >= nextExploreMs) {
            nextExploreMs = ms + 5000;
            int radius = minecraft.options.getEffectiveRenderDistance();
            int cx = player.chunkPosition().x();
            int cz = player.chunkPosition().z();
            for (int dx = -radius; dx <= radius; dx++) {
                for (int dz = -radius; dz <= radius; dz++) {
                    if (minecraft.level.getChunkSource().getChunk(cx + dx, cz + dz, ChunkStatus.FULL, false) != null) {
                        EXPLORED.add(chunkKey(cx + dx, cz + dz));
                    }
                }
            }
        }
        if (ms >= nextSaveMs) {
            nextSaveMs = ms + 60_000;
            save(minecraft);
        }
    }

    private static Path file(Minecraft minecraft, String forKey) {
        String safe = forKey.replaceAll("[^A-Za-z0-9._-]", "_");
        return minecraft.gameDirectory.toPath().resolve("config").resolve("uranium-atlas").resolve(safe + ".txt");
    }

    private static void load(Minecraft minecraft) {
        CELLS.clear();
        EXPLORED.clear();
        RECENT.clear();
        LAST_SEEN.clear();
        dirty = false;
        Path path = file(minecraft, key);
        if (!Files.exists(path)) {
            return;
        }
        try {
            List<String> lines;
            synchronized (WorldAtlas.class) {
                lines = Files.readAllLines(path); // waits for a background save of this file
            }
            for (String line : lines) {
                String[] p = line.split(" ", 5);
                try {
                    switch (p[0]) {
                        case "e" -> EXPLORED.add(chunkKey(Integer.parseInt(p[1]), Integer.parseInt(p[2])));
                        case "c" -> {
                            Cell cell = CELLS.computeIfAbsent(chunkKey(Integer.parseInt(p[1]), Integer.parseInt(p[2])),
                                    k -> new Cell());
                            cell.seconds = Integer.parseInt(p[3]);
                            String[] rest = p.length > 4 ? p[4].split(" ", 2) : new String[] {"0"};
                            cell.sightings = Integer.parseInt(rest[0]);
                            if (rest.length > 1 && !rest[1].isBlank()) {
                                cell.names.addAll(List.of(rest[1].split(",")));
                            }
                        }
                        case "s" -> {
                            String[] rest = p[4].split(" ", 2);
                            RECENT.addLast(new Sighting(Long.parseLong(p[1]), rest.length > 1 ? rest[1] : "?",
                                    Integer.parseInt(p[2]), Integer.parseInt(p[3])));
                        }
                        default -> {
                        }
                    }
                } catch (RuntimeException badLine) {
                    // skip a broken line
                }
            }
        } catch (IOException failure) {
            UraniumLog.log("world atlas: couldn't read " + path.getFileName() + " (" + failure.getMessage() + ")");
        }
    }

    static void save(Minecraft minecraft) {
        save(minecraft, false);
    }

    /**
     * The text is put together here, on the game thread; the disk write runs in the
     * background (a big atlas was a hitch every minute) unless {@code now} (on unload). The
     * file is written beside the old one and swapped in, so a crash mid-write keeps the old one.
     */
    private static void save(Minecraft minecraft, boolean now) {
        if (key.isEmpty() || !dirty) {
            return;
        }
        dirty = false;
        StringBuilder out = new StringBuilder("# Uranium World Atlas: " + key + "\n");
        for (long chunk : EXPLORED) {
            out.append("e ").append(chunkX(chunk)).append(' ').append(chunkZ(chunk)).append('\n');
        }
        for (Map.Entry<Long, Cell> entry : CELLS.entrySet()) {
            Cell cell = entry.getValue();
            out.append("c ").append(chunkX(entry.getKey())).append(' ').append(chunkZ(entry.getKey())).append(' ')
                    .append(cell.seconds).append(' ').append(cell.sightings).append(' ')
                    .append(String.join(",", cell.names)).append('\n');
        }
        for (Sighting s : RECENT) {
            out.append("s ").append(s.atMs()).append(' ').append(s.x()).append(' ').append(s.z()).append(" 0 ")
                    .append(s.name()).append('\n');
        }
        Path path = file(minecraft, key);
        String text = out.toString();
        Runnable write = () -> write(path, text);
        if (now) {
            write.run();
        } else {
            java.util.concurrent.CompletableFuture.runAsync(write);
        }
    }

    private static void write(Path path, String text) {
        synchronized (WorldAtlas.class) {
            try {
                Files.createDirectories(path.getParent());
                Path temp = path.resolveSibling(path.getFileName() + ".tmp");
                Files.writeString(temp, text);
                Files.move(temp, path, java.nio.file.StandardCopyOption.REPLACE_EXISTING,
                        java.nio.file.StandardCopyOption.ATOMIC_MOVE);
            } catch (IOException failure) {
                UraniumLog.log("world atlas: couldn't save (" + failure.getMessage() + ")");
            }
        }
    }

    /** The most-seen players in this world, most first. */
    static List<Map.Entry<String, Integer>> topPlayers(int count) {
        Map<String, Integer> totals = new LinkedHashMap<>();
        for (Sighting s : RECENT) {
            totals.merge(s.name(), 1, Integer::sum);
        }
        List<Map.Entry<String, Integer>> list = new ArrayList<>(totals.entrySet());
        list.sort((a, b) -> b.getValue() - a.getValue());
        return list.subList(0, Math.min(count, list.size()));
    }

    static int chunksHere() {
        return EXPLORED.size();
    }

    static int playersSeenHere() {
        Set<String> names = new HashSet<>();
        for (Cell cell : CELLS.values()) {
            names.addAll(cell.names);
        }
        return names.size();
    }

    static String key() {
        return key;
    }

    static String dimension() {
        return key.contains("|") ? key.substring(key.indexOf('|') + 1).replace('_', ' ') : "";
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

    static boolean isTrackPlayers() {
        return trackPlayers;
    }

    static void setTrackPlayers(boolean on) {
        trackPlayers = on;
    }

    static void toggleTrackPlayers() {
        trackPlayers = !trackPlayers;
    }

    static String label() {
        return key.isEmpty() ? "Open the atlas" : "Open the atlas  (" + EXPLORED.size() + " chunks, "
                + playersSeenHere() + " players)";
    }

    static void reset() {
        save(Minecraft.getInstance(), true);
        enabled = false;
        key = "";
    }
}
