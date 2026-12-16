package app;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import io.netty.channel.Channel;
import io.netty.channel.ChannelHandlerContext;
import io.netty.channel.ChannelInboundHandlerAdapter;
import io.netty.channel.ChannelPipeline;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.atomic.AtomicInteger;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.network.HandlerNames;
import net.minecraft.network.protocol.BundlePacket;
import net.minecraft.network.protocol.game.ClientboundBlockUpdatePacket;
import net.minecraft.network.protocol.game.ClientboundLevelChunkWithLightPacket;
import net.minecraft.network.protocol.game.ClientboundSectionBlocksUpdatePacket;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.LevelChunkSection;
import net.minecraft.world.level.material.FluidState;
import net.minecraft.world.phys.Vec3;

/**
 * Chunk Trails: which land someone loaded before you, and which is from older versions.
 * - Loaded before / new: in a chunk the server just made, water and lava start flowing right
 *   after it's sent (the server sends those flow updates); in land someone loaded before, the
 *   flow already happened, so the chunk arrives with flowing water in it. A chunk is only called
 *   new with that proof; with neither proof it stays unknown.
 * - Old version: blocks older versions never made (copper, tuff, dripstone, glow lichen...;
 *   in the Nether basalt, blackstone, ancient debris...). Only blocks touching air count, since
 *   anti-xray servers fake or hide buried ores. Only y 16 and up, since old land was extended
 *   downward with new terrain. The End isn't judged.
 * - A line of loaded-before chunks through new land is a trail: someone went that way. 5+ in
 *   a straight line is a strong trail. Follow turns you along the trail you're on.
 * Kept per server and dimension in config/uranium-trails, and shown on the atlas.
 */
final class ChunkTrails {
    private static final String[] SHOW = {"Trails", "Old version", "Both"};
    private static final long FLOW_WINDOW_MS = 3000;
    private static final int NO_PROOF_AFTER = 200;
    private static final long SAVE_MS = 60_000;
    private static final Set<Block> OVERWORLD_NEW = Set.of(Blocks.COPPER_ORE, Blocks.TUFF, Blocks.CALCITE, Blocks.AMETHYST_BLOCK, Blocks.BUDDING_AMETHYST,
            Blocks.DRIPSTONE_BLOCK, Blocks.POINTED_DRIPSTONE, Blocks.GLOW_LICHEN, Blocks.MOSS_BLOCK, Blocks.AZALEA,
            Blocks.FLOWERING_AZALEA);
    private static final Set<Block> NETHER_NEW = Set.of(Blocks.ANCIENT_DEBRIS, Blocks.BASALT, Blocks.BLACKSTONE,
            Blocks.SOUL_SOIL, Blocks.CRIMSON_NYLIUM, Blocks.WARPED_NYLIUM, Blocks.NETHER_GOLD_ORE);
    private static final Set<Block> GROUND = Set.of(Blocks.STONE, Blocks.DEEPSLATE, Blocks.NETHERRACK,
            Blocks.ANDESITE, Blocks.DIORITE, Blocks.GRANITE);
    private static final int[][] LINES = {{1, 0}, {0, 1}, {1, 1}, {1, -1}};

    private static volatile boolean enabled;
    private static volatile int show;
    private static volatile boolean showNew;
    private static volatile boolean follow;
    // The connection hook (network thread) only notes chunk arrivals and flow updates.
    private static final String NAME = "uranium-trails-" + ChunkTrails.class.getPackageName();
    private static final Map<Long, Long> ARRIVED = new ConcurrentHashMap<>();
    private static final ConcurrentLinkedQueue<Long> FLOWED = new ConcurrentLinkedQueue<>();
    private static final AtomicInteger ARRIVALS = new AtomicInteger();
    private static volatile boolean hookOn;
    // Render thread only.
    private static Channel hookedChannel;
    private static boolean registered;
    private static boolean broken;
    private static boolean drawFailed;
    private static String key = "";
    private static final Set<Long> LOADED_BEFORE = new HashSet<>();
    private static final Set<Long> NEW = new HashSet<>();
    private static final Set<Long> OLD_VERSION = new HashSet<>();
    private static boolean dirty;
    private static long nextSaveMs;
    private static long nextTrimMs;
    private static float lastSetYaw = Float.NaN;
    private static long followPausedUntil;
    private static String followState = "";

