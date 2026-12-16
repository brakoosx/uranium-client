package app;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.BlockTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Route Recorder (own worlds only: singleplayer, or a server on your own PC or home network).
 * Record what you do on a farm or in a mine (walking, jumping, sneaking, sprinting, holding
 * or clicking left and right, switching slots, and your view, smoothed) into one of four
 * routes, then play it back on a loop.
 *
 * At the end of each lap it looks around and picks what to play next:
 * - Farming: what share of the farmland near you has fully grown crops on it. Below the
 *   "Switch below" share, it moves on to the next recorded route (another field), so it
 *   doesn't walk an empty field again. Above it, the same route again.
 * - Mining: how many ores you can actually see from where you stand (in line of sight,
 *   nothing through walls). None left: the next route.
 * - With "Storage route" on, a full inventory plays route 4 first (record it walking to your
 *   chest and putting things away), then goes back.
 *
 * It stops by itself (and says why) if you touch a movement key or the mouse, open a menu,
 * take damage, get low on health, another player comes near, you drift more than two
 * blocks off the recorded path, or you leave your own world. A route only starts where it
 * was recorded (within 1.5 blocks of its start).
 *
 * Routes are saved in config/uranium-routes/route-1.txt and so on.
 */
final class RouteRecorder {
    static final int ROUTES = 4;
    private static final String[] MODES = {"Off", "Farming", "Mining"};
    static final Num SWITCH_BELOW = Num.percent(30);
    private static final double START_RADIUS = 1.5;
    private static final double OFF_PATH = 2.0;
    private static final int LOOK_RANGE = 6;
    // Keys, in the order of their bits.
    private static final int W = 1, A = 2, S = 4, D = 8, JUMP = 16, SNEAK = 32, SPRINT = 64, ATTACK = 128,
            USE = 256;

    /** One game tick of a route: where you stood, where you looked, your slot and keys. */
    record Step(double x, double y, double z, float yaw, float pitch, int slot, int keys) {}

    private static volatile boolean enabled;
    private static volatile int mode = 1;
    private static volatile int recordInto = 1;
    private static volatile boolean storageRoute;
    // Render thread only.
    private static List<Step> recording;
    private static List<Step> playing;
    private static int playingRoute;
    private static int returnRoute;
    private static int index;
    private static int lastTick = Integer.MIN_VALUE;
    private static float setYaw;
    private static float setPitch;
    private static float lastHealth;
    private static int laps;
    private static int emptyLaps;
    private static int itemsAtStart;
    private static boolean waiting;
    private static long nextCheckMs;
    private static int startIndex;
    private static String status = "";

    private RouteRecorder() {}

