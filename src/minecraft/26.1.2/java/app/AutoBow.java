package app;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.monster.Enemy;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.entity.projectile.arrow.AbstractArrow;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemLore;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Auto Bow: let go of the bow and the arrow goes at a player, wherever you were looking. Your
 * view doesn't move: right before the shot the server is told the aimed view, and right after
 * it your own again (see AttackHook).
 * - Sensitivity: how near your own aim has to be. Low: any direction, even straight up. High:
 *   only a near miss gets fixed, and you still have to aim yourself.
 * - The aim (ArrowMath): your draw, the arrow's drop and drag, how they move (a jump or a fall
 *   is followed down), your ping. Body first, then head, then feet, whichever has a clear
 *   path; if none does, a lob over the cover.
 * - The bow's enchants, the game's and the server's own (from the item's text): ones about
 *   headshots aim at the head. What a server's enchant does to the arrow's flight isn't
 *   written down anywhere, so it's measured: your full draws standing still show how fast its
 *   arrows really go, or that they fly straight, and after two the aim uses that.
 * - It can't beat them changing direction mid-flight, or the game's random spread far away.
 * - Bow Cart's shots are left alone: Flame bow, a TNT cart in the hotbar, aiming at a block.
 * Off on Hypixel and where combat modules are off. Friends never.
 */
final class AutoBow {
    static final Num SENSITIVITY = Num.percent(40);
    private static final double MAX_DISTANCE = 100;
    private static final int MAX_TRIED = 6;
    // They're drawn about this many ticks behind where the server has them.
    private static final double DRAWN_LATE_TICKS = 2;
    private static final long FRESH_MS = 120;
    private static final Pattern NAMED = Pattern.compile("^\\W*([\\p{L}][\\p{L}' -]{1,30}?)\\s+([IVXLC]{1,6}|\\d{1,3})\\W*$");
    // Numbers that change as you play: not enchants, and they'd make it look like a new bow.
    private static final Pattern COUNTER = Pattern.compile(
            "(?i)\\b(kills?|deaths?|streak|shots?|hits?|uses?|durability|level|lvl|xp|exp|souls?|slots?|damage|price|worth)\\b");
    private static final String[] HEAD_WORDS = {"sniper", "headshot", "head shot", "head hunter", "headhunter", "marksman"};

    /** The aimed view, worked out on the game thread and used on the network thread. */
    private record Aim(float yaw, float pitch, float ownYaw, float ownPitch, boolean ground, boolean wall, long atMs,
            String text) {}

    /** What your own shots showed about a bow: its arrows' speed against a plain bow's. */
    private record Learned(double speed, int shots, int straight) {}

    /** A bow as read from its enchants and text. */
    private record Bow(String id, List<String> enchants, boolean head) {}

    private static volatile boolean enabled;
    private static volatile boolean mobs = true;
    private static volatile Aim aim;
    private static volatile long shotAtMs;
    private static volatile String shotText = "";
    // Game thread only.
    private static long nextAimMs;
    private static final Map<Integer, double[]> MOVES = new HashMap<>(); // {tick, dx, dy, dz}
    private static final Set<Integer> SEEN = new HashSet<>();
    private static final Map<String, Learned> LEARNED = new HashMap<>();
    private static boolean loaded;
    private static double lastPower;
    private static Bow lastBow;
    private static long drawnAtMs;
    private static long toldMs;
    private static ItemStack readStack;
    private static Bow readBow;

