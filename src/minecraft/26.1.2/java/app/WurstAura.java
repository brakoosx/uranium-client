package app;

/*
 * Adapted from Wurst7's KillauraHack (https://github.com/Wurst-Imperium/Wurst7),
 * Copyright (c) 2014-2026 Wurst-Imperium and contributors, GPL-3.0.
 * Uranium is GPL-3.0 too; see LICENSE.
 */

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.lang.reflect.Field;
import java.util.Comparator;
import java.util.concurrent.ThreadLocalRandom;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.network.protocol.game.ServerboundSwingPacket;
import net.minecraft.util.Mth;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Kill Aura's Wurst mode, the way Wurst's Killaura works:
 * - Every target in Range (measured to their hitbox) and inside FOV is a choice; Priority
 *   picks one: the one closest to where you look (Angle), the nearest (Distance) or the one
 *   with the least health (Health).
 * - Your screen doesn't move. Right before the hit it tells the server you're looking at
 *   their Aim at spot, hits, and the next movement packet sends your real look again.
 * - Speed "auto" hits whenever your attack is fully charged; a number hits that many times a
 *   second. Speed randomization shifts each hit by a random few ms.
 * - Line of sight off (Wurst's default) hits through walls; on, it never does.
 * - Pauses while a menu is open. The damage indicator is a box inside them that grows as
 *   their health drops, green to red.
 *
 * This is easy for an anticheat to spot (a look that only exists in packets, then a hit).
 */
final class WurstAura {
    private static final String[] PRIORITIES = {"Angle", "Distance", "Health"};
    private static final String[] AIMS = {"Center", "Head", "Feet"};
    private static final String[] SWINGS = {"Client", "Server", "Off"};
    static final Num RANGE = Num.tenths(5.0, 10, " blocks");
    /** Hits a second; 0 is "auto", every time your attack is fully charged. */
    static final Num SPEED = Num.tenths(0, 20, "/s");
    static final Num RANDOM_MS = Num.value(100, 1000, 10, " ms");
    static final Num FOV = Num.value(360, 360, 10, "°");
    private static volatile int priority;
    private static volatile int aim;
    private static volatile int swing;
    private static volatile boolean lineOfSight;
    private static volatile boolean damageIndicator = true;
    private static boolean registered;
    private static boolean drawBroken;
    private static Field yRotLast;
    private static Field xRotLast;
    private static boolean lastFieldsTried;
    // Render thread only.
    private static long nextHitMs;
    private static Entity shown;

    private WurstAura() {}

    static void update(Minecraft minecraft, LocalPlayer player, boolean mobs) {
        register();
        long now = System.nanoTime() / 1_000_000;
        Vec3 eye = player.getEyePosition();
        double range = RANGE.tenths();
        double rangeSq = range * range;
        double fovHalf = FOV.low() / 2.0;
        LivingEntity target = null;
        Comparator<LivingEntity> order = comparator(player, eye);
        for (Entity entity : minecraft.level.getEntities(player, player.getBoundingBox().inflate(range + 1))) {
            if (!(entity instanceof LivingEntity living) || !valid(player, living, mobs)) {
                continue;
            }
            Vec3 spot = aimPoint(living);
            if (distanceToBoxSq(eye, living.getBoundingBox()) > rangeSq
                    || fovHalf < 180 && angleOff(player, eye, spot) > fovHalf
                    || lineOfSight && !canSee(minecraft, player, eye, spot)) {
                continue;
            }
            if (target == null || order.compare(living, target) < 0) {
                target = living;
            }
        }
        shown = target;
        if (target == null || !timeToAttack(player, now)) {
            return;
        }
        // Face them in the packet only, hit, and let the next movement packet send your real look.
        float[] look = angles(eye, aimPoint(target));
        minecraft.getConnection().send(new ServerboundMovePlayerPacket.Rot(look[0], look[1], player.onGround(),
                player.horizontalCollision));
        markSent(player, look);
        boolean mace = player.getMainHandItem().is(net.minecraft.world.item.Items.MACE);
        minecraft.gameMode.attack(player, target);
        if (swing == 0) {
            player.swing(InteractionHand.MAIN_HAND);
        } else if (swing == 1) {
            minecraft.getConnection().send(new ServerboundSwingPacket(InteractionHand.MAIN_HAND));
        }
        resetTimer(now);
        KillAura.afterHit(mace);
    }

    /** Wurst's attack speed: auto waits for a full charge; a number is hits per second. */
    private static boolean timeToAttack(LocalPlayer player, long now) {
        if (now < nextHitMs) {
            return false;
        }
        return SPEED.low() > 0 || player.getAttackStrengthScale(0) >= 1;
    }

    private static void resetTimer(long now) {
        int randomMs = RANDOM_MS.low();
        long offset = randomMs <= 0 ? 0 : (long) (ThreadLocalRandom.current().nextGaussian() * randomMs);
        double perSecond = SPEED.tenths();
        long gap = perSecond <= 0 ? 0 : (long) (1000 / perSecond);
        nextHitMs = now + Math.max(0, gap + offset);
    }

    /**
     * The game re-sends your look only when it changed since the last one it sent. Telling it
     * the fake look was the last one sent makes the next movement packet carry your real look.
     */
    private static void markSent(LocalPlayer player, float[] look) {
        if (!lastFieldsTried) {
            lastFieldsTried = true;
            try {
                yRotLast = LocalPlayer.class.getDeclaredField("yRotLast");
                xRotLast = LocalPlayer.class.getDeclaredField("xRotLast");
                yRotLast.setAccessible(true);
                xRotLast.setAccessible(true);
            } catch (ReflectiveOperationException | RuntimeException error) {
                yRotLast = null;
                UraniumLog.log("kill aura (wurst): can't reach the last-sent look (" + error + ")");
            }
        }
        if (yRotLast == null) {
            return;
        }
        try {
            yRotLast.setFloat(player, look[0]);
            xRotLast.setFloat(player, look[1]);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // the real look goes out the next time you turn
        }
    }

    private static Comparator<LivingEntity> comparator(LocalPlayer player, Vec3 eye) {
        return switch (priority) {
            case 1 -> Comparator.comparingDouble(e -> distanceToBoxSq(eye, e.getBoundingBox()));
            case 2 -> Comparator.comparingDouble(LivingEntity::getHealth);
            default -> Comparator.comparingDouble(e -> angleOff(player, eye, aimPoint(e)));
        };
    }

    private static boolean valid(LocalPlayer player, LivingEntity entity, boolean mobs) {
        if (entity == player || !entity.isAlive() || entity.isRemoved() || entity instanceof ArmorStand) {
            return false;
        }
        if (entity instanceof Player other) {
            return !other.isSpectator() && !other.isCreative() && !UraniumHud.isFriend(other);
        }
        return mobs;
    }

    private static Vec3 aimPoint(LivingEntity entity) {
        AABB box = entity.getBoundingBox();
        return switch (aim) {
            case 1 -> new Vec3(box.getCenter().x, entity.getEyeY(), box.getCenter().z);
            case 2 -> new Vec3(box.getCenter().x, box.minY + 0.1, box.getCenter().z);
            default -> box.getCenter();
        };
    }

    private static double distanceToBoxSq(Vec3 eye, AABB box) {
        double x = Mth.clamp(eye.x, box.minX, box.maxX) - eye.x;
        double y = Mth.clamp(eye.y, box.minY, box.maxY) - eye.y;
        double z = Mth.clamp(eye.z, box.minZ, box.maxZ) - eye.z;
        return x * x + y * y + z * z;
    }

    private static double angleOff(LocalPlayer player, Vec3 eye, Vec3 point) {
        float[] want = angles(eye, point);
        return Math.hypot(Mth.wrapDegrees(want[0] - player.getYRot()), want[1] - player.getXRot());
    }

    private static boolean canSee(Minecraft minecraft, LocalPlayer player, Vec3 eye, Vec3 point) {
        return minecraft.level.clip(new ClipContext(eye, point, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE,
                player)).getType() == HitResult.Type.MISS;
    }

    private static float[] angles(Vec3 eye, Vec3 point) {
        Vec3 to = point.subtract(eye);
        return new float[] {
            Mth.wrapDegrees((float) Math.toDegrees(Math.atan2(-to.x, to.z))),
            Mth.clamp((float) Math.toDegrees(-Math.atan2(to.y, Math.hypot(to.x, to.z))), -90F, 90F)};
    }

    private static void register() {
        if (registered) {
            return;
        }
        registered = true;
        try {
            LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(WurstAura::render);
        } catch (RuntimeException | LinkageError error) {
            drawBroken = true;
        }
    }

    /** The damage indicator: a box inside them, bigger and redder as their health drops. */
    private static void render(LevelRenderContext context) {
        Entity target = shown;
        if (drawBroken || !damageIndicator || target == null || !KillAura.isEnabled() || !KillAura.isWurstMode()
                || target.isRemoved()) {
            return;
        }
        try {
            Minecraft minecraft = Minecraft.getInstance();
            float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
            float lost = 1;
            if (target instanceof LivingEntity living && living.getMaxHealth() > 1e-5) {
                lost = 1 - living.getHealth() / living.getMaxHealth();
            }
            int red = (int) (Mth.clamp(lost * 2, 0, 1) * 255);
            int green = (int) (Mth.clamp(2 - lost * 2, 0, 1) * 255);
            int rgb = red << 16 | green << 8;
            AABB box = target.getBoundingBox().move(target.getPosition(partial).subtract(target.position()));
            if (lost < 1) {
                double shrink = (1 - lost) * 0.5;
                box = box.deflate(shrink * box.getXsize(), shrink * box.getYsize(), shrink * box.getZsize());
            }
            box = box.move(minecraft.gameRenderer.getMainCamera().position().reverse());
            PoseStack pose = context.poseStack();
            RenderType type = RenderTypes.textBackgroundSeeThrough();
            VertexConsumer buffer = context.bufferSource().getBuffer(type);
            BlockSearch.sizedBox(pose.last(), buffer, (float) box.minX, (float) box.minY, (float) box.minZ,
                    (float) box.maxX, (float) box.maxY, (float) box.maxZ, rgb, 25, false, 2);
            context.bufferSource().endBatch(type);
        } catch (RuntimeException | LinkageError error) {
            drawBroken = true;
            UraniumLog.log("kill aura (wurst): damage indicator off (" + error + ")");
        }
    }

    static void drop() {
        shown = null;
    }

    static String priorityLabel() {
        return PRIORITIES[priority];
    }

    static void cyclePriority() {
        priority = (priority + 1) % PRIORITIES.length;
    }

    static void setPriority(String name) {
        priority = Math.max(0, java.util.Arrays.asList(PRIORITIES).indexOf(name));
    }

    static String aimLabel() {
        return AIMS[aim];
    }

    static void cycleAim() {
        aim = (aim + 1) % AIMS.length;
    }

    static void setAim(String name) {
        aim = Math.max(0, java.util.Arrays.asList(AIMS).indexOf(name));
    }

    static String swingLabel() {
        return SWINGS[swing];
    }

    static void cycleSwing() {
        swing = (swing + 1) % SWINGS.length;
    }

    static void setSwing(String name) {
        swing = Math.max(0, java.util.Arrays.asList(SWINGS).indexOf(name));
    }

    static boolean isLineOfSight() {
        return lineOfSight;
    }

    static void setLineOfSight(boolean on) {
        lineOfSight = on;
    }

    static void toggleLineOfSight() {
        lineOfSight = !lineOfSight;
    }

    static boolean isDamageIndicator() {
        return damageIndicator;
    }

    static void setDamageIndicator(boolean on) {
        damageIndicator = on;
    }

    static void toggleDamageIndicator() {
        damageIndicator = !damageIndicator;
    }

    static String speedLabel() {
        return SPEED.low() == 0 ? "auto" : SPEED.tenths() + "/s";
    }
}