    /** Every frame. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled) {
            return;
        }
        if (player == null || minecraft.level == null) {
            if (playing != null) {
                stop(minecraft, "left the world");
            }
            recording = null;
            return;
        }
        if (recording != null) {
            recordFrame(minecraft, player);
        } else if (playing != null) {
            playFrame(minecraft, player);
        }
    }

    // ---- recording ----

    static void toggleRecording(Minecraft minecraft) {
        if (recording != null) {
            saveRecording(minecraft);
            return;
        }
        if (playing != null) {
            stop(minecraft, "you started recording");
        }
        if (!ownWorld(minecraft)) {
            say("Route Recorder only works in your own world or a server on your own PC/network");
            return;
        }
        recording = new ArrayList<>();
        lastTick = Integer.MIN_VALUE;
        say("Recording route " + recordInto + "... press Record again to save it");
    }

    private static void recordFrame(Minecraft minecraft, LocalPlayer player) {
        if (player.tickCount == lastTick) {
            return;
        }
        lastTick = player.tickCount;
        var o = minecraft.options;
        int keys = (o.keyUp.isDown() ? W : 0) | (o.keyLeft.isDown() ? A : 0) | (o.keyDown.isDown() ? S : 0)
                | (o.keyRight.isDown() ? D : 0) | (o.keyJump.isDown() ? JUMP : 0) | (o.keyShift.isDown() ? SNEAK : 0)
                | (o.keySprint.isDown() ? SPRINT : 0) | (o.keyAttack.isDown() ? ATTACK : 0)
                | (o.keyUse.isDown() ? USE : 0);
        recording.add(new Step(player.getX(), player.getY(), player.getZ(), player.getYRot(), player.getXRot(),
                player.getInventory().getSelectedSlot(), keys));
        if (recording.size() % 200 == 0) {
            status = "Recording route " + recordInto + ": " + recording.size() / 20 + " s";
            SpearDash.setStatus(status);
        }
    }

    private static void saveRecording(Minecraft minecraft) {
        List<Step> steps = smooth(recording);
        recording = null;
        if (steps.size() < 20) {
            say("Too short to save (under a second)");
            return;
        }
        Path file = file(minecraft, recordInto);
        try {
            Files.createDirectories(file.getParent());
            try (BufferedWriter out = Files.newBufferedWriter(file)) {
                out.write("# uranium route, one line per game tick: x y z yaw pitch slot keys\n");
                out.write("# world " + worldName(minecraft) + "\n");
                for (Step s : steps) {
                    out.write(String.format(Locale.ROOT, "%.3f %.3f %.3f %.2f %.2f %d %d%n", s.x(), s.y(), s.z(),
                            s.yaw(), s.pitch(), s.slot(), s.keys()));
                }
            }
            say("Saved route " + recordInto + ": " + steps.size() / 20 + " s");
            UraniumLog.log("route recorder: saved route " + recordInto + ", " + steps.size() + " ticks");
        } catch (IOException exception) {
            say("Couldn't save the route: " + exception.getMessage());
        }
    }

    /** Takes the small shakes out of your view: each tick averaged with its neighbours. */
    static List<Step> smooth(List<Step> raw) {
        List<Step> out = new ArrayList<>(raw.size());
        for (int i = 0; i < raw.size(); i++) {
            Step here = raw.get(i);
            double yaw = 0;
            double pitch = 0;
            double weight = 0;
            for (int j = Math.max(0, i - 2); j <= Math.min(raw.size() - 1, i + 2); j++) {
                double w = 3 - Math.abs(j - i);
                yaw += w * Mth.wrapDegrees(raw.get(j).yaw() - here.yaw());
                pitch += w * raw.get(j).pitch();
                weight += w;
            }
            out.add(new Step(here.x(), here.y(), here.z(), (float) (here.yaw() + yaw / weight),
                    (float) (pitch / weight), here.slot(), here.keys()));
        }
        return out;
    }

    // ---- playing ----

    static void togglePlaying(Minecraft minecraft) {
        if (playing != null) {
            stop(minecraft, "you stopped it");
            return;
        }
        if (recording != null) {
            saveRecording(minecraft);
        }
        if (!ownWorld(minecraft)) {
            say("Route Recorder only works in your own world or a server on your own PC/network");
            return;
        }
        laps = 0;
        emptyLaps = 0;
        int nearest = nearestStart(minecraft);
        if (nearest >= 0) {
            start(minecraft, nearest);
            return;
        }
        // Not at a start: pick the route back up at its closest point to you.
        int bestRoute = -1;
        int bestIndex = 0;
        double bestDistance = START_RADIUS;
        for (int route = 1; route <= ROUTES; route++) {
            List<Step> steps = load(minecraft, route);
            for (int i = 0; i < steps.size(); i++) {
                Step s = steps.get(i);
                double d = minecraft.player.position().distanceTo(new Vec3(s.x(), s.y(), s.z()));
                if (d < bestDistance) {
                    bestDistance = d;
                    bestRoute = route;
                    bestIndex = i;
                }
            }
        }
        if (bestRoute < 0) {
            say("Stand on a recorded route (within 1.5 blocks) to play it");
            return;
        }
        startIndex = bestIndex;
        start(minecraft, bestRoute);
        say("Picked route " + bestRoute + " up " + bestIndex / 20 + " s in");
    }

    private static boolean start(Minecraft minecraft, int route) {
        List<Step> steps = load(minecraft, route);
        LocalPlayer player = minecraft.player;
        if (steps.isEmpty() || player == null) {
            return false;
        }
        int from = Math.min(startIndex, steps.size() - 1);
        startIndex = 0;
        Step first = steps.get(from);
        if (player.position().distanceTo(new Vec3(first.x(), first.y(), first.z())) > START_RADIUS) {
            return false;
        }
        playing = steps;
        playingRoute = route;
        index = from;
        waiting = false;
        itemsAtStart = itemCount(player);
        lastTick = player.tickCount;
        setYaw = player.getYRot();
        setPitch = player.getXRot();
        lastHealth = player.getHealth();
        status = "Playing route " + route;
        SpearDash.setStatus(status);
        UraniumLog.log("route recorder: playing route " + route + " (lap " + (laps + 1) + ")");
        return true;
    }

