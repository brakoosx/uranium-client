package app;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.level.block.BedBlock;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.ChestBlock;
import net.minecraft.world.level.block.ShulkerBoxBlock;
import net.minecraft.world.level.block.entity.BlockEntity;
import net.minecraft.world.level.block.entity.SignBlockEntity;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BedPart;
import net.minecraft.world.level.block.state.properties.ChestType;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.phys.Vec3;

/**
 * Base Finder: reads every chunk that loads for signs of players and rates it 0-100.
 * - Strong signs (never made by world generation): shulker boxes, ender chests, hoppers,
 *   droppers, beacons, signs, lit portals, a straight tunnel through the whole chunk.
 * - Weak signs (villages and structures have them too): chests, barrels, beds, farmland,
 *   torches and lanterns; skipped next to natural structures (spawners, bells, ancient city,
 *   monument, end city, bastion, stronghold blocks).
 * - Lots of containers close together: a stash alert, once per area.
 * Good finds go in the hunt log (config/uranium-hunt), once per chunk ever, and on the atlas.
 * Chunks you've spent minutes in (World Atlas) are yours and skipped.
 */
final class BaseFinder {
    static final Num STASH_SIZE = Num.value(8, 40, 1, " containers");
    static final Num MIN_SCORE = Num.value(40, 100, 5, "");
    private static final int MAX_LOG_LINES = 20_000;
    private static final int MAX_LABELS = 40;
    private static final long SAVE_MS = 30_000;
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm");
    private static final Set<Block> LIGHTS = Set.of(Blocks.TORCH, Blocks.WALL_TORCH, Blocks.SOUL_TORCH,
            Blocks.SOUL_WALL_TORCH, Blocks.LANTERN, Blocks.SOUL_LANTERN, Blocks.JACK_O_LANTERN, Blocks.SEA_LANTERN,
            Blocks.REDSTONE_LAMP);
    // Blocks only structures have: chests and lights next to them were made by the world.
    private static final Set<Block> NATURAL = Set.of(Blocks.END_PORTAL_FRAME, Blocks.REINFORCED_DEEPSLATE,
            Blocks.SCULK_SHRIEKER, Blocks.PRISMARINE, Blocks.PRISMARINE_BRICKS, Blocks.DARK_PRISMARINE,
            Blocks.PURPUR_BLOCK, Blocks.PURPUR_PILLAR, Blocks.POLISHED_BLACKSTONE_BRICKS, Blocks.GILDED_BLACKSTONE,
            Blocks.MOSSY_COBBLESTONE, Blocks.SPAWNER, Blocks.TRIAL_SPAWNER, Blocks.VAULT, Blocks.BELL);
    private static final Set<Block> WANTED_IN_SECTIONS = new HashSet<>();

    static {
        WANTED_IN_SECTIONS.addAll(LIGHTS);
        WANTED_IN_SECTIONS.addAll(NATURAL);
        WANTED_IN_SECTIONS.add(Blocks.FARMLAND);
        WANTED_IN_SECTIONS.add(Blocks.NETHER_PORTAL);
    }

    /** What one chunk showed. */
    record Find(int score, int containers, boolean strong, String summary, long bestPos) {}

    private static volatile boolean enabled;
    private static volatile boolean alerts = true;
    private static volatile boolean labels = true;
    private static volatile boolean tunnels = true;
    private static boolean registered;
    private static boolean broken;
    private static boolean drawFailed;
    // Render thread only, for the world you're in.
    private static String key = "";
    private static final Map<Long, Find> FINDS = new HashMap<>();
    private static final Set<Long> NATURAL_CHUNKS = new HashSet<>();
    private static final Set<Long> ALERTED = new HashSet<>();
    private static final Set<Long> LOGGED = new HashSet<>();
    private static final List<String> LOG = new ArrayList<>();
    private static boolean dirty;
    private static long nextSaveMs;
    private static long nextPruneMs;
    private static int stashes;