    private ChunkTrails() {}

    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(ChunkTrails::render);
            } catch (RuntimeException | LinkageError error) {
                broken = true;
                UraniumLog.log("chunk trails: could not hook world drawing (" + error + ")");
            }
        }
        hookOn = enabled;
        if (enabled) {
            hook(minecraft);
        }
        String now = enabled ? HuntFiles.key(minecraft) : "";
        if (!now.equals(key)) {
            save(minecraft, true);
            key = now;
            load(minecraft);
            ARRIVALS.set(0);
        }
        if (key.isEmpty()) {
            FLOWED.clear();
            return;
        }
        long ms = System.currentTimeMillis();
        for (Long chunk; (chunk = FLOWED.poll()) != null; ) {
            if (!LOADED_BEFORE.contains(chunk) && NEW.add(chunk)) {
                dirty = true;
            }
        }
        if (ms >= nextTrimMs) {
            nextTrimMs = ms + 5000;
            ARRIVED.values().removeIf(at -> ms - at > FLOW_WINDOW_MS * 3);
            NEW.removeIf(chunk -> !ChunkScanner.isLoaded(chunk));
        }
        if (dirty && ms >= nextSaveMs) {
            nextSaveMs = ms + SAVE_MS;
            save(minecraft, false);
        }
        steer(minecraft);
    }

    /** Hooks incoming packets on the current connection once (removed on unload). */
    private static void hook(Minecraft minecraft) {
        ClientPacketListener listener = minecraft.getConnection();
        Channel channel = listener == null ? null : AttackHook.channelOf(listener.getConnection());
        if (channel == hookedChannel) {
            return;
        }
        hookedChannel = channel;
        if (channel == null) {
            return;
        }
        try {
            ChannelPipeline pipeline = channel.pipeline();
            if (pipeline.get(NAME) == null) {
                if (pipeline.get(HandlerNames.PACKET_HANDLER) != null) {
                    pipeline.addBefore(HandlerNames.PACKET_HANDLER, NAME, new Watcher());
                } else {
                    pipeline.addLast(NAME, new Watcher());
                }
            }
        } catch (RuntimeException exception) {
            UraniumLog.log("chunk trails: could not watch the connection (" + exception + ")");
        }
    }

    /** On the network thread: notes when chunks arrive and which get flow updates soon after. */
    private static final class Watcher extends ChannelInboundHandlerAdapter {
        @Override
        public void channelRead(ChannelHandlerContext context, Object message) throws Exception {
            if (hookOn) {
                try {
                    see(message);
                } catch (RuntimeException ignored) {
                    // Never let a look at a packet break the connection.
                }
            }
            super.channelRead(context, message);
        }

        private void see(Object message) {
            if (message instanceof BundlePacket<?> bundle) {
                for (Object inner : bundle.subPackets()) {
                    see(inner);
                }
            } else if (message instanceof ClientboundLevelChunkWithLightPacket chunk) {
                ARRIVED.put(HuntFiles.chunkKey(chunk.getX(), chunk.getZ()), System.currentTimeMillis());
                ARRIVALS.incrementAndGet();
            } else if (message instanceof ClientboundBlockUpdatePacket update) {
                flowed(update.getPos(), update.getBlockState());
            } else if (message instanceof ClientboundSectionBlocksUpdatePacket section) {
                section.runUpdates(ChunkTrails::flowed);
            }
        }
    }

    private static void flowed(BlockPos pos, BlockState state) {
        FluidState fluid = state.getFluidState();
        if (fluid.isEmpty() || fluid.isSource()) {
            return;
        }
        long chunk = HuntFiles.chunkKey(pos.getX() >> 4, pos.getZ() >> 4);
        Long at = ARRIVED.get(chunk);
        if (at != null && System.currentTimeMillis() - at <= FLOW_WINDOW_MS) {
            FLOWED.add(chunk);
        }
    }

    /** From the chunk scanner: loaded before (flowing liquid already in it) and old version. */
    static void scan(Minecraft minecraft, ClientLevel level, LevelChunk chunk) {
        if (key.isEmpty()) {
            return;
        }
        long chunkKey = HuntFiles.chunkKey(chunk.getPos().x(), chunk.getPos().z());
        String dimension = HuntFiles.dimension(key);
        LevelChunkSection[] sections = chunk.getSections();
        if (!NEW.contains(chunkKey)) {
            for (LevelChunkSection section : sections) {
                if (section != null && !section.hasOnlyAir() && section.maybeHas(ChunkTrails::flowing)
                        && hasFlowing(section)) {
                    if (LOADED_BEFORE.add(chunkKey)) {
                        dirty = true;
                    }
                    break;
                }
            }
        }
        if (dimension.equals("the_end")) {
            return;
        }
        Set<Block> markers = dimension.equals("the_nether") ? NETHER_NEW : OVERWORLD_NEW;
        int minSection = level.getMinSectionY();
        boolean ground = false;
        for (int s = 0; s < sections.length; s++) {
            int sectionY = (minSection + s) << 4;
            LevelChunkSection section = sections[s];
            // From y 16: when worlds got taller, old land got new terrain below it and its
            // bedrock floor turned to deepslate, so the bottom says nothing about its age.
            if (sectionY < 16 || sectionY > 128 || section == null || section.hasOnlyAir()) {
                continue;
            }
            if (!ground && section.maybeHas(state -> GROUND.contains(state.getBlock()))) {
                ground = true;
            }
            if (section.maybeHas(state -> markers.contains(state.getBlock()))
                    && exposedMarker(level, chunk, section, sectionY, markers)) {
                // Newer-version land: not old.
                if (OLD_VERSION.remove(chunkKey)) {
                    dirty = true;
                }
                return;
            }
        }
        // No newer blocks anywhere in real ground: old land. Ocean, sky and void stay unknown.
        if (ground && OLD_VERSION.add(chunkKey)) {
            dirty = true;
        }
    }

    private static boolean flowing(BlockState state) {
        FluidState fluid = state.getFluidState();
        return !fluid.isEmpty() && !fluid.isSource();
    }

    private static boolean hasFlowing(LevelChunkSection section) {
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (flowing(section.getBlockState(x, y, z))) {
                        return true;
                    }
                }
            }
        }
        return false;
    }

    /** A newer-version block with air next to it (anti-xray leaves exposed blocks alone). */
    private static boolean exposedMarker(ClientLevel level, LevelChunk chunk, LevelChunkSection section, int sectionY,
            Set<Block> markers) {
        int baseX = chunk.getPos().x() << 4;
        int baseZ = chunk.getPos().z() << 4;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        for (int y = 0; y < 16; y++) {
            for (int z = 0; z < 16; z++) {
                for (int x = 0; x < 16; x++) {
                    if (!markers.contains(section.getBlockState(x, y, z).getBlock())) {
                        continue;
                    }
                    for (Direction side : Direction.values()) {
                        at.set(baseX + x + side.getStepX(), sectionY + y + side.getStepY(), baseZ + z + side.getStepZ());
                        if (level.getBlockState(at).isAir()) {
                            return true;
                        }
                    }
                }
            }
        }
        return false;
    }

    /** How many loaded-before chunks line up through this one, the longest way. */
    static int strength(long chunk) {
        if (!LOADED_BEFORE.contains(chunk)) {
            return 0;
        }
        int x = HuntFiles.chunkX(chunk);
        int z = HuntFiles.chunkZ(chunk);
        int best = 1;
        for (int[] line : LINES) {
            int count = 1;
            for (int sign = -1; sign <= 1; sign += 2) {
                for (int step = 1; step < 32; step++) {
                    if (!LOADED_BEFORE.contains(HuntFiles.chunkKey(x + line[0] * step * sign, z + line[1] * step * sign))) {
                        break;
                    }
                    count++;
                }
            }
            best = Math.max(best, count);
        }
        return best;
    }

    /** A blob, not a line: most neighbours are loaded too (an old town, a base area). */
    private static boolean area(long chunk) {
        int x = HuntFiles.chunkX(chunk);
        int z = HuntFiles.chunkZ(chunk);
        int around = 0;
        for (int dx = -1; dx <= 1; dx++) {
            for (int dz = -1; dz <= 1; dz++) {
                if ((dx != 0 || dz != 0) && LOADED_BEFORE.contains(HuntFiles.chunkKey(x + dx, z + dz))) {
                    around++;
                }
            }
        }
        return around >= 6;
    }

    /** Follow: turns you along the trail ahead, gently; lets go when you turn away yourself. */
    private static void steer(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!follow || player == null || LOADED_BEFORE.isEmpty()) {
            lastSetYaw = Float.NaN;
            return;
        }
        long now = System.currentTimeMillis();
        if (HuntFiles.onHypixel(minecraft) || Mc.screen(minecraft) != null || player.isShiftKeyDown()
                || now < followPausedUntil) {
            lastSetYaw = Float.NaN;
            return;
        }
        float yaw = player.getYRot();
        if (!Float.isNaN(lastSetYaw) && Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - lastSetYaw)) > 30) {
            followPausedUntil = now + 3000; // you turned away yourself
            lastSetYaw = Float.NaN;
            state("Follow: paused, you turned");
            return;
        }
        int px = player.chunkPosition().x();
        int pz = player.chunkPosition().z();
        double bestScore = -1;
        double bestYaw = 0;
        double secondYaw = Double.NaN;
        for (int dx = -4; dx <= 4; dx++) {
            for (int dz = -4; dz <= 4; dz++) {
                int ring = Math.max(Math.abs(dx), Math.abs(dz));
                if (ring < 2) {
                    continue;
                }
                long chunk = HuntFiles.chunkKey(px + dx, pz + dz);
                if (!LOADED_BEFORE.contains(chunk) || !ChunkScanner.isLoaded(chunk)) {
                    continue;
                }
                double tx = ((px + dx) << 4) + 8 - player.getX();
                double tz = ((pz + dz) << 4) + 8 - player.getZ();
                double targetYaw = Math.toDegrees(Math.atan2(-tx, tz));
                double off = Math.abs(net.minecraft.util.Mth.wrapDegrees(targetYaw - yaw));
                if (off > 60) {
                    continue;
                }
                double score = strength(chunk) * 2 + ring - off / 15;
                if (score > bestScore) {
                    if (bestScore >= 0 && Math.abs(net.minecraft.util.Mth.wrapDegrees(targetYaw - bestYaw)) > 30) {
                        secondYaw = bestYaw;
                    }
                    bestScore = score;
                    bestYaw = targetYaw;
                }
            }
        }
        if (bestScore < 0) {
            lastSetYaw = Float.NaN;
            state("Follow: trail ended here");
            return;
        }
        state(Double.isNaN(secondYaw) ? "Follow: on the trail" : "Follow: fork, taking the straighter way");
        float step = (float) net.minecraft.util.Mth.clamp(net.minecraft.util.Mth.wrapDegrees(bestYaw - yaw), -3, 3);
        player.setYRot(yaw + step);
        lastSetYaw = yaw + step;
    }

    private static void state(String text) {
        if (!text.equals(followState)) {
            followState = text;
            SpearDash.setStatus(text);
        }
    }

    private static void render(LevelRenderContext context) {
        if (!enabled || broken || key.isEmpty() || HudFilter.isHideAll()) {
            return;
        }
        try {
            draw(context);
        } catch (RuntimeException | LinkageError error) {
            if (!drawFailed) {
                drawFailed = true;
                UraniumLog.log("chunk trails: drawing failed, skipped: " + error);
            }
        }
    }

    /** A thin plate on each chunk, at a little under your feet. */
    private static void draw(LevelRenderContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        Vec3 camera = minecraft.gameRenderer.getMainCamera().position();
        float y = (float) (Math.floor(player.getY()) - 1.95 - camera.y);
        int radius = minecraft.options.getEffectiveRenderDistance();
        int px = player.chunkPosition().x();
        int pz = player.chunkPosition().z();
        PoseStack pose = context.poseStack();
        RenderType type = RenderTypes.textBackgroundSeeThrough();
        VertexConsumer buffer = context.bufferSource().getBuffer(type);
        boolean trails = show != 1;
        boolean old = show != 0;
        for (int dx = -radius; dx <= radius; dx++) {
            for (int dz = -radius; dz <= radius; dz++) {
                long chunk = HuntFiles.chunkKey(px + dx, pz + dz);
                int rgb;
                int fill;
                if (trails && LOADED_BEFORE.contains(chunk)) {
                    boolean strong = strength(chunk) >= 5 && !area(chunk);
                    rgb = strong ? 0x3DFF6E : 0x2BB24C;
                    fill = strong ? 35 : 18;
                } else if (old && OLD_VERSION.contains(chunk)) {
                    rgb = 0xFFC93D;
                    fill = 18;
                } else if (trails && showNew && NEW.contains(chunk)) {
                    rgb = 0xFF4040;
                    fill = 8;
                } else {
                    continue;
                }
                float x = (float) (((px + dx) << 4) - camera.x);
                float z = (float) (((pz + dz) << 4) - camera.z);
                BlockSearch.sizedBox(pose.last(), buffer, x + 0.5F, y, z + 0.5F, x + 15.5F, y + 0.05F, z + 15.5F,
                        rgb, fill, false, 2);
            }
        }
        context.bufferSource().endBatch(type);
    }

    private static void load(Minecraft minecraft) {
        LOADED_BEFORE.clear();
        NEW.clear();
        OLD_VERSION.clear();
        dirty = false;
        if (key.isEmpty()) {
            return;
        }
        for (String line : HuntFiles.read(HuntFiles.file(minecraft, "uranium-trails", key))) {
            String[] p = line.split(" ");
            if (p.length < 3) {
                continue;
            }
            try {
                long chunk = HuntFiles.chunkKey(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                if (p[0].equals("L")) {
                    LOADED_BEFORE.add(chunk);
                } else if (p[0].equals("V")) {
                    OLD_VERSION.add(chunk);
                }
            } catch (NumberFormatException ignored) {
                // a hand-edited line
            }
        }
    }

    private static void save(Minecraft minecraft, boolean now) {
        if (key.isEmpty() || !dirty) {
            return;
        }
        dirty = false;
        StringBuilder out = new StringBuilder("# Uranium chunk trails: " + key
                + "\n# L x z = loaded before you (trail), V x z = older-version land\n");
        for (long chunk : LOADED_BEFORE) {
            out.append("L ").append(HuntFiles.chunkX(chunk)).append(' ').append(HuntFiles.chunkZ(chunk)).append('\n');
        }
        for (long chunk : OLD_VERSION) {
            out.append("V ").append(HuntFiles.chunkX(chunk)).append(' ').append(HuntFiles.chunkZ(chunk)).append('\n');
        }
        HuntFiles.write(HuntFiles.file(minecraft, "uranium-trails", key), out.toString(), now);
    }

    /**
     * For the atlas, a copy: [0] loaded before, [1] old version. Read from the file with Chunk
     * Trails off. Render thread only.
     */
    @SuppressWarnings("unchecked")
    static Set<Long>[] forAtlas(Minecraft minecraft) {
        String here = HuntFiles.key(minecraft);
        Set<Long> loaded = new HashSet<>();
        Set<Long> old = new HashSet<>();
        if (here.equals(key)) {
            loaded.addAll(LOADED_BEFORE);
            old.addAll(OLD_VERSION);
        } else if (!here.isEmpty()) {
            for (String line : HuntFiles.read(HuntFiles.file(minecraft, "uranium-trails", here))) {
                String[] p = line.split(" ");
                if (p.length < 3) {
                    continue;
                }
                try {
                    long chunk = HuntFiles.chunkKey(Integer.parseInt(p[1]), Integer.parseInt(p[2]));
                    (p[0].equals("L") ? loaded : p[0].equals("V") ? old : new HashSet<Long>()).add(chunk);
                } catch (NumberFormatException ignored) {
                    // a hand-edited line
                }
            }
        }
        return new Set[] {loaded, old};
    }

    static String label() {
        if (!enabled || key.isEmpty()) {
            return "Trails";
        }
        String proof = ARRIVALS.get() >= NO_PROOF_AFTER && NEW.isEmpty() && !LOADED_BEFORE.isEmpty()
                ? "  (no new-chunk proof from this server)" : "";
        return LOADED_BEFORE.size() + " loaded before, " + OLD_VERSION.size() + " old" + proof;
    }

    static String showLabel() {
        return SHOW[show];
    }

    static void cycleShow() {
        show = (show + 1) % SHOW.length;
    }

    static void setShow(String label) {
        for (int i = 0; i < SHOW.length; i++) {
            if (SHOW[i].equals(label)) {
                show = i;
            }
        }
    }

    static boolean isShowNew() {
        return showNew;
    }

    static void setShowNew(boolean on) {
        showNew = on;
    }

    static void toggleShowNew() {
        showNew = !showNew;
    }

    static boolean isFollow() {
        return follow;
    }

    static void setFollow(boolean on) {
        follow = on;
    }

    static void toggleFollow() {
        follow = !follow;
        followPausedUntil = 0;
        followState = "";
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
        hookOn = false;
        follow = false;
        key = "";
        Channel channel = hookedChannel;
        hookedChannel = null;
        if (channel != null) {
            try {
                if (channel.pipeline().get(NAME) != null) {
                    channel.pipeline().remove(NAME);
                }
            } catch (RuntimeException ignored) {
                // gone with the connection
            }
        }
        ARRIVED.clear();
        FLOWED.clear();
    }
}