    private static void playFrame(Minecraft minecraft, LocalPlayer player) {
        String why = !ownWorld(minecraft) ? "not your own world"
                : Mc.screen(minecraft) != null ? "a menu opened"
                : player.getHealth() < lastHealth ? "you took damage"
                : player.getHealth() < 8 ? "low health"
                : playerNear(minecraft, player) ? "another player came near"
                : Math.abs(Mth.wrapDegrees(player.getYRot() - setYaw)) > 1.5
                        || Math.abs(player.getXRot() - setPitch) > 1.5 ? "you moved the mouse"
                : hostileNear(minecraft, player) ? "a hostile mob came near"
                : badEffect(player) != null ? "you got " + badEffect(player)
                : toolAlmostBroken(player) ? "your tool is about to break"
                : player.getFoodData().getFoodLevel() < 6 ? "you're hungry"
                : null;
        if (why != null) {
            stop(minecraft, why);
            return;
        }
        lastHealth = player.getHealth();
        if (waiting) {
            long now = System.nanoTime() / 1_000_000;
            if (now >= nextCheckMs) {
                nextCheckMs = now + 5000;
                double share = ripeShare(minecraft, player);
                if (share < 0 || share * 100 >= Math.min(100, SWITCH_BELOW.low() + 10)) {
                    UraniumLog.log("route recorder: crops grew back, going again");
                    if (!start(minecraft, playingRoute)) {
                        stop(minecraft, "couldn't start route " + playingRoute + " again");
                    }
                }
            }
            setYaw = player.getYRot();
            setPitch = player.getXRot();
            return;
        }
        if (player.tickCount != lastTick) {
            lastTick = player.tickCount;
            index++;
            if (index >= playing.size()) {
                lapDone(minecraft, player);
                return;
            }
            Step step = playing.get(index);
            if (player.position().distanceTo(new Vec3(step.x(), step.y(), step.z())) > OFF_PATH) {
                stop(minecraft, "drifted off the route");
                return;
            }
            String hazard = hazardAhead(minecraft);
            if (hazard != null) {
                stop(minecraft, hazard + " ahead on the route");
                return;
            }
            Step before = playing.get(index - 1);
            applyKeys(minecraft, step.keys(), before.keys());
            if (player.getInventory().getSelectedSlot() != step.slot()) {
                player.getInventory().setSelectedSlot(step.slot());
                SpearDash.sendSelectedSlot(minecraft, false);
            }
        }
        // The view glides between this tick's look and the next one, every frame.
        Step from = playing.get(Math.min(index, playing.size() - 1));
        Step to = playing.get(Math.min(index + 1, playing.size() - 1));
        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        float yaw = from.yaw() + Mth.wrapDegrees(to.yaw() - from.yaw()) * partial;
        float pitch = Mth.lerp(partial, from.pitch(), to.pitch());
        // Keep the yaw near what the game has, so it never spins a full turn to get there.
        yaw = player.getYRot() + Mth.wrapDegrees(yaw - player.getYRot());
        player.setYRot(yaw);
        player.setXRot(Mth.clamp(pitch, -90, 90));
        setYaw = player.getYRot();
        setPitch = player.getXRot();
    }

    /** A movement key you press yourself stops it (from the key listener). */
    static void onKey(Minecraft minecraft, int key) {
        if (playing == null) {
            return;
        }
        var o = minecraft.options;
        for (KeyMapping mapping : new KeyMapping[] {o.keyUp, o.keyLeft, o.keyDown, o.keyRight, o.keyJump}) {
            if (com.mojang.blaze3d.platform.InputConstants.getKey(mapping.saveString()).getValue() == key) {
                stop(minecraft, "you pressed a movement key");
                return;
            }
        }
    }

