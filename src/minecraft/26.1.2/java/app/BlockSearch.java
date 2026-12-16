package app;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.ChunkPos;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Block Search: type the blocks you want ("diamond_ore, ancient debris") and every one of
 * them in the chunks your game has loaded gets a colored box, seen through walls.
 *
 * A name matches that block, plus its deepslate twin. A name that isn't a block on its own
 * matches every block with it in the name ("diamond" finds the ores and the block).
 *
 * The search only reads chunks the game already has. It walks a few chunks per tick (one
 * full pass is about a second), and skips any 16x16x16 piece whose palette can't hold the
 * block, so most of the world costs nothing. The nearest 400 found get drawn.
 */
final class BlockSearch {
    private static final int CHUNKS_PER_TICK = 24;
    private static final int MAX_DRAWN = 400;
    private static final int MAX_PER_CHUNK = 2048;
    private static final int DEFAULT_COLOR = 0x00E5FF;
    // The color choices: a fixed color, or -1 for each ore's own color, -2 for rainbow.
    static final String[] COLOR_NAMES = {"Bright red", "Ore colors", "Orange", "Yellow", "Green", "Cyan",
            "Blue", "Purple", "Pink", "White", "Rainbow"};
    static final int[] COLOR_VALUES = {0xFF0000, -1, 0xFF8000, 0xFFFF00, 0x00FF00, 0x00FFFF, 0x2060FF,
            0xB000FF, 0xFF40C0, 0xFFFFFF, -2};
    /** How solid the inside of a box is, and how thick its edges are. */
    static final Num FILL = Num.value(35, 100, 5, "%");
    static final Num EDGE = Num.value(3, 10, 1, "");
    private static volatile int colorIndex;
    private static volatile boolean pulse;
    // Wool on top and on all four sides (under doesn't matter): shown green instead.
    private static final int COVERED = 0x00FF00;
    private static volatile boolean woolGreen = true;
    private static volatile boolean enabled;
    private static volatile String query = "diamond_ore";
    private static boolean registered;
    private static boolean broken;
    private static boolean drawFailed;
    // Render thread only.
    private static Set<Block> wanted = Set.of();
    private static String parsedQuery;
    private static final Map<Long, long[]> FOUND = new HashMap<>();
    private static final List<Long> TO_SCAN = new ArrayList<>();
    private static ClientLevel lastLevel;
    private static final long PASS_REST_MS = 1500;
    private static long nextPassMs;
    private static int found;

