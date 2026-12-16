package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;

/**
 * Flight: fly like in creative. WASD to move, jump to rise, sneak to sink, sprint for double
 * speed; let go of everything and you hover still.
 * - Your falls don't count while flying, or on the way down after you turn it off, until you
 *   touch the ground or water (the same way No Fall works).
 * - Left alone while you glide on an elytra, ride something, or are in creative (the game's
 *   own flying works there).
 * - Not saved as on: you never log in mid-air by surprise. Off on Hypixel.
 * - Servers that don't allow flying kick you after a few seconds of hovering away from blocks
 *   ("Flying is not enabled"); this doesn't try to get around that.
 */
final class Flight {
    static final Num SPEED = Num.value(15, 60, 1, " blocks/s");
    private static volatile boolean enabled;
    // Render thread only.
    private static boolean flying;
    private static boolean landing;

    private Flight() {}

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            flying = false;
            landing = false;
            return;
        }
        boolean can = enabled && !HuntFiles.onHypixel(minecraft) && !player.isFallFlying() && !player.isPassenger()
                && !player.getAbilities().mayfly && !player.isSpectator();
        if (flying && !can) {
            // Stopped in the air: protect the fall down until you land.
            landing = !player.onGround();
        }
        flying = can;
        if (landing && (player.onGround() || player.isInWater() || player.isFallFlying() || enabled)) {
            landing = false;
        }
        if (!flying) {
            return;
        }
        var options = minecraft.options;
        boolean free = Mc.screen(minecraft) == null;
        double forward = free ? (options.keyUp.isDown() ? 1 : 0) - (options.keyDown.isDown() ? 1 : 0) : 0;
        double strafe = free ? (options.keyLeft.isDown() ? 1 : 0) - (options.keyRight.isDown() ? 1 : 0) : 0;
        double up = free ? (options.keyJump.isDown() ? 1 : 0) - (options.keyShift.isDown() ? 1 : 0) : 0;
        double length = Math.sqrt(forward * forward + strafe * strafe);
        if (length > 0) {
            forward /= length;
            strafe /= length;
        }
        double perTick = SPEED.low() / 20.0 * (free && options.keySprint.isDown() ? 2 : 1);
        double yaw = Math.toRadians(player.getYRot());
        double sin = Math.sin(yaw);
        double cos = Math.cos(yaw);
        player.setDeltaMovement(new Vec3((-sin * forward + cos * strafe) * perTick, up * perTick,
                (cos * forward + sin * strafe) * perTick));
    }

    /** While flying, and on the way down after: No Fall's on-the-ground packets keep falls at 0. */
    static boolean protectsFall() {
        return flying || landing;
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
        enabled = false;
        flying = false;
        landing = false;
    }
}
