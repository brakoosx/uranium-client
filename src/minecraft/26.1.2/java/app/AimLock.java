package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Aim Lock: a small pull toward a player, then a hold once you're on them.
 * - Nudge: a player inside Nudge angle of your crosshair pulls it their way a little, at Nudge
 *   speed, on top of your own mouse. It stops at the edge of their body.
 * - Lock: the moment your crosshair is on them and they're close enough to hit, your mouse is
 *   held and your view stays on that spot of them while you both move, until you hit them.
 *   Then your mouse is free for Free after hit.
 * - Never stuck: pulling the mouse away hard lets go, and so does Longest lock without a hit.
 *   After either it rests for a second.
 * Only with a weapon in hand unless Any item is on; not while you eat, draw a bow or block;
 * not through walls; never friends. Aim Assist goes first while its key is held. Off on
 * Hypixel and where combat modules are off.
 */
final class AimLock {
    static final Num NUDGE_SPEED = Num.value(20, 120, 5, "°/s");
    static final Num NUDGE_ANGLE = Num.value(25, 90, 5, "°");
    static final Num RANGE = Num.tenths(6, 12, " blocks");
    static final Num LONGEST = Num.tenths(2.0, 5, " s");
    static final Num FREE_AFTER = Num.value(400, 1500, 50, " ms");
    private static final double HIT_EXTRA = 0.5;
    private static final double PULL_FREE_DEGREES = 35;
    private static final double PULL_FADE_S = 0.25;
    private static final double FOLLOW = 30;
    private static final long REST_MS = 1000;
    private static final MouseSteps MOUSE = new MouseSteps();
    private static volatile boolean enabled;
    private static volatile boolean anyItem;
    // Set on the attack's thread: who was hit last.
    private static volatile int hitId = -1;
    // Render thread only.
    private static Player locked;
    private static Vec3 spotOnThem;
    private static long lockedAtMs;
    private static long freeUntilMs;
    private static double pull;
    private static long lastNs;
    private static boolean haveView;
    private static float viewYaw;
    private static float viewPitch;

    private AimLock() {}

    /** From the attack hook, on the network thread: you hit this entity. */
    static void onAttack(int entityId) {
        hitId = entityId;
    }

