package app;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.chunk.LevelChunk;
import net.minecraft.world.level.chunk.status.ChunkStatus;
import net.minecraft.world.level.material.Fluids;
import net.minecraft.world.phys.Vec3;

/**
 * Highway Helper, for the axis and diagonal highways:
 * - Lock: walking or flying along a highway, it keeps you in the lane you're in with small,
 *   smooth turns. Turning away 25+ degrees, strafing, sneaking or a menu lets go. A lag back
 *   pauses it for a second. Off on Hypixel.
 * - Gap ahead: holes 2+ deep and lava on or beside the road up to 64 blocks ahead, while you
 *   walk. Steps up or down by one are followed; land that isn't loaded is never called a gap.
 * - Side tunnels: openings off a tunnel highway (solid roof) that go back into the wall.
 * - Nether roof holes: the top bedrock layer is always solid, so a hole there was dug.
 */
final class HighwayHelper {
    private static final String[] LINE_NAMES = {"X axis", "Z axis", "diagonal", "diagonal"};
    private static final double S = Math.sqrt(0.5);
    // Direction along each line and the side normal: z=0, x=0, x=z, x=-z.
    private static final double[][] DIR = {{1, 0}, {0, 1}, {S, S}, {S, -S}};
    private static final double[][] NORMAL = {{0, 1}, {1, 0}, {S, -S}, {S, S}};
    private static final double LOCK_DISTANCE = 4;
    private static final double LOCK_ANGLE = 25;
    private static final int GAP_RANGE = 64;
    private static final int MAX_ROOF_DRAWN = 150;

    private static volatile boolean enabled;
    private static volatile boolean lock = true;
    private static volatile boolean gapWarn = true;
    private static volatile boolean branches = true;
    private static volatile boolean roofHoles = true;
    private static boolean registered;
    private static boolean broken;
    private static boolean drawFailed;
    // Render thread only.
    private static int line = -1;
    private static int sign;
    private static double lane;
    private static long pausedUntil;
    private static Vec3 lastPos;
    private static long gapPos = Long.MIN_VALUE;
    private static final Set<Long> WARNED = new HashSet<>();
    private static final Set<Long> BRANCHES = new HashSet<>();
    private static int tick;
    private static String roofKey = "";
    private static final Map<Long, long[]> ROOF = new HashMap<>();

    private HighwayHelper() {}

