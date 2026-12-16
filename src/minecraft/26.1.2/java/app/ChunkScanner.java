package app;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;

/**
 * One scanner for every hunting module: each chunk that loads is looked at once (again if it
 * unloads and comes back), nearest first, a few per tick, and handed to every module that is
 * on. When a module turns on, everything loaded is looked at again for it.
 */
final class ChunkScanner {
    private static final int CHUNKS_PER_TICK = 6;
    private static final long REFRESH_MS = 500;
    // Render thread only.
    private static final Set<Long> LOADED = new HashSet<>();
    private static final List<Long> QUEUE = new ArrayList<>();
    private static ClientLevel lastLevel;
    private static int lastMask = -1;
    private static long nextRefreshMs;

    private ChunkScanner() {}

    /** Which modules want chunks; a change means everything is looked at again. */
    private static int mask() {
        return (BaseFinder.isEnabled() ? 1 : 0) | (ChunkTrails.isEnabled() ? 2 : 0)
                | (HighwayHelper.wantsChunks() ? 4 : 0) | (Archive.isEnabled() ? 8 : 0);
    }

    static void update(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        int mask = mask();
        if (level == null || minecraft.player == null || mask == 0) {
            clear();
            lastMask = mask;
            return;
        }
        if (level != lastLevel || mask != lastMask) {
            clear();
            lastLevel = level;
            lastMask = mask;
        }
        long now = System.nanoTime() / 1_000_000;
        if (now >= nextRefreshMs) {
            nextRefreshMs = now + REFRESH_MS;
            refresh(minecraft, level);
        }
        for (int i = 0; i < CHUNKS_PER_TICK && !QUEUE.isEmpty(); i++) {
            long key = QUEUE.remove(QUEUE.size() - 1);
            LevelChunk chunk = level.getChunkSource().getChunk(HuntFiles.chunkX(key), HuntFiles.chunkZ(key),
                    ChunkStatus.FULL, false);
            if (chunk == null) {
                continue;
            }
            if ((mask & 1) != 0) {
                BaseFinder.scan(minecraft, level, chunk);
            }
            if ((mask & 2) != 0) {
                ChunkTrails.scan(minecraft, level, chunk);
            }
            if ((mask & 4) != 0) {
                HighwayHelper.scan(minecraft, level, chunk);
            }
            if ((mask & 8) != 0) {
                Archive.scan(minecraft, level, chunk);
            }
        }
    }

    /** Chunks that just loaded go in the queue, nearest last (taken first). */
    private static void refresh(Minecraft minecraft, ClientLevel level) {
        int radius = minecraft.options.getEffectiveRenderDistance() + 1;
        ChunkPos center = minecraft.player.chunkPosition();
        Set<Long> now = new HashSet<>();
        List<long[]> fresh = new ArrayList<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = center.x() + dx;
                int z = center.z() + dz;
                if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) == null) {
                    continue;
                }
                long key = HuntFiles.chunkKey(x, z);
                now.add(key);
                if (!LOADED.contains(key)) {
                    fresh.add(new long[] {key, (long) dx * dx + (long) dz * dz});
                }
            }
        }
        LOADED.clear();
        LOADED.addAll(now);
        if (fresh.isEmpty()) {
            return;
        }
        QUEUE.removeIf(key -> !now.contains(key));
        for (long[] chunk : fresh) {
            QUEUE.add(chunk[0]);
        }
        // Farthest first in the list, since chunks are taken from the end.
        long cx = center.x();
        long cz = center.z();
        QUEUE.sort((a, b) -> Long.compare(distance(b, cx, cz), distance(a, cx, cz)));
    }

    private static long distance(long key, long cx, long cz) {
        long dx = HuntFiles.chunkX(key) - cx;
        long dz = HuntFiles.chunkZ(key) - cz;
        return dx * dx + dz * dz;
    }

    /** Is this chunk loaded right now (as of the last refresh)? */
    static boolean isLoaded(long key) {
        return LOADED.contains(key);
    }

    private static void clear() {
        LOADED.clear();
        QUEUE.clear();
        lastLevel = null;
        nextRefreshMs = 0;
    }

    static void reset() {
        clear();
        lastMask = -1;
    }
}