    private BaseFinder() {}

    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(BaseFinder::render);
            } catch (RuntimeException | LinkageError error) {
                broken = true;
                UraniumLog.log("base finder: could not hook world drawing (" + error + ")");
            }
        }
        String now = enabled ? HuntFiles.key(minecraft) : "";
        if (!now.equals(key)) {
            save(minecraft, true);
            key = now;
            load(minecraft);
        }
        long ms = System.currentTimeMillis();
        if (ms >= nextPruneMs) {
            // Chunks that unloaded: their finds are in the log; keep memory flat on long trips.
            nextPruneMs = ms + 5000;
            FINDS.keySet().removeIf(chunk -> !ChunkScanner.isLoaded(chunk));
            NATURAL_CHUNKS.removeIf(chunk -> !ChunkScanner.isLoaded(chunk));
        }
        if (dirty && ms >= nextSaveMs) {
            nextSaveMs = ms + SAVE_MS;
            save(minecraft, false);
        }
    }

    /** From the chunk scanner: rate one chunk that just loaded. */
    static void scan(Minecraft minecraft, ClientLevel level, LevelChunk chunk) {
        if (key.isEmpty()) {
            return;
        }
        int cx = chunk.getPos().x();
        int cz = chunk.getPos().z();
        long chunkKey = HuntFiles.chunkKey(cx, cz);
        if (HuntFiles.ownChunk(minecraft, cx, cz)) {
            FINDS.remove(chunkKey);
            return;
        }
        String dimension = HuntFiles.dimension(key);
        boolean overworld = dimension.equals("overworld");
        boolean end = dimension.equals("the_end");
        int shulkers = 0;
        int enderChests = 0;
        int hoppers = 0;
        int beacons = 0;
        int signs = 0;
        int beds = 0;
        int containers = 0;
        boolean natural = false;
        long bestPos = Long.MIN_VALUE;
        int bestWeight = 0;
        for (BlockEntity entity : chunk.getBlockEntities().values()) {
            BlockState state = entity.getBlockState();
            Block block = state.getBlock();
            int weight = 0;
            if (block instanceof ShulkerBoxBlock) {
                shulkers++;
                containers++;
                weight = 30;
            } else if (block == Blocks.ENDER_CHEST) {
                enderChests++;
                weight = 25;
            } else if (block == Blocks.HOPPER || block == Blocks.DROPPER) {
                hoppers++;
                weight = 15;
            } else if (block == Blocks.BEACON) {
                beacons++;
                weight = 20;
            } else if (entity instanceof SignBlockEntity) {
                signs++;
                weight = 10;
            } else if (block instanceof BedBlock) {
                if (state.getValue(BedBlock.PART) == BedPart.HEAD) {
                    beds++;
                    weight = 8;
                }
            } else if (block instanceof ChestBlock) {
                // A double chest is two blocks; count the left half only.
                if (state.getValue(ChestBlock.TYPE) != ChestType.RIGHT) {
                    containers++;
                    weight = 3;
                }
            } else if (block == Blocks.BARREL) {
                containers++;
                weight = 3;
            } else if (NATURAL.contains(block)) {
                natural = true;
            }
            if (weight > bestWeight) {
                bestWeight = weight;
                bestPos = entity.getBlockPos().asLong();
            }
        }
        int lights = 0;
        int farmland = 0;
        int portals = 0;
        long portalPos = Long.MIN_VALUE;
        LevelChunkSection[] sections = chunk.getSections();
        int minSection = level.getMinSectionY();
        for (int s = 0; s < sections.length; s++) {
            LevelChunkSection section = sections[s];
            if (section == null || section.hasOnlyAir()
                    || !section.maybeHas(st -> WANTED_IN_SECTIONS.contains(st.getBlock()))) {
                continue;
            }
            int baseY = (minSection + s) << 4;
            for (int y = 0; y < 16; y++) {
                for (int z = 0; z < 16; z++) {
                    for (int x = 0; x < 16; x++) {
                        Block block = section.getBlockState(x, y, z).getBlock();
                        if (!WANTED_IN_SECTIONS.contains(block)) {
                            continue;
                        }
                        if (LIGHTS.contains(block)) {
                            lights++;
                        } else if (block == Blocks.FARMLAND) {
                            farmland++;
                        } else if (block == Blocks.NETHER_PORTAL) {
                            portals++;
                            if (portalPos == Long.MIN_VALUE) {
                                portalPos = BlockPos.asLong((cx << 4) + x, baseY + y, (cz << 4) + z);
                            }
                        } else {
                            natural = true;
                        }
                    }
                }
            }
        }
        if (natural) {
            NATURAL_CHUNKS.add(chunkKey);
        }
        boolean nearNatural = natural || nearNatural(cx, cz);
        boolean tunnel = tunnels && !end && !nearHighway(cx, cz) && tunnel(level, chunk);

        // Strong signs count everywhere; weak ones only away from natural structures.
        int score = 0;
        List<String> parts = new ArrayList<>();
        score += part(parts, shulkers, 30, "shulker box", "shulker boxes");
        score += part(parts, enderChests, 25, "ender chest", "ender chests");
        score += part(parts, hoppers, 15, "hopper", "hoppers");
        score += part(parts, beacons, 20, "beacon", "beacons");
        score += part(parts, signs, 10, "sign", "signs");
        if (portals > 0) {
            score += 20;
            parts.add("lit portal");
            if (bestWeight < 20) {
                bestPos = portalPos;
                bestWeight = 20;
            }
        }
        if (tunnel) {
            score += 15;
            parts.add("tunnel");
        }
        boolean strong = score > 0;
        // A bed in the Nether or End is always a player's (it explodes there).
        if (beds > 0 && (!overworld || !nearNatural)) {
            score += part(parts, beds, 10, "bed", "beds");
        }
        if (!nearNatural) {
            if (farmland >= 12) {
                score += 15;
                parts.add(farmland + " farmland");
            }
            if (lights > 0) {
                score += Math.min(20, lights * 5);
                parts.add(lights + (lights == 1 ? " light" : " lights"));
            }
        }
        int cluster = containers + neighbourContainers(cx, cz);
        if (cluster >= 4 && (!nearNatural || strong)) {
            score += 20;
        }
        if (containers > 0) {
            parts.add(containers + (containers == 1 ? " container" : " containers"));
        }
        score = Math.min(100, score);
        if (bestPos == Long.MIN_VALUE) {
            bestPos = BlockPos.asLong((cx << 4) + 8, (int) minecraft.player.getY(), (cz << 4) + 8);
        }
        if (score == 0 && containers == 0) {
            FINDS.remove(chunkKey);
            return;
        }
        Find find = new Find(score, containers, strong, String.join(", ", parts), bestPos);
        FINDS.put(chunkKey, find);
        boolean stash = checkStash(minecraft, cx, cz, cluster, nearNatural && !strong);
        if (score >= MIN_SCORE.low() || stash) {
            log(cx, cz, find, stash);
        }
    }

    private static int part(List<String> parts, int count, int weight, String one, String many) {
        if (count <= 0) {
            return 0;
        }
        parts.add(count + " " + (count == 1 ? one : many));
        return weight * Math.min(count, 3);
    }

    private static boolean nearNatural(int cx, int cz) {
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (NATURAL_CHUNKS.contains(HuntFiles.chunkKey(cx + dx, cz + dz))) {
                    return true;
                }
            }
        }
        return false;
    }

    private static int neighbourContainers(int cx, int cz) {
        int total = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if (dx != 0 || dz != 0) {
                    Find find = FINDS.get(HuntFiles.chunkKey(cx + dx, cz + dz));
                    total += find == null ? 0 : find.containers();
                }
            }
        }
        return total;
    }

    /** Highways are player tunnels too, but not bases: chunks along the axes and diagonals are left out. */
    static boolean nearHighway(int cx, int cz) {
        int x = (cx << 4) + 8;
        int z = (cz << 4) + 8;
        return Math.abs(x) < 24 || Math.abs(z) < 24 || Math.abs(Math.abs(x) - Math.abs(z)) < 24;
    }

    /** A stash: lots of containers around here, alerted once per area. */
    private static boolean checkStash(Minecraft minecraft, int cx, int cz, int cluster, boolean natural) {
        if (natural || cluster < STASH_SIZE.low()) {
            return false;
        }
        for (int dx = -2; dx <= 2; dx++) {
            for (int dz = -2; dz <= 2; dz++) {
                if (ALERTED.contains(HuntFiles.chunkKey(cx + dx, cz + dz))) {
                    return false;
                }
            }
        }
        ALERTED.add(HuntFiles.chunkKey(cx, cz));
        stashes++;
        int x = (cx << 4) + 8;
        int z = (cz << 4) + 8;
        String text = "Stash? " + cluster + " containers around " + x + ", " + z;
        SpearDash.setStatus(text);
        UraniumLog.log("base finder: " + text);
        if (alerts) {
            HuntFiles.tell(minecraft, "§d" + text);
            HuntFiles.ping(minecraft, 1.8F);
        }
        return true;
    }

    private static void log(int cx, int cz, Find find, boolean stash) {
        if (!LOGGED.add(HuntFiles.chunkKey(cx, cz))) {
            return;
        }
        BlockPos at = BlockPos.of(find.bestPos());
        LOG.add(LocalDateTime.now().format(DATE) + " | " + at.getX() + " " + at.getY() + " " + at.getZ()
                + " | score " + find.score() + (stash ? " | STASH" : "") + " | " + find.summary());
        while (LOG.size() > MAX_LOG_LINES) {
            LOG.remove(0);
        }
        dirty = true;
    }

    /** A 1x2 or 2x2 air run straight through the whole chunk, solid all round: only players dig those. */
    private static boolean tunnel(ClientLevel level, LevelChunk chunk) {
        int baseX = chunk.getPos().x() << 4;
        int baseZ = chunk.getPos().z() << 4;
        LevelChunkSection[] sections = chunk.getSections();
        int minSection = level.getMinSectionY();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int s = 0; s < sections.length; s++) {
            if (sections[s] == null || sections[s].hasOnlyAir()) {
                continue;
            }
            int sectionY = (minSection + s) << 4;
            for (int y = sectionY; y < sectionY + 16; y++) {
                if (y - 1 < level.getMinY() || y + 2 > level.getMaxY()) {
                    continue;
                }
                for (int across = 1; across <= 13; across++) {
                    for (int width = 1; width <= 2; width++) {
                        if (run(chunk, at, baseX, baseZ, y, across, width, true)
                                || run(chunk, at, baseX, baseZ, y, across, width, false)) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** One straight run along x (or z) at this height, {@code width} wide starting {@code across} in. */
    private static boolean run(LevelChunk chunk, BlockPos.MutableBlockPos at, int baseX, int baseZ, int y,
            int across, int width, boolean alongX) {
        // Quick no: the middle of the run has to be air first.
        if (!air(chunk, at, baseX, baseZ, alongX, 8, y, across)) {
            return false;
        }
        for (int along = 0; along < 16; along++) {
            for (int w = 0; w < width; w++) {
                int a = across + w;
                if (!air(chunk, at, baseX, baseZ, alongX, along, y, a)
                        || !air(chunk, at, baseX, baseZ, alongX, along, y + 1, a)
                        || !solid(chunk, at, baseX, baseZ, alongX, along, y - 1, a)
                        || !solid(chunk, at, baseX, baseZ, alongX, along, y + 2, a)) {
                    return false;
                }
            }
            if (!solid(chunk, at, baseX, baseZ, alongX, along, y, across - 1)
                    || !solid(chunk, at, baseX, baseZ, alongX, along, y + 1, across - 1)
                    || !solid(chunk, at, baseX, baseZ, alongX, along, y, across + width)
                    || !solid(chunk, at, baseX, baseZ, alongX, along, y + 1, across + width)) {
                return false;
            }
        }
        return true;
    }

    private static BlockState state(LevelChunk chunk, BlockPos.MutableBlockPos at, int baseX, int baseZ,
            boolean alongX, int along, int y, int across) {
        if (alongX) {
            at.set(baseX + along, y, baseZ + across);
        } else {
            at.set(baseX + across, y, baseZ + along);
        }
        return chunk.getBlockState(at);
    }

    private static boolean air(LevelChunk chunk, BlockPos.MutableBlockPos at, int baseX, int baseZ,
            boolean alongX, int along, int y, int across) {
        return state(chunk, at, baseX, baseZ, alongX, along, y, across).isAir();
    }

    private static boolean solid(LevelChunk chunk, BlockPos.MutableBlockPos at, int baseX, int baseZ,
            boolean alongX, int along, int y, int across) {
        BlockState state = state(chunk, at, baseX, baseZ, alongX, along, y, across);
        return !state.isAir() && state.getFluidState().isEmpty();
    }

    private static void render(LevelRenderContext context) {
        if (!enabled || !labels || broken || FINDS.isEmpty() || HudFilter.isHideAll()) {
            return;
        }
        try {
            draw(context);
        } catch (RuntimeException | LinkageError error) {
            if (!drawFailed) {
                drawFailed = true;
                UraniumLog.log("base finder: drawing failed, skipped: " + error);
            }
        }
    }

    private static void draw(LevelRenderContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        Vec3 camera = minecraft.gameRenderer.getMainCamera().position();
        List<Map.Entry<Long, Find>> shown = new ArrayList<>();
        for (Map.Entry<Long, Find> entry : FINDS.entrySet()) {
            Find find = entry.getValue();
            if (find.score() >= MIN_SCORE.low() && ChunkScanner.isLoaded(entry.getKey())) {
                shown.add(entry);
            }
        }
        if (shown.isEmpty()) {
            return;
        }
        shown.sort((a, b) -> Double.compare(distance(a.getValue(), camera), distance(b.getValue(), camera)));
        if (shown.size() > MAX_LABELS) {
            shown = shown.subList(0, MAX_LABELS);
        }
        PoseStack pose = context.poseStack();
        RenderType type = RenderTypes.textBackgroundSeeThrough();
        VertexConsumer buffer = context.bufferSource().getBuffer(type);
        for (Map.Entry<Long, Find> entry : shown) {
            BlockPos at = BlockPos.of(entry.getValue().bestPos());
            float x = (float) (at.getX() - camera.x);
            float y = (float) (at.getY() - camera.y);
            float z = (float) (at.getZ() - camera.z);
            BlockSearch.sizedBox(pose.last(), buffer, x, y, z, x + 1, y + 1, z + 1, color(entry.getValue().score()),
                    25, true, 4);
        }
        context.bufferSource().endBatch(type);
        for (Map.Entry<Long, Find> entry : shown) {
            Find find = entry.getValue();
            BlockPos at = BlockPos.of(find.bestPos());
            Vec3 spot = new Vec3(at.getX() + 0.5 - camera.x, at.getY() + 1.6 - camera.y, at.getZ() + 0.5 - camera.z);
            String summary = find.summary().length() > 48 ? find.summary().substring(0, 47) + "..." : find.summary();
            label(minecraft, pose, context, spot, "Base " + find.score() + "  " + summary, color(find.score()));
        }
        context.bufferSource().endBatch();
    }

    private static double distance(Find find, Vec3 camera) {
        BlockPos at = BlockPos.of(find.bestPos());
        return at.distToCenterSqr(camera);
    }

    private static int color(int score) {
        return score >= 80 ? 0xFF3DDB : score >= 60 ? 0xC77DFF : 0x7FB2FF;
    }

    private static void label(Minecraft minecraft, PoseStack pose, LevelRenderContext context, Vec3 at, String text,
            int color) {
        float scale = (float) Math.max(0.025, at.length() * 0.0025);
        pose.pushPose();
        pose.translate(at.x, at.y, at.z);
        pose.mulPose(minecraft.gameRenderer.getMainCamera().rotation());
        pose.scale(scale, -scale, scale);
        Font font = minecraft.font;
        font.drawInBatch(text, -font.width(text) / 2.0F, 0, color, true, pose.last().pose(), context.bufferSource(),
                Font.DisplayMode.SEE_THROUGH, 0x60000000, LightCoordsUtil.FULL_BRIGHT);
        pose.popPose();
    }

    private static void load(Minecraft minecraft) {
        FINDS.clear();
        NATURAL_CHUNKS.clear();
        ALERTED.clear();
        LOGGED.clear();
        LOG.clear();
        dirty = false;
        stashes = 0;
        if (key.isEmpty()) {
            return;
        }
        for (String line : HuntFiles.read(HuntFiles.file(minecraft, "uranium-hunt", key))) {
            if (line.isBlank() || line.startsWith("#")) {
                continue;
            }
            LOG.add(line);
            int[] xz = spot(line);
            if (xz != null) {
                LOGGED.add(HuntFiles.chunkKey(xz[0] >> 4, xz[1] >> 4));
            }
        }
        while (LOG.size() > MAX_LOG_LINES) {
            LOG.remove(0);
        }
    }

    private static void save(Minecraft minecraft, boolean now) {
        if (key.isEmpty() || !dirty) {
            return;
        }
        dirty = false;
        StringBuilder out = new StringBuilder("# Uranium hunt log: " + key
                + "\n# date | x y z | score | what was there\n");
        for (String line : LOG) {
            out.append(line).append('\n');
        }
        HuntFiles.write(HuntFiles.file(minecraft, "uranium-hunt", key), out.toString(), now);
    }

    /** x and z from a log line, or null. */
    private static int[] spot(String line) {
        String[] parts = line.split("\\|");
        if (parts.length < 3) {
            return null;
        }
        String[] xyz = parts[1].trim().split(" ");
        try {
            return new int[] {Integer.parseInt(xyz[0]), Integer.parseInt(xyz[2]), score(parts[2]),
                    line.contains("| STASH") ? 1 : 0};
        } catch (RuntimeException bad) {
            return null;
        }
    }

    private static int score(String part) {
        String digits = part.replaceAll("[^0-9]", "");
        return digits.isEmpty() ? 0 : Integer.parseInt(digits);
    }

    /** For the atlas: every logged spot here as {x, z, score, stash 0/1}; read from the file with Base Finder off. */
    static List<int[]> spots(Minecraft minecraft) {
        String here = HuntFiles.key(minecraft);
        List<String> lines = here.equals(key) ? LOG
                : here.isEmpty() ? List.of() : HuntFiles.read(HuntFiles.file(minecraft, "uranium-hunt", here));
        List<int[]> out = new ArrayList<>();
        for (String line : lines) {
            if (line.startsWith("#")) {
                continue;
            }
            int[] spot = spot(line);
            if (spot != null) {
                out.add(spot);
            }
        }
        return out;
    }

    static void openLog(Minecraft minecraft) {
        if (key.isEmpty()) {
            SpearDash.setStatus("Base Finder: join a world first");
            return;
        }
        save(minecraft, true);
        java.nio.file.Path path = HuntFiles.file(minecraft, "uranium-hunt", key);
        if (!java.nio.file.Files.exists(path)) {
            SpearDash.setStatus("Base Finder: nothing logged here yet");
            return;
        }
        net.minecraft.util.Util.getPlatform().openPath(path);
    }

    static String label() {
        if (!enabled) {
            return "Hunt log";
        }
        int good = 0;
        for (Find find : FINDS.values()) {
            if (find.score() >= MIN_SCORE.low()) {
                good++;
            }
        }
        return "Hunt log (" + good + " near, " + stashes + " stashes, " + LOG.size() + " logged)";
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

    static boolean isAlerts() {
        return alerts;
    }

    static void setAlerts(boolean on) {
        alerts = on;
    }

    static void toggleAlerts() {
        alerts = !alerts;
    }

    static boolean isLabels() {
        return labels;
    }

    static void setLabels(boolean on) {
        labels = on;
    }

    static void toggleLabels() {
        labels = !labels;
    }

    static boolean isTunnels() {
        return tunnels;
    }

    static void setTunnels(boolean on) {
        tunnels = on;
    }

    static void toggleTunnels() {
        tunnels = !tunnels;
    }

    static void reset() {
        save(Minecraft.getInstance(), true);
        enabled = false;
        key = "";
        FINDS.clear();
        NATURAL_CHUNKS.clear();
    }
}