    private AutoBow() {}

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.level == null || !Settings.combatAllowed(minecraft)
                || HuntFiles.onHypixel(minecraft)) {
            aim = null;
            MOVES.clear();
            SEEN.clear();
            return;
        }
        if (!loaded) {
            load(minecraft);
        }
        long now = System.nanoTime() / 1_000_000;
        follow(minecraft, player);
        learn(minecraft, player, now);
        if (shotAtMs != 0 && shotAtMs != toldMs) {
            toldMs = shotAtMs;
            SpearDash.setStatus("Auto Bow: " + shotText);
            UraniumLog.log("auto bow: " + shotText);
        }
        ItemStack using = player.isUsingItem() ? player.getUseItem() : ItemStack.EMPTY;
        if (!using.is(Items.BOW)) {
            aim = null;
            return;
        }
        if (now < nextAimMs) {
            return;
        }
        nextAimMs = now + 15;
        lastBow = read(using);
        lastPower = ArrowMath.power(player.getTicksUsingItem());
        drawnAtMs = now;
        aim = forBowCart(minecraft, player, using) || lastPower < 0.1 ? null : aimNow(minecraft, player, lastBow, now);
    }

    /**
     * On the network thread, as "let go of the bow" goes out: the view to send before it and the
     * one to send after, or null to leave the shot as it is.
     */
    static ServerboundMovePlayerPacket[] onRelease() {
        Aim now = aim;
        long ms = System.nanoTime() / 1_000_000;
        if (!enabled || now == null || ms - now.atMs() > FRESH_MS) {
            return null;
        }
        aim = null;
        shotText = now.text();
        shotAtMs = ms;
        return new ServerboundMovePlayerPacket[] {
                new ServerboundMovePlayerPacket.Rot(now.yaw(), now.pitch(), now.ground(), now.wall()),
                new ServerboundMovePlayerPacket.Rot(now.ownYaw(), now.ownPitch(), now.ground(), now.wall())};
    }

    private static Aim aimNow(Minecraft minecraft, LocalPlayer player, Bow bow, long now) {
        Vec3 eye = player.getEyePosition();
        double[] from = {eye.x, eye.y - 0.1, eye.z};
        Learned learned = LEARNED.get(bow.id());
        boolean trusted = learned != null && learned.shots() >= 2;
        double speed = 3 * lastPower * (trusted && Math.abs(learned.speed() - 1) > 0.06 ? learned.speed() : 1);
        double gravity = trusted && learned.straight() * 2 > learned.shots() ? 0 : ArrowMath.GRAVITY;
        Entity ride = player.getVehicle();
        double[] carry = ride == null ? new double[3]
                : new double[] {ride.getX() - ride.xo, ride.onGround() ? 0 : ride.getY() - ride.yo, ride.getZ() - ride.zo};
        Vec3 look = player.getViewVector(1);

        List<LivingEntity> people = new ArrayList<>();
        List<LivingEntity> monsters = new ArrayList<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || living == player || !living.isAlive() || living.isInvisible()
                    || living.distanceTo(player) > MAX_DISTANCE) {
                continue;
            }
            if (living instanceof Player other) {
                if (!other.isSpectator() && !other.isCreative() && !UraniumHud.isFriend(other)) {
                    people.add(living);
                }
            } else if (mobs && living instanceof Enemy) {
                monsters.add(living);
            }
        }
        double late = AutoStun.pingMs(minecraft) / 50.0 + DRAWN_LATE_TICKS;
        // Players first; a monster only when no player can be hit.
        for (List<LivingEntity> group : List.of(people, monsters)) {
            group.sort(Comparator.comparingDouble(one -> offBy(look, one.getBoundingBox().getCenter().subtract(eye))));
            for (boolean lob : new boolean[] {false, true}) {
                for (LivingEntity one : group.subList(0, Math.min(MAX_TRIED, group.size()))) {
                    Aim found = aimAt(minecraft, player, one, bow, from, look, speed, gravity, carry, late, lob, now);
                    if (found != null) {
                        return found;
                    }
                }
            }
        }
        return null;
    }

    private static Aim aimAt(Minecraft minecraft, LocalPlayer player, LivingEntity one, Bow bow, double[] from, Vec3 look,
            double speed, double gravity, double[] carry, double late, boolean lob, long now) {
        AABB box = one.getBoundingBox();
        double tall = box.getYsize();
        double head = Math.max(tall * 0.5, tall - 0.25);
        double[] heights = bow.head() ? new double[] {head, tall * 0.55, tall * 0.15}
                : new double[] {tall * 0.55, head, tall * 0.15};
        double distance = one.distanceTo(player);
        double allowed = ArrowMath.reach(SENSITIVITY.low(), distance);
        Vec3 start = new Vec3(from[0], from[1], from[2]);
        double straightOff = offBy(look, box.getCenter().subtract(start));
        Path path = path(minecraft, one);
        for (double height : heights) {
            ArrowMath.Spot spot = ticks -> path.at(ticks + late, height);
            ArrowMath.Shot shot = ArrowMath.solve(from, spot, speed, gravity, carry, lob);
            if (shot == null) {
                continue;
            }
            double[] way = ArrowMath.direction(shot.yaw(), shot.pitch());
            // Near enough counts either way: on them, or where the arrow really has to go.
            if (Math.min(straightOff, offBy(look, new Vec3(way[0], way[1], way[2]))) > allowed) {
                continue;
            }
            if (!clear(minecraft, player, start, way, speed, gravity, carry, shot.ticks())) {
                continue;
            }
            String text = String.format(Locale.ROOT, "%s at %s, %.0f blocks%s%s", lastPower >= 1 ? "shot" : "part draw",
                    one.getName().getString(), distance, height == head ? ", head" : "", lob ? ", lobbed" : "");
            return new Aim((float) shot.yaw(), (float) shot.pitch(), player.getYRot(), player.getXRot(), player.onGround(),
                    player.horizontalCollision, now, text);
        }
        return null;
    }

    /** No block on the arrow's way there (the last bit is them). */
    private static boolean clear(Minecraft minecraft, LocalPlayer player, Vec3 start, double[] way, double speed,
            double gravity, double[] carry, double ticks) {
        Vec3 pos = start;
        Vec3 velocity = new Vec3(way[0] * speed + carry[0], way[1] * speed + carry[1], way[2] * speed + carry[2]);
        for (double left = ticks; left > 0; left--) {
            Vec3 next = pos.add(velocity.scale(Math.min(1, left)));
            if (minecraft.level.clip(new ClipContext(pos, next, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player))
                    .getType() != HitResult.Type.MISS) {
                return false;
            }
            velocity = velocity.scale(ArrowMath.DRAG).add(0, -gravity, 0);
            pos = next;
        }
        return true;
    }

    /** Where they'll be: sideways at their speed (walls stop them), down with gravity to the ground. */
    private record Path(Vec3 feet, double dx, double dz, double[] heights, double stop) {
        double[] at(double ticks, double height) {
            double moving = Math.min(ticks, stop);
            int tick = (int) Math.min(ticks, heights.length - 1);
            int next = Math.min(tick + 1, heights.length - 1);
            double y = heights[tick] + (heights[next] - heights[tick]) * Math.min(1, ticks - tick);
            return new double[] {feet.x + dx * moving, y + height, feet.z + dz * moving};
        }
    }

    private static Path path(Minecraft minecraft, LivingEntity one) {
        double[] move = MOVES.get(one.getId());
        Vec3 feet = one.position();
        double dx = move == null ? 0 : move[1];
        double dy = move == null ? 0 : move[2];
        double dz = move == null ? 0 : move[3];
        int length = ArrowMath.MAX_TICKS + 60;
        double[] heights = new double[length];
        boolean floats = one.isFallFlying() || one.isInWater() || one.onClimbable() || one.isNoGravity();
        double floor = feet.y;
        if (!one.onGround() && !floats) {
            BlockHitResult below = minecraft.level.clip(new ClipContext(feet.add(0, 0.1, 0), feet.add(0, -64, 0),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.ANY, one));
            floor = below.getType() == HitResult.Type.MISS ? feet.y - 64 : below.getLocation().y;
        }
        double y = feet.y;
        double vy = dy;
        for (int i = 0; i < length; i++) {
            heights[i] = y;
            if (floats) {
                y += dy;
            } else if (!one.onGround()) {
                vy = (vy - 0.08) * 0.98;
                y = Math.max(floor, y + vy);
            }
        }
        double stop = length;
        double pace = Math.sqrt(dx * dx + dz * dz);
        if (pace > 0.02) {
            // Chest height, so a one-block step they'd jump doesn't count as a wall.
            Vec3 chest = feet.add(0, one.getBbHeight() * 0.8, 0);
            BlockHitResult wall = minecraft.level.clip(new ClipContext(chest, chest.add(dx * length, 0, dz * length),
                    ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, one));
            if (wall.getType() != HitResult.Type.MISS) {
                stop = Math.max(0, (wall.getLocation().distanceTo(chest) - 0.3) / pace);
            }
        }
        return new Path(feet, dx, dz, heights, stop);
    }

    /** Everyone's movement, once a tick, smoothed so one jerky update doesn't throw the aim. */
    private static void follow(Minecraft minecraft, LocalPlayer player) {
        Set<Integer> here = new HashSet<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof LivingEntity living) || living == player || living.distanceTo(player) > MAX_DISTANCE) {
                continue;
            }
            int id = living.getId();
            here.add(id);
            double[] old = MOVES.get(id);
            if (old != null && old[0] == living.tickCount) {
                continue;
            }
            double dx = living.getX() - living.xo;
            double dy = living.getY() - living.yo;
            double dz = living.getZ() - living.zo;
            if (old == null || dx * dx + dy * dy + dz * dz > 25) { // new, or a teleport
                MOVES.put(id, new double[] {living.tickCount, 0, 0, 0});
                continue;
            }
            MOVES.put(id, new double[] {living.tickCount, old[1] + (dx - old[1]) * 0.4, old[2] + (dy - old[2]) * 0.7,
                    old[3] + (dz - old[3]) * 0.4});
        }
        MOVES.keySet().retainAll(here);
    }

    /** Bow Cart needs this shot at the ground: a Flame bow, a TNT cart ready, and a block in your sights. */
    private static boolean forBowCart(Minecraft minecraft, LocalPlayer player, ItemStack bow) {
        if (!BowCart.isEnabled() || !Cart.hasCart(player)
                || MaceSwap.enchantmentLevel(bow, net.minecraft.world.item.enchantment.Enchantments.FLAME) <= 0) {
            return false;
        }
        Vec3 eye = player.getEyePosition();
        return minecraft.level.clip(new ClipContext(eye, eye.add(player.getViewVector(1).scale(24)),
                ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, player)).getType() != HitResult.Type.MISS;
    }

    private static double offBy(Vec3 look, Vec3 way) {
        double length = look.length() * way.length();
        return length < 1e-9 ? 0 : Math.toDegrees(Math.acos(Math.max(-1, Math.min(1, look.dot(way) / length))));
    }

    /** The bow's enchants: the game's, the server's registered ones, and names with a level in its text. */
    private static Bow read(ItemStack stack) {
        if (stack == readStack && readBow != null) {
            return readBow;
        }
        TreeSet<String> names = new TreeSet<>();
        StringBuilder text = new StringBuilder();
        ItemEnchantments enchantments = stack.getEnchantments();
        for (Holder<Enchantment> holder : enchantments.keySet()) {
            String name = Enchantment.getFullname(holder, enchantments.getLevel(holder)).getString();
            names.add(clean(name));
        }
        ItemLore lore = stack.get(DataComponents.LORE);
        if (lore != null) {
            for (Component line : lore.lines()) {
                String plain = clean(line.getString());
                text.append(' ').append(plain);
                // Some servers put several on one line, split by commas.
                for (String part : plain.split("[,|•]")) {
                    Matcher matcher = NAMED.matcher(part.trim());
                    if (matcher.matches() && !COUNTER.matcher(part).find()) {
                        names.add(matcher.group(1).trim() + " " + matcher.group(2));
                    }
                }
            }
        }
        String all = (String.join(" ", names) + text + " " + clean(stack.getHoverName().getString())).toLowerCase(Locale.ROOT);
        boolean head = false;
        for (String word : HEAD_WORDS) {
            head |= all.contains(word);
        }
        String id = names.isEmpty() ? "plain" : String.join(", ", names);
        readStack = stack;
        readBow = new Bow(id, List.copyOf(names), head);
        return readBow;
    }

    private static String clean(String text) {
        return text.replaceAll("§.", "").replace('=', ' ').replace('\t', ' ').trim();
    }

    /** Your own full draw just left the bow: how fast did it really go, and does it fall? */
    private static void learn(Minecraft minecraft, LocalPlayer player, long now) {
        Set<Integer> here = new HashSet<>();
        for (Entity entity : minecraft.level.entitiesForRendering()) {
            if (!(entity instanceof AbstractArrow arrow)) {
                continue;
            }
            here.add(arrow.getId());
            if (!SEEN.add(arrow.getId()) || lastBow == null || lastPower < 1 || now - drawnAtMs > 1500
                    || arrow.tickCount > 3 || arrow.getOwner() != player || !standing(player)) {
                continue;
            }
            Vec3 velocity = arrow.getDeltaMovement();
            boolean straight = arrow.isNoGravity();
            for (int i = 0; i < arrow.tickCount; i++) { // back to the moment it left
                velocity = velocity.add(0, straight ? 0 : ArrowMath.GRAVITY, 0).scale(1 / ArrowMath.DRAG);
            }
            double speed = velocity.length() / 3;
            if (speed < 0.3 || speed > 6) {
                continue; // already stuck in something
            }
            Learned old = LEARNED.getOrDefault(lastBow.id(), new Learned(speed, 0, 0));
            int shots = Math.min(20, old.shots() + 1);
            Learned fresh = new Learned(old.speed() + (speed - old.speed()) / shots, shots,
                    Math.min(shots, old.straight() + (straight ? 1 : 0)));
            LEARNED.put(lastBow.id(), fresh);
            if (shots <= 3) {
                UraniumLog.log(String.format(Locale.ROOT, "auto bow: %s shoots at %.2fx a plain bow%s (shot %d)",
                        lastBow.id(), fresh.speed(), straight ? ", straight" : "", shots));
                save(minecraft);
            }
        }
        SEEN.retainAll(here);
    }

    /** Moving can add your speed to the arrow's, so only shots from a standstill are measured. */
    private static boolean standing(LocalPlayer player) {
        return player.getVehicle() == null
                && player.position().distanceToSqr(new Vec3(player.xo, player.yo, player.zo)) < 0.0025;
    }

    private static void load(Minecraft minecraft) {
        loaded = true;
        for (String line : HuntFiles.read(HuntFiles.file(minecraft, "uranium-bows", "learned"))) {
            String[] parts = line.split("\t");
            try {
                LEARNED.put(parts[3], new Learned(Double.parseDouble(parts[0]), Integer.parseInt(parts[1]),
                        Integer.parseInt(parts[2])));
            } catch (RuntimeException ignored) {
                // the heading, or a hand-edited line
            }
        }
    }

    private static void save(Minecraft minecraft) {
        StringBuilder out = new StringBuilder("# arrow speed against a plain bow, shots measured, straight ones, the bow\n");
        for (Map.Entry<String, Learned> entry : LEARNED.entrySet()) {
            Learned one = entry.getValue();
            out.append(one.speed()).append('\t').append(one.shots()).append('\t').append(one.straight()).append('\t')
                    .append(entry.getKey()).append('\n');
        }
        HuntFiles.write(HuntFiles.file(minecraft, "uranium-bows", "learned"), out.toString(), false);
    }

    /** For the menu: what it read on the bow you hold. */
    static String bowLabel() {
        LocalPlayer player = Minecraft.getInstance().player;
        ItemStack stack = player == null ? ItemStack.EMPTY : player.getMainHandItem().is(Items.BOW)
                ? player.getMainHandItem() : player.getOffhandItem();
        if (!stack.is(Items.BOW)) {
            return "Hold a bow to read it";
        }
        Bow bow = read(stack);
        Learned learned = LEARNED.get(bow.id());
        return bow.enchants().size() + (bow.enchants().size() == 1 ? " enchant, " : " enchants, ")
                + (bow.head() ? "aims head" : "aims body")
                + (learned == null ? "" : String.format(Locale.ROOT, ", %.2fx", learned.speed()));
    }

    /** The menu's button: the bow's enchants, written out in your chat (only you see it). */
    static void tellBow(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        ItemStack stack = player == null ? ItemStack.EMPTY : player.getMainHandItem().is(Items.BOW)
                ? player.getMainHandItem() : player.getOffhandItem();
        if (stack.is(Items.BOW)) {
            Bow bow = read(stack);
            HuntFiles.tell(minecraft, "Bow: " + (bow.enchants().isEmpty() ? "no enchants found" : bow.id())
                    + (bow.head() ? " (aims at the head)" : ""));
        }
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

    static boolean isMobs() {
        return mobs;
    }

    static void setMobs(boolean on) {
        mobs = on;
    }

    static void toggleMobs() {
        mobs = !mobs;
    }

    static void reset() {
        enabled = false;
        aim = null;
        MOVES.clear();
        SEEN.clear();
        readStack = null;
        readBow = null;
    }
}