    static boolean wantsChunks() {
        return enabled && roofHoles;
    }

    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(HighwayHelper::render);
            } catch (RuntimeException | LinkageError error) {
                broken = true;
                UraniumLog.log("highway helper: could not hook world drawing (" + error + ")");
            }
        }
        String key = enabled ? HuntFiles.key(minecraft) : "";
        if (!key.equals(roofKey)) {
            roofKey = key;
            ROOF.clear();
            BRANCHES.clear();
        }
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.level == null) {
            unlock();
            return;
        }
        long now = System.currentTimeMillis();
        Vec3 pos = player.position();
        if (lastPos != null && pos.distanceToSqr(lastPos) > 9) {
            pausedUntil = now + 1000; // pulled back by the server, or a teleport: don't fight it
        }
        lastPos = pos;
        if (Mc.screen(minecraft) != null || player.isShiftKeyDown()
                || minecraft.options.keyLeft.isDown() || minecraft.options.keyRight.isDown() || now < pausedUntil) {
            unlock();
            return;
        }
        if (line < 0) {
            tryLock(player);
            if (line < 0) {
                return;
            }
        }
        double[] d = DIR[line];
        double[] n = NORMAL[line];
        double offset = pos.x * n[0] + pos.z * n[1];
        float lineYaw = yawOf(d[0] * sign, d[1] * sign);
        if (Math.abs(Mth.wrapDegrees(player.getYRot() - lineYaw)) > LOCK_ANGLE || Math.abs(offset - lane) > 6) {
            unlock();
            SpearDash.setStatus("Highway Lock: let go");
            return;
        }
        // Aim at a point 8 blocks ahead in your lane: drifting off it turns you gently back.
        // Lock off (or Hypixel): only the warnings run.
        boolean steer = lock && !HuntFiles.onHypixel(minecraft);
        double along = pos.x * d[0] + pos.z * d[1] + sign * 8;
        double tx = d[0] * along + n[0] * lane;
        double tz = d[1] * along + n[1] * lane;
        float want = yawOf(tx - pos.x, tz - pos.z);
        float diff = Mth.wrapDegrees(want - player.getYRot());
        if (steer && Math.abs(diff) > 0.3F) {
            player.setYRot(player.getYRot() + Mth.clamp(diff, -1.5F, 1.5F));
        }
        if (gapWarn && player.onGround()) {
            checkGap(minecraft, player, d);
        } else {
            gapPos = Long.MIN_VALUE;
        }
        if (branches && ++tick % 10 == 0) {
            checkBranches(minecraft, player, d, n);
        }
    }

    private static void tryLock(LocalPlayer player) {
        Vec3 motion = player.getDeltaMovement();
        if (motion.x * motion.x + motion.z * motion.z < 0.0025 && !player.isFallFlying()) {
            return; // standing still: nothing to lock
        }
        double yaw = Math.toRadians(player.getYRot());
        double hx = -Math.sin(yaw);
        double hz = Math.cos(yaw);
        double best = LOCK_DISTANCE;
        for (int i = 0; i < DIR.length; i++) {
            double offset = player.getX() * NORMAL[i][0] + player.getZ() * NORMAL[i][1];
            double dot = hx * DIR[i][0] + hz * DIR[i][1];
            double angle = Math.toDegrees(Math.acos(Math.min(1, Math.abs(dot))));
            if (Math.abs(offset) <= best && angle <= LOCK_ANGLE) {
                best = Math.abs(offset);
                line = i;
                sign = dot >= 0 ? 1 : -1;
                lane = offset;
            }
        }
        if (line >= 0) {
            WARNED.clear();
            SpearDash.setStatus((lock ? "Highway Lock: " : "On the highway: ") + LINE_NAMES[line]);
            UraniumLog.log(String.format(java.util.Locale.ROOT, "highway helper: locked on the %s, lane %.1f",
                    LINE_NAMES[line], lane));
        }
    }

    private static void unlock() {
        line = -1;
        gapPos = Long.MIN_VALUE;
    }

    private static float yawOf(double dx, double dz) {
        return (float) Math.toDegrees(Math.atan2(-dx, dz));
    }

    /** Walks the road ahead block by block, following steps; stops at land that isn't loaded. */
    private static void checkGap(Minecraft minecraft, LocalPlayer player, double[] d) {
        ClientLevel level = minecraft.level;
        int y = player.getBlockY();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        gapPos = Long.MIN_VALUE;
        for (int step = 2; step <= GAP_RANGE; step++) {
            int x = Mth.floor(player.getX() + d[0] * sign * step);
            int z = Mth.floor(player.getZ() + d[1] * sign * step);
            if (level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) == null) {
                return; // not loaded yet: never a false gap
            }
            BlockState feet = level.getBlockState(at.set(x, y, z));
            if (!feet.isAir() && feet.getFluidState().isEmpty()) {
                // A step up, if there's room; otherwise a wall, which isn't a gap.
                if (level.getBlockState(at.set(x, y + 1, z)).isAir() && level.getBlockState(at.set(x, y + 2, z)).isAir()) {
                    y++;
                    continue;
                }
                return;
            }
            boolean lava = feet.getFluidState().getType().isSame(Fluids.LAVA) || lavaBeside(level, at, x, y, z);
            BlockState floor = level.getBlockState(at.set(x, y - 1, z));
            if (!lava && floor.isAir()) {
                if (!level.getBlockState(at.set(x, y - 2, z)).isAir()) {
                    y--; // a step down
                    continue;
                }
            }
            boolean floorLava = !floor.getFluidState().isEmpty() && floor.getFluidState().getType().isSame(Fluids.LAVA);
            if (lava || floorLava || floor.isAir()) {
                gapPos = BlockPos.asLong(x, y - 1, z);
                if (WARNED.add(BlockPos.asLong(x >> 2, y, z >> 2))) {
                    String what = lava || floorLava ? "Lava" : "Gap";
                    SpearDash.setStatus(what + " ahead in " + step + " blocks");
                    HuntFiles.ping(minecraft, 0.6F);
                    UraniumLog.log("highway helper: " + what.toLowerCase(java.util.Locale.ROOT) + " at " + x + " "
                            + (y - 1) + " " + z);
                }
                return;
            }
        }
    }

    private static boolean lavaBeside(ClientLevel level, BlockPos.MutableBlockPos at, int x, int y, int z) {
        int[][] sides = {{1, 0}, {-1, 0}, {0, 1}, {0, -1}};
        for (int[] side : sides) {
            if (level.getBlockState(at.set(x + side[0], y, z + side[1])).getFluidState().getType().isSame(Fluids.LAVA)) {
                return true;
            }
        }
        return false;
    }

    /** In a tunnel highway: side openings that go 3+ blocks deeper than the usual wall. */
    private static void checkBranches(Minecraft minecraft, LocalPlayer player, double[] d, double[] n) {
        ClientLevel level = minecraft.level;
        int y = player.getBlockY();
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        if (level.getBlockState(at.set(player.getBlockX(), y + 2, player.getBlockZ())).isAir()) {
            return; // open sky: no walls to branch from
        }
        int steps = 32;
        int[][] walls = new int[2][steps];
        List<Integer> all = new ArrayList<>();
        for (int side = 0; side < 2; side++) {
            int s = side == 0 ? 1 : -1;
            for (int step = 0; step < steps; step++) {
                double cx = player.getX() + d[0] * sign * step;
                double cz = player.getZ() + d[1] * sign * step;
                int wall = -1;
                for (int m = 1; m <= 12; m++) {
                    int x = Mth.floor(cx + n[0] * s * m);
                    int z = Mth.floor(cz + n[1] * s * m);
                    if (level.getChunkSource().getChunk(x >> 4, z >> 4, ChunkStatus.FULL, false) == null) {
                        wall = -3; // not loaded: says nothing
                        break;
                    }
                    if (!level.getBlockState(at.set(x, y, z)).isAir() || !level.getBlockState(at.set(x, y + 1, z)).isAir()) {
                        wall = m;
                        break;
                    }
                    if (level.getBlockState(at.set(x, y + 2, z)).isAir()) {
                        wall = -2; // open above: not a tunnel here
                        break;
                    }
                }
                walls[side][step] = wall;
                if (wall > 0) {
                    all.add(wall);
                }
            }
        }
        if (all.size() < 10) {
            return;
        }
        all.sort(null);
        int usual = all.get(all.size() / 2);
        for (int side = 0; side < 2; side++) {
            int s = side == 0 ? 1 : -1;
            for (int step = 0; step < steps; step++) {
                int wall = walls[side][step];
                // -1: no wall in 12 blocks while the roof went on; or a wall 3+ deeper than usual.
                boolean open = wall == -1 || wall >= usual + 3;
                if (!open) {
                    continue;
                }
                int x = Mth.floor(player.getX() + d[0] * sign * step + n[0] * s * (usual + 1));
                int z = Mth.floor(player.getZ() + d[1] * sign * step + n[1] * s * (usual + 1));
                if (BRANCHES.add(BlockPos.asLong(x >> 2, y, z >> 2))) {
                    SpearDash.setStatus("Side tunnel at " + x + ", " + z);
                    HuntFiles.tell(minecraft, "Side tunnel off the highway at " + x + " " + y + " " + z);
                    UraniumLog.log("highway helper: side tunnel at " + x + " " + y + " " + z);
                }
            }
        }
    }

    /** From the chunk scanner, in the Nether: columns where the top bedrock layer is missing. */
    static void scan(Minecraft minecraft, ClientLevel level, LevelChunk chunk) {
        if (!roofHoles || !HuntFiles.dimension(roofKey).equals("the_nether")) {
            return;
        }
        int top = level.getMinY() + level.dimensionType().logicalHeight() - 1;
        if (top <= level.getMinY() || top >= level.getMaxY()) {
            return;
        }
        int baseX = chunk.getPos().x() << 4;
        int baseZ = chunk.getPos().z() << 4;
        BlockPos.MutableBlockPos at = new BlockPos.MutableBlockPos();
        long[] holes = new long[256];
        int count = 0;
        for (int z = 0; z < 16; z++) {
            for (int x = 0; x < 16; x++) {
                if (!chunk.getBlockState(at.set(baseX + x, top, baseZ + z)).is(Blocks.BEDROCK)) {
                    holes[count++] = BlockPos.asLong(baseX + x, top, baseZ + z);
                }
            }
        }
        long chunkKey = HuntFiles.chunkKey(chunk.getPos().x(), chunk.getPos().z());
        // A mostly open roof isn't digging; it's a server with a different Nether.
        if (count == 0 || count > 64) {
            ROOF.remove(chunkKey);
            return;
        }
        boolean fresh = !ROOF.containsKey(chunkKey);
        ROOF.put(chunkKey, java.util.Arrays.copyOf(holes, count));
        if (fresh) {
            BlockPos first = BlockPos.of(holes[0]);
            UraniumLog.log("highway helper: nether roof hole at " + first.getX() + " " + first.getZ()
                    + " (" + count + " blocks)");
        }
    }

    private static void render(LevelRenderContext context) {
        if (!enabled || broken || HudFilter.isHideAll() || (gapPos == Long.MIN_VALUE && ROOF.isEmpty())) {
            return;
        }
        try {
            draw(context);
        } catch (RuntimeException | LinkageError error) {
            if (!drawFailed) {
                drawFailed = true;
                UraniumLog.log("highway helper: drawing failed, skipped: " + error);
            }
        }
    }

    private static void draw(LevelRenderContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        Vec3 camera = minecraft.gameRenderer.getMainCamera().position();
        PoseStack pose = context.poseStack();
        RenderType type = RenderTypes.textBackgroundSeeThrough();
        VertexConsumer buffer = context.bufferSource().getBuffer(type);
        if (gapPos != Long.MIN_VALUE) {
            box(pose, buffer, camera, gapPos, 0xFF3030, 45);
        }
        List<Long> near = new ArrayList<>();
        for (Map.Entry<Long, long[]> entry : ROOF.entrySet()) {
            if (ChunkScanner.isLoaded(entry.getKey())) {
                for (long pos : entry.getValue()) {
                    near.add(pos);
                }
            }
        }
        if (near.size() > MAX_ROOF_DRAWN) {
            near.sort((a, b) -> Double.compare(BlockPos.of(a).distToCenterSqr(camera), BlockPos.of(b).distToCenterSqr(camera)));
            near = near.subList(0, MAX_ROOF_DRAWN);
        }
        for (long pos : near) {
            box(pose, buffer, camera, pos, 0xFF9A1F, 30);
        }
        context.bufferSource().endBatch(type);
    }

    private static void box(PoseStack pose, VertexConsumer buffer, Vec3 camera, long pos, int rgb, int fill) {
        BlockPos at = BlockPos.of(pos);
        float x = (float) (at.getX() - camera.x);
        float y = (float) (at.getY() - camera.y);
        float z = (float) (at.getZ() - camera.z);
        BlockSearch.sizedBox(pose.last(), buffer, x, y, z, x + 1, y + 1, z + 1, rgb, fill, true, 4);
    }

    static String label() {
        if (!enabled) {
            return "Highway";
        }
        return line >= 0 ? "Locked: " + LINE_NAMES[line] : "Not on a highway";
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

    static boolean isLock() {
        return lock;
    }

    static void setLock(boolean on) {
        lock = on;
    }

    static void toggleLock() {
        lock = !lock;
    }

    static boolean isGapWarn() {
        return gapWarn;
    }

    static void setGapWarn(boolean on) {
        gapWarn = on;
    }

    static void toggleGapWarn() {
        gapWarn = !gapWarn;
    }

    static boolean isBranches() {
        return branches;
    }

    static void setBranches(boolean on) {
        branches = on;
    }

    static void toggleBranches() {
        branches = !branches;
    }

    static boolean isRoofHoles() {
        return roofHoles;
    }

    static void setRoofHoles(boolean on) {
        roofHoles = on;
    }

    static void toggleRoofHoles() {
        roofHoles = !roofHoles;
    }

    static void reset() {
        enabled = false;
        unlock();
        ROOF.clear();
        BRANCHES.clear();
        roofKey = "";
    }
}