    private BlockSearch() {}

    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(BlockSearch::render);
            } catch (RuntimeException | LinkageError error) {
                broken = true;
                UraniumLog.log("block search: could not hook world drawing (" + error + ")");
            }
        }
        ClientLevel level = minecraft.level;
        if (!enabled || level == null || minecraft.player == null) {
            clear();
            return;
        }
        if (!query.equals(parsedQuery) || level != lastLevel) {
            parsedQuery = query;
            wanted = parse(query);
            lastLevel = level;
            clear();
        }
        if (wanted.isEmpty()) {
            return;
        }
        // A short rest between full passes: rescanning nonstop cost CPU every tick for
        // nothing, while new chunks and mined blocks still show within a second and a half.
        long now = System.nanoTime() / 1_000_000;
        if (TO_SCAN.isEmpty() && now >= nextPassMs) {
            queueLoadedChunks(minecraft, level);
        }
        boolean scanning = !TO_SCAN.isEmpty();
        for (int i = 0; i < CHUNKS_PER_TICK && !TO_SCAN.isEmpty(); i++) {
            long key = TO_SCAN.remove(TO_SCAN.size() - 1);
            scan(level, (int) (key >> 32), (int) key, key);
        }
        if (scanning && TO_SCAN.isEmpty()) {
            nextPassMs = now + PASS_REST_MS; // the rest starts once a pass is done
        }
        int total = 0;
        for (long[] list : FOUND.values()) {
            total += list.length;
        }
        found = total;
    }

    /** Every loaded chunk around you, nearest scanned first; chunks that left are dropped. */
    private static void queueLoadedChunks(Minecraft minecraft, ClientLevel level) {
        int radius = minecraft.options.getEffectiveRenderDistance() + 1;
        ChunkPos center = minecraft.player.chunkPosition();
        List<long[]> chunks = new ArrayList<>();
        Set<Long> loaded = new HashSet<>();
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                int x = center.x() + dx;
                int z = center.z() + dz;
                if (level.getChunkSource().getChunk(x, z, ChunkStatus.FULL, false) != null) {
                    long key = ((long) x << 32) | (z & 0xFFFFFFFFL);
                    loaded.add(key);
                    chunks.add(new long[] {key, (long) dx * dx + (long) dz * dz});
                }
            }
        }
        FOUND.keySet().removeIf(key -> !loaded.contains(key));
        // Farthest first in the list, since scanning takes from the end.
        chunks.sort((a, b) -> Long.compare(b[1], a[1]));
        for (long[] chunk : chunks) {
            TO_SCAN.add(chunk[0]);
        }
    }

    private static void scan(ClientLevel level, int chunkX, int chunkZ, long key) {
        LevelChunk chunk = level.getChunkSource().getChunk(chunkX, chunkZ, ChunkStatus.FULL, false);
        if (chunk == null) {
            FOUND.remove(key);
            return;
        }
        Set<Block> blocks = wanted;
        LevelChunkSection[] sections = chunk.getSections();
        int minSection = level.getMinSectionY();
        long[] hits = new long[64];
        int count = 0;
        for (int s = 0; s < sections.length && count < MAX_PER_CHUNK; s++) {
            LevelChunkSection section = sections[s];
            if (section == null || section.hasOnlyAir() || !section.maybeHas(state -> blocks.contains(state.getBlock()))) {
                continue;
            }
            int baseY = (minSection + s) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        if (blocks.contains(section.getBlockState(x, y, z).getBlock())) {
                            if (count == hits.length) {
                                hits = java.util.Arrays.copyOf(hits, count * 2);
                            }
                            hits[count++] = BlockPos.asLong((chunkX << 4) + x, baseY + y, (chunkZ << 4) + z);
                        }
                    }
                }
            }
        }
        if (count == 0) {
            FOUND.remove(key);
        } else {
            FOUND.put(key, java.util.Arrays.copyOf(hits, Math.min(count, MAX_PER_CHUNK)));
        }
    }

    /** "diamond_ore, ancient debris" into blocks. */
    static Set<Block> parse(String text) {
        Set<Block> out = new HashSet<>();
        for (String raw : text.split(",")) {
            String name = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
            if (name.startsWith("minecraft:")) {
                name = name.substring("minecraft:".length());
            }
            if (name.isEmpty()) {
                continue;
            }
            Identifier exact = Identifier.tryParse("minecraft:" + name);
            if (exact != null && BuiltInRegistries.BLOCK.containsKey(exact)) {
                out.add(BuiltInRegistries.BLOCK.getValue(exact));
                Identifier deep = Identifier.tryParse("minecraft:deepslate_" + name);
                if (deep != null && BuiltInRegistries.BLOCK.containsKey(deep)) {
                    out.add(BuiltInRegistries.BLOCK.getValue(deep));
                }
                continue;
            }
            for (Identifier id : BuiltInRegistries.BLOCK.keySet()) {
                if (id.getPath().contains(name)) {
                    out.add(BuiltInRegistries.BLOCK.getValue(id));
                }
            }
        }
        out.remove(BuiltInRegistries.BLOCK.getValue(Identifier.withDefaultNamespace("air")));
        return out;
    }

    /** What the box should look like for this block: ores get their ore's color. */
    private static int color(Block block) {
        String id = BuiltInRegistries.BLOCK.getKey(block).getPath();
        if (id.contains("diamond")) return 0x4AEDD9;
        if (id.contains("emerald")) return 0x17DD62;
        if (id.contains("gold")) return 0xFCEE4B;
        if (id.contains("iron")) return 0xD8AF93;
        if (id.contains("redstone")) return 0xFF2020;
        if (id.contains("lapis")) return 0x345EC3;
        if (id.contains("copper")) return 0xE77C56;
        if (id.contains("coal")) return 0x505050;
        if (id.contains("debris")) return 0x9B6B4D;
        if (id.contains("quartz")) return 0xEDE6DD;
        if (id.contains("spawner")) return 0xFF55FF;
        if (id.contains("chest") || id.contains("barrel") || id.contains("shulker")) return 0xFFAA00;
        int map = block.defaultMapColor().col;
        return map == 0 ? DEFAULT_COLOR : map;
    }

    private static void render(LevelRenderContext context) {
        if (!enabled || broken || FOUND.isEmpty() || HudFilter.isHideAll()) {
            return;
        }
        try {
            draw(context);
        } catch (RuntimeException error) {
            if (!drawFailed) {
                drawFailed = true;
                UraniumLog.log("block search: drawing failed, skipped this frame: " + error);
            }
        } catch (LinkageError error) {
            broken = true;
            UraniumLog.log("block search: switched off, this game version draws differently (" + error + ")");
        }
    }

    private static void draw(LevelRenderContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null) {
            return;
        }
        Vec3 camera = minecraft.gameRenderer.getMainCamera().position();
        // The nearest ones, so a cave full of hits doesn't draw thousands of boxes.
        List<long[]> near = new ArrayList<>();
        for (long[] list : FOUND.values()) {
            for (long pos : list) {
                double dx = BlockPos.getX(pos) + 0.5 - camera.x;
                double dy = BlockPos.getY(pos) + 0.5 - camera.y;
                double dz = BlockPos.getZ(pos) + 0.5 - camera.z;
                near.add(new long[] {pos, Double.doubleToLongBits(dx * dx + dy * dy + dz * dz)});
            }
        }
        if (near.size() > MAX_DRAWN) {
            near.sort((a, b) -> Double.compare(Double.longBitsToDouble(a[1]), Double.longBitsToDouble(b[1])));
            near = near.subList(0, MAX_DRAWN);
        }
        PoseStack pose = context.poseStack();
        // The name-tag background type: drawn on top of everything, so walls don't hide it.
        RenderType type = RenderTypes.textBackgroundSeeThrough();
        VertexConsumer buffer = context.bufferSource().getBuffer(type);
        Map<Block, Integer> colors = new HashMap<>();
        for (Iterator<long[]> it = near.iterator(); it.hasNext(); ) {
            long pos = it.next()[0];
            BlockPos at = BlockPos.of(pos);
            BlockState state = level.getBlockState(at);
            if (!wanted.contains(state.getBlock())) {
                continue; // mined since the last pass
            }
            int rgb = woolGreen && coveredInWool(level, at) ? COVERED
                    : colors.computeIfAbsent(state.getBlock(), BlockSearch::pickColor);
            float x = (float) (at.getX() - camera.x);
            float y = (float) (at.getY() - camera.y);
            float z = (float) (at.getZ() - camera.z);
            outlinedBox(pose.last(), buffer, x, y, z, rgb);
        }
        context.bufferSource().endBatch(type);
    }

    /** Wool above it and on all four sides; what's under it doesn't count. */
    private static boolean coveredInWool(ClientLevel level, BlockPos at) {
        return level.getBlockState(at.above()).is(net.minecraft.tags.BlockTags.WOOL)
                && level.getBlockState(at.north()).is(net.minecraft.tags.BlockTags.WOOL)
                && level.getBlockState(at.south()).is(net.minecraft.tags.BlockTags.WOOL)
                && level.getBlockState(at.east()).is(net.minecraft.tags.BlockTags.WOOL)
                && level.getBlockState(at.west()).is(net.minecraft.tags.BlockTags.WOOL);
    }

    static boolean isWoolGreen() {
        return woolGreen;
    }

    static void setWoolGreen(boolean on) {
        woolGreen = on;
    }

    static void toggleWoolGreen() {
        woolGreen = !woolGreen;
    }

    /** The box color for this block from the Color setting. */
    private static int pickColor(Block block) {
        int chosen = COLOR_VALUES[colorIndex];
        if (chosen == -1) {
            return color(block);
        }
        if (chosen == -2) {
            float hue = (System.currentTimeMillis() % 4000) / 4000F;
            return java.awt.Color.HSBtoRGB(hue, 1F, 1F) & 0xFFFFFF;
        }
        return chosen;
    }

    /** A see-through fill with solid edges, one block big. */
    private static void outlinedBox(PoseStack.Pose pose, VertexConsumer buffer, float x, float y, float z, int rgb) {
        sizedBox(pose, buffer, x, y, z, x + 1, y + 1, z + 1, rgb, FILL.low(), pulse, EDGE.low());
    }

    /** Any size of box: fill in percent, edges in hundredths of a block (0 for none). */
    static void sizedBox(PoseStack.Pose pose, VertexConsumer buffer, float x, float y, float z, float x2, float y2,
            float z2, int rgb, int fillPercent, boolean pulse, int edgeHundredths) {
        float in = 0.002F;
        double fill = fillPercent / 100.0;
        if (pulse) {
            fill *= 0.55 + 0.45 * Math.sin(System.currentTimeMillis() / 250.0);
        }
        int fillAlpha = (int) Math.round(Math.max(0, Math.min(1, fill)) * 255);
        if (fillAlpha > 0) {
            lit(pose, buffer, x + in, y + in, z + in, x2 - in, y2 - in, z2 - in, fillAlpha << 24 | rgb);
        }
        if (edgeHundredths <= 0) {
            return;
        }
        float t = edgeHundredths / 100F;
        int edge = 0xFF000000 | rgb;
        float w = x2 - x;
        float h = y2 - y;
        float d = z2 - z;
        for (int a = 0; a <= 1; a++) {
            for (int b = 0; b <= 1; b++) {
                // Along X, Y and Z: the edge sits inside the box at each corner.
                float ex = x + a * (w - t);
                float ey = y + a * (h - t);
                float ey2 = y + b * (h - t);
                float ez = z + b * (d - t);
                lit(pose, buffer, x, ey, ez, x2, ey + t, ez + t, edge);
                lit(pose, buffer, ex, y, ez, ex + t, y2, ez + t, edge);
                lit(pose, buffer, ex, ey2, z, ex + t, ey2 + t, z2, edge);
            }
        }
    }

    /** WorldDraw.box, with the full-bright light the name-tag type asks for. */
    private static void lit(PoseStack.Pose pose, VertexConsumer buffer, float x1, float y1, float z1,
            float x2, float y2, float z2, int color) {
        quad(pose, buffer, x1, y1, z1, x2, y1, z1, x2, y1, z2, x1, y1, z2, color);
        quad(pose, buffer, x1, y2, z1, x2, y2, z1, x2, y2, z2, x1, y2, z2, color);
        quad(pose, buffer, x1, y1, z1, x2, y1, z1, x2, y2, z1, x1, y2, z1, color);
        quad(pose, buffer, x1, y1, z2, x2, y1, z2, x2, y2, z2, x1, y2, z2, color);
        quad(pose, buffer, x1, y1, z1, x1, y1, z2, x1, y2, z2, x1, y2, z1, color);
        quad(pose, buffer, x2, y1, z1, x2, y1, z2, x2, y2, z2, x2, y2, z1, color);
    }

    private static void quad(PoseStack.Pose pose, VertexConsumer buffer, float ax, float ay, float az,
            float bx, float by, float bz, float cx, float cy, float cz, float dx, float dy, float dz, int color) {
        int light = LightCoordsUtil.FULL_BRIGHT;
        buffer.addVertex(pose, ax, ay, az).setColor(color).setLight(light);
        buffer.addVertex(pose, bx, by, bz).setColor(color).setLight(light);
        buffer.addVertex(pose, cx, cy, cz).setColor(color).setLight(light);
        buffer.addVertex(pose, dx, dy, dz).setColor(color).setLight(light);
        buffer.addVertex(pose, dx, dy, dz).setColor(color).setLight(light);
        buffer.addVertex(pose, cx, cy, cz).setColor(color).setLight(light);
        buffer.addVertex(pose, bx, by, bz).setColor(color).setLight(light);
        buffer.addVertex(pose, ax, ay, az).setColor(color).setLight(light);
    }

    /** Menu: adds the block under your crosshair to the search. */
    static void addLookedAt(Minecraft minecraft) {
        HitResult hit = minecraft.hitResult;
        if (minecraft.level == null || !(hit instanceof BlockHitResult blockHit) || hit.getType() != HitResult.Type.BLOCK) {
            return;
        }
        String id = BuiltInRegistries.BLOCK.getKey(minecraft.level.getBlockState(blockHit.getBlockPos()).getBlock()).getPath();
        String now = query.trim();
        for (String part : now.split(",")) {
            if (part.trim().equalsIgnoreCase(id)) {
                return;
            }
        }
        query = now.isEmpty() ? id : now + ", " + id;
        Settings.save(minecraft);
    }

    static String label() {
        String shown = query.isBlank() ? "nothing" : query;
        if (shown.length() > 28) {
            shown = shown.substring(0, 27) + "...";
        }
        return "Blocks: " + shown + (enabled ? "  (" + found + " found)" : "");
    }

    static String colorLabel() {
        return COLOR_NAMES[colorIndex];
    }

    static void cycleColor() {
        colorIndex = (colorIndex + 1) % COLOR_NAMES.length;
    }

    static void setColor(String name) {
        for (int i = 0; i < COLOR_NAMES.length; i++) {
            if (COLOR_NAMES[i].equalsIgnoreCase(name)) {
                colorIndex = i;
            }
        }
    }

    static boolean isPulse() {
        return pulse;
    }

    static void setPulse(boolean on) {
        pulse = on;
    }

    static void togglePulse() {
        pulse = !pulse;
    }

    static String query() {
        return query;
    }

    static void setQuery(String text) {
        query = text == null ? "" : text.trim();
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

    private static void clear() {
        FOUND.clear();
        TO_SCAN.clear();
        nextPassMs = 0;
        found = 0;
    }

    static void reset() {
        enabled = false;
        clear();
        parsedQuery = null;
        lastLevel = null;
    }
}