    /** Every frame (the input loop covers it when the HUD isn't drawn). */
    static void update(Minecraft minecraft) {
        long ns = System.nanoTime();
        double seconds = lastNs == 0 ? 0 : Math.min(0.1, (ns - lastNs) / 1.0E9);
        lastNs = ns;
        long now = ns / 1_000_000;
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.level == null || Mc.screen(minecraft) != null
                || !Settings.combatAllowed(minecraft) || HuntFiles.onHypixel(minecraft) || player.isUsingItem()
                || FreeCam.isActive() || AimAssist.isActive(minecraft)
                || !anyItem && !weapon(player.getMainHandItem())) {
            letGo();
            haveView = false;
            hitId = -1;
            return;
        }
        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        Vec3 eye = player.getEyePosition(partial);
        int hit = hitId;
        hitId = -1;
        if (locked != null && hit == locked.getId()) {
            letGo();
            freeUntilMs = now + FREE_AFTER.low();
        }
        if (locked != null) {
            hold(minecraft, player, eye, partial, seconds, now);
        } else if (now >= freeUntilMs) {
            seek(minecraft, player, eye, partial, seconds, now);
        }
        viewYaw = player.getYRot();
        viewPitch = player.getXRot();
        haveView = true;
    }

    /** Locked: your mouse is taken back and the view follows the spot you were on. */
    private static void hold(Minecraft minecraft, LocalPlayer player, Vec3 eye, float partial, double seconds, long now) {
        AABB box = AimAssist.drawnBox(locked, partial);
        double handYaw = haveView ? Mth.wrapDegrees(player.getYRot() - viewYaw) : 0;
        double handPitch = haveView ? player.getXRot() - viewPitch : 0;
        pull = pull * Math.exp(-seconds / PULL_FADE_S) + Math.hypot(handYaw, handPitch);
        boolean gone = locked != minecraft.level.getEntity(locked.getId()) || !locked.isAlive() || locked.isSpectator()
                || AimAssist.reach(eye, box) > hitRange(player) + 1;
        Vec3 spot = new Vec3(box.minX + spotOnThem.x * box.getXsize(), box.minY + spotOnThem.y * box.getYsize(),
                box.minZ + spotOnThem.z * box.getZsize());
        if (gone || !AimAssist.canSee(minecraft, player, eye, spot)) {
            letGo();
            return;
        }
        if (pull > PULL_FREE_DEGREES || now - lockedAtMs > LONGEST.tenths() * 1000) {
            letGo();
            freeUntilMs = now + REST_MS;
            return;
        }
        WindLock.ignoreHand(player, handYaw, handPitch);
        turn(player, AimAssist.angles(eye, spot), 1 - Math.exp(-seconds * FOLLOW), Double.MAX_VALUE);
    }

    /** Not locked: lock if you're on someone in reach, else a nudge toward the nearest to your crosshair. */
    private static void seek(Minecraft minecraft, LocalPlayer player, Vec3 eye, float partial, double seconds, long now) {
        Vec3 look = player.getViewVector(partial);
        double range = RANGE.tenths();
        Player best = null;
        Vec3 bestSpot = null;
        double bestOff = NUDGE_ANGLE.low();
        for (Player other : minecraft.level.players()) {
            if (other == player || !other.isAlive() || other.isSpectator() || other.isCreative() || other.isInvisible()
                    || UraniumHud.isFriend(other)) {
                continue;
            }
            AABB box = AimAssist.drawnBox(other, partial);
            double reach = AimAssist.reach(eye, box);
            if (reach > range) {
                continue;
            }
            Vec3 on = box.contains(eye) ? null : box.clip(eye, eye.add(look.scale(range + 2))).orElse(null);
            if (on != null && AimAssist.canSee(minecraft, player, eye, on)) {
                if (reach <= hitRange(player)) {
                    lock(other, box, on, now);
                }
                return; // already on them: nothing to nudge
            }
            // The spot of their body nearest your crosshair.
            Vec3 spot = AimAssist.clampInto(eye.add(look.scale(eye.distanceTo(box.getCenter()))), box, 0.1);
            double off = AimAssist.angleOff(player, eye, spot);
            if (off < bestOff && AimAssist.canSee(minecraft, player, eye, spot)) {
                best = other;
                bestSpot = spot;
                bestOff = off;
            }
        }
        if (best != null) {
            turn(player, AimAssist.angles(eye, bestSpot), 1, NUDGE_SPEED.low() * seconds);
        } else {
            MOUSE.reset();
        }
    }

    private static void lock(Player other, AABB box, Vec3 on, long now) {
        locked = other;
        // Kept a little in from the edges, so a side step doesn't take you off them.
        spotOnThem = new Vec3(inner((on.x - box.minX) / box.getXsize()), inner((on.y - box.minY) / box.getYsize()),
                inner((on.z - box.minZ) / box.getZsize()));
        lockedAtMs = now;
        pull = 0;
        hitId = -1;
        MOUSE.reset();
    }

    private static double inner(double share) {
        return Mth.clamp(share, 0.2, 0.8);
    }

    private static double hitRange(LocalPlayer player) {
        return player.entityInteractionRange() + HIT_EXTRA;
    }

    /** Turns this share of the way there, at most this many degrees. */
    private static void turn(LocalPlayer player, float[] want, double share, double most) {
        double yaw = Mth.wrapDegrees(want[0] - player.getYRot()) * share;
        double pitch = (Mth.clamp(want[1], -90F, 90F) - player.getXRot()) * share;
        double size = Math.hypot(yaw, pitch);
        double scale = size > most ? most / size : 1;
        MOUSE.turn(player, yaw * scale, pitch * scale, false);
    }

    private static boolean weapon(ItemStack stack) {
        return stack.is(ItemTags.SWORDS) || stack.is(ItemTags.AXES) || stack.is(Items.MACE) || stack.is(Items.TRIDENT)
                || SpearDash.isSpear(stack);
    }

    private static void letGo() {
        locked = null;
        spotOnThem = null;
        pull = 0;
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

    static boolean isAnyItem() {
        return anyItem;
    }

    static void setAnyItem(boolean on) {
        anyItem = on;
    }

    static void toggleAnyItem() {
        anyItem = !anyItem;
    }

    static void reset() {
        enabled = false;
        letGo();
    }
}