    private static void applyKeys(Minecraft minecraft, int keys, int before) {
        var o = minecraft.options;
        o.keyUp.setDown((keys & W) != 0);
        o.keyLeft.setDown((keys & A) != 0);
        o.keyDown.setDown((keys & S) != 0);
        o.keyRight.setDown((keys & D) != 0);
        o.keyJump.setDown((keys & JUMP) != 0);
        o.keyShift.setDown((keys & SNEAK) != 0);
        o.keySprint.setDown((keys & SPRINT) != 0);
        o.keyAttack.setDown((keys & ATTACK) != 0);
        o.keyUse.setDown((keys & USE) != 0);
        // A press that starts this tick is a click too (breaking, placing, using).
        if ((keys & ATTACK) != 0 && (before & ATTACK) == 0) {
            KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.getKey(o.keyAttack.saveString()));
        }
        if ((keys & USE) != 0 && (before & USE) == 0) {
            KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.getKey(o.keyUse.saveString()));
        }
    }

    private static void releaseKeys(Minecraft minecraft) {
        applyKeys(minecraft, 0, 0);
    }

    /** End of a lap: look around and pick the next route. */
    private static void lapDone(Minecraft minecraft, LocalPlayer player) {
        laps++;
        releaseKeys(minecraft);
        int items = itemCount(player);
        emptyLaps = items == itemsAtStart ? emptyLaps + 1 : 0;
        if (emptyLaps >= 3) {
            stop(minecraft, "three laps in a row got nothing");
            return;
        }
        int from = playingRoute;
        int next = from;
        String why = "again";
        if (storageRoute && from != ROUTES && inventoryFull(player)) {
            returnRoute = from;
            next = ROUTES;
            why = "inventory full: storage route";
        } else if (from == ROUTES && storageRoute && returnRoute > 0) {
            next = returnRoute;
            why = "back from storage";
        } else if (mode == 1) {
            double share = ripeShare(minecraft, player);
            if (share >= 0 && share * 100 < SWITCH_BELOW.low()) {
                next = nextRoute(minecraft, from);
                why = String.format(Locale.ROOT, "only %.0f%% grown here", share * 100);
                if (next == from) {
                    // No other field: wait here for it to grow instead of walking an empty one.
                    waiting = true;
                    nextCheckMs = System.nanoTime() / 1_000_000 + 5000;
                    emptyLaps = 0;
                    say(String.format(Locale.ROOT, "Waiting for crops to grow (%.0f%% now)", share * 100));
                    UraniumLog.log("route recorder: lap " + laps + " done, waiting for growth (" + why + ")");
                    return;
                }
            }
        } else if (mode == 2) {
            int ores = visibleOres(minecraft, player);
            if (ores == 0) {
                next = nextRoute(minecraft, from);
                why = "no ore in sight";
            }
        }
        UraniumLog.log("route recorder: lap " + laps + " of route " + from + " done, next route " + next + " (" + why
                + ")");
        if (!start(minecraft, next)) {
            stop(minecraft, "route " + next + " doesn't start where route " + from + " ends");
        }
    }

    private static int itemCount(LocalPlayer player) {
        int count = 0;
        for (int slot = 0; slot < 36; slot++) {
            count += player.getInventory().getItem(slot).getCount();
        }
        return count;
    }

    private static boolean hostileNear(Minecraft minecraft, LocalPlayer player) {
        for (var entity : minecraft.level.entitiesForRendering()) {
            if (entity instanceof net.minecraft.world.entity.monster.Enemy && entity.isAlive()
                    && entity.distanceTo(player) < 6) {
                return true;
            }
        }
        return false;
    }

    private static String badEffect(LocalPlayer player) {
        for (var effect : player.getActiveEffects()) {
            var type = effect.getEffect();
            if (type.equals(net.minecraft.world.effect.MobEffects.SLOWNESS)
                    || type.equals(net.minecraft.world.effect.MobEffects.NAUSEA)
                    || type.equals(net.minecraft.world.effect.MobEffects.BLINDNESS)
                    || type.equals(net.minecraft.world.effect.MobEffects.DARKNESS)
                    || type.equals(net.minecraft.world.effect.MobEffects.POISON)
                    || type.equals(net.minecraft.world.effect.MobEffects.WITHER)
                    || type.equals(net.minecraft.world.effect.MobEffects.LEVITATION)) {
                return type.value().getDisplayName().getString().toLowerCase(Locale.ROOT);
            }
        }
        return null;
    }

    private static boolean toolAlmostBroken(LocalPlayer player) {
        var held = player.getMainHandItem();
        return held.isDamageableItem() && held.getMaxDamage() - held.getDamageValue() <= 5;
    }

    /** Lava, fire or a cactus where the route goes in the next few steps. */
    private static String hazardAhead(Minecraft minecraft) {
        for (int i = index; i < Math.min(playing.size(), index + 6); i++) {
            Step s = playing.get(i);
            BlockPos feet = BlockPos.containing(s.x(), s.y() + 0.1, s.z());
            for (BlockPos pos : new BlockPos[] {feet, feet.below()}) {
                BlockState state = minecraft.level.getBlockState(pos);
                if (state.getFluidState().is(net.minecraft.tags.FluidTags.LAVA)) {
                    return "lava";
                }
                if (state.is(Blocks.FIRE) || state.is(Blocks.SOUL_FIRE)) {
                    return "fire";
                }
                if (state.is(Blocks.CACTUS)) {
                    return "a cactus";
                }
            }
        }
        return null;
    }

    /** The next route after this one that is recorded (not the storage route when that's on). */
    private static int nextRoute(Minecraft minecraft, int from) {
        for (int step = 1; step <= ROUTES; step++) {
            int route = (from - 1 + step) % ROUTES + 1;
            if (route == from || storageRoute && route == ROUTES) {
                continue;
            }
            if (Files.isRegularFile(file(minecraft, route))) {
                return route;
            }
        }
        return from;
    }

    /** Fully grown crops over all crop-holding farmland near you (-1: no farmland near). */
    static double ripeShare(Minecraft minecraft, LocalPlayer player) {
        Level level = minecraft.level;
        BlockPos center = player.blockPosition();
        int soil = 0;
        int ripe = 0;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-LOOK_RANGE, -2, -LOOK_RANGE),
                center.offset(LOOK_RANGE, 2, LOOK_RANGE))) {
            BlockState below = level.getBlockState(pos);
            if (!below.is(Blocks.FARMLAND) && !below.is(Blocks.SOUL_SAND)) {
                continue;
            }
            soil++;
            BlockState crop = level.getBlockState(pos.above());
            if (crop.getBlock() instanceof CropBlock block && block.isMaxAge(crop)
                    || crop.getBlock() instanceof NetherWartBlock && crop.getValue(NetherWartBlock.AGE) >= 3
                    || crop.getBlock() instanceof CocoaBlock && crop.getValue(CocoaBlock.AGE) >= 2) {
                ripe++;
            }
        }
        return soil == 0 ? -1 : ripe / (double) soil;
    }

    /** Ores you can see from your eyes: in range and nothing in between. */
    static int visibleOres(Minecraft minecraft, LocalPlayer player) {
        Level level = minecraft.level;
        Vec3 eye = player.getEyePosition();
        BlockPos center = player.blockPosition();
        int count = 0;
        for (BlockPos pos : BlockPos.betweenClosed(center.offset(-LOOK_RANGE, -LOOK_RANGE, -LOOK_RANGE),
                center.offset(LOOK_RANGE, LOOK_RANGE, LOOK_RANGE))) {
            BlockState state = level.getBlockState(pos);
            if (!isOre(state)) {
                continue;
            }
            BlockHitResult hit = level.clip(new ClipContext(eye, Vec3.atCenterOf(pos), ClipContext.Block.OUTLINE,
                    ClipContext.Fluid.NONE, player));
            if (hit.getType() == HitResult.Type.MISS || hit.getBlockPos().equals(pos)) {
                count++;
            }
        }
        return count;
    }

    static boolean isOre(BlockState state) {
        return state.is(BlockTags.COAL_ORES) || state.is(BlockTags.IRON_ORES) || state.is(BlockTags.GOLD_ORES)
                || state.is(BlockTags.COPPER_ORES) || state.is(BlockTags.REDSTONE_ORES)
                || state.is(BlockTags.LAPIS_ORES) || state.is(BlockTags.DIAMOND_ORES)
                || state.is(BlockTags.EMERALD_ORES) || state.is(Blocks.NETHER_QUARTZ_ORE)
                || state.is(Blocks.ANCIENT_DEBRIS);
    }

    private static boolean inventoryFull(LocalPlayer player) {
        for (int slot = 0; slot < 36; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) {
                return false;
            }
        }
        return true;
    }

    private static boolean playerNear(Minecraft minecraft, LocalPlayer player) {
        for (Player other : minecraft.level.players()) {
            if (other != player && !other.isSpectator() && other.distanceTo(player) < 16) {
                return true;
            }
        }
        return false;
    }

    private static int nearestStart(Minecraft minecraft) {
        int best = -1;
        double bestDistance = START_RADIUS;
        for (int route = 1; route <= ROUTES; route++) {
            List<Step> steps = load(minecraft, route);
            if (steps.isEmpty()) {
                continue;
            }
            Step first = steps.get(0);
            double distance = minecraft.player.position().distanceTo(new Vec3(first.x(), first.y(), first.z()));
            if (distance <= bestDistance) {
                bestDistance = distance;
                best = route;
            }
        }
        return best;
    }

    static void stop(Minecraft minecraft, String why) {
        if (playing == null) {
            return;
        }
        playing = null;
        releaseKeys(minecraft);
        say("Route stopped: " + why + (laps > 0 ? " (" + laps + " laps)" : ""));
        UraniumLog.log("route recorder: stopped, " + why + ", " + laps + " laps");
    }

    // ---- files and world ----

    private static Path file(Minecraft minecraft, int route) {
        return minecraft.gameDirectory.toPath().resolve("config").resolve("uranium-routes")
                .resolve("route-" + route + ".txt");
    }

    private static List<Step> load(Minecraft minecraft, int route) {
        Path file = file(minecraft, route);
        List<Step> steps = new ArrayList<>();
        if (!Files.isRegularFile(file)) {
            return steps;
        }
        try (BufferedReader in = Files.newBufferedReader(file)) {
            String line;
            while ((line = in.readLine()) != null) {
                if (line.startsWith("# world ") && !line.substring(8).trim().equals(worldName(minecraft))) {
                    return new ArrayList<>(); // recorded in another world or dimension
                }
                if (line.startsWith("#") || line.isBlank()) {
                    continue;
                }
                String[] p = line.trim().split(" ");
                steps.add(new Step(Double.parseDouble(p[0]), Double.parseDouble(p[1]), Double.parseDouble(p[2]),
                        Float.parseFloat(p[3]), Float.parseFloat(p[4]), Integer.parseInt(p[5]),
                        Integer.parseInt(p[6])));
            }
        } catch (IOException | RuntimeException exception) {
            steps.clear();
        }
        return steps;
    }

    /** Which world and dimension: a route only plays where it was recorded. */
    private static String worldName(Minecraft minecraft) {
        String world = Settings.currentServer(minecraft);
        if (minecraft.getSingleplayerServer() != null) {
            world = "sp:" + minecraft.getSingleplayerServer().getWorldData().getLevelName();
        }
        return (world + "@" + minecraft.level.dimension().identifier()).replace(' ', '_');
    }

    /** Singleplayer, or a server on this PC or your home network. */
    static boolean ownWorld(Minecraft minecraft) {
        String server = Settings.currentServer(minecraft);
        if (server.equals("singleplayer")) {
            return true;
        }
        String host = server.contains(":") ? server.substring(0, server.lastIndexOf(':')) : server;
        return host.equals("localhost") || host.startsWith("127.") || host.startsWith("192.168.")
                || host.startsWith("10.") || host.matches("172\\.(1[6-9]|2[0-9]|3[01])\\..*");
    }

    private static void say(String text) {
        status = text;
        SpearDash.setStatus(text);
    }

    static String recordLabel() {
        return recording != null ? "Save route " + recordInto + " (" + recording.size() / 20 + " s)"
                : "Record route " + recordInto;
    }

    static String playLabel() {
        return playing != null ? "Stop (route " + playingRoute + (waiting ? ", waiting to grow" : ", lap " + (laps + 1))
                + ")" : "Play from here";
    }

    static String recordIntoLabel() {
        return "Route " + recordInto + (storageRoute && recordInto == ROUTES ? " (storage)" : "");
    }

    static void cycleRecordInto() {
        recordInto = recordInto % ROUTES + 1;
    }

    static String modeLabel() {
        return MODES[mode];
    }

    static int mode() {
        return mode;
    }

    static void setMode(int value) {
        mode = Math.floorMod(value, MODES.length);
    }

    static void cycleMode() {
        setMode(mode + 1);
    }

    static boolean isStorageRoute() {
        return storageRoute;
    }

    static void setStorageRoute(boolean on) {
        storageRoute = on;
    }

    static void toggleStorageRoute() {
        storageRoute = !storageRoute;
    }

    static boolean isEnabled() {
        return enabled;
    }

    static void setEnabled(boolean on) {
        enabled = on;
    }

    static void toggleEnabled() {
        enabled = !enabled;
        if (!enabled) {
            Minecraft minecraft = Minecraft.getInstance();
            stop(minecraft, "turned off");
            recording = null;
        }
    }

    static void reset() {
        Minecraft minecraft = Minecraft.getInstance();
        if (playing != null) {
            stop(minecraft, "Uranium unloaded");
        }
        playing = null;
        recording = null;
        enabled = false;
    }
}
