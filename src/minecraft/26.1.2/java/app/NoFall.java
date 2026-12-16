package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.protocol.game.ServerboundMovePlayerPacket;
import net.minecraft.world.item.Items;

/**
 * No Fall: the server works out fall damage from your client saying "on the ground" when you
 * land, using the fall it counted up to then. Once you've fallen 2 blocks (under the 3 a fall
 * needs to hurt), every movement packet says on the ground, so the server's count goes back to
 * 0 each time and never builds up, however far or fast you fall.
 * - Elytra: left alone while gliding (on the ground would close the glide on the server).
 * - Keep mace slams (on to start): a slam needs the real fall, so falls aren't touched while
 *   you hold a mace, or while Mace Swap is on with a mace in the hotbar and someone below you.
 * - Creative, spectator, riding something: nothing to do. Hypixel: off (it gets you banned).
 * - Not the void, and not an ender pearl's own damage. A server that counts falls itself can
 *   still hurt you.
 * The packets are changed on their way out, in the attack hook's spot on the connection.
 */
final class NoFall {
    private static final double START_FALL = 2.0;
    private static final double SLAM_TARGET_RANGE = 8.0;
    private static volatile boolean enabled;
    private static volatile boolean keepSlams = true;
    // Worked out on the game thread each loop; read on the network thread.
    private static volatile boolean spoof;
    private static volatile boolean pausedForSlam;

    private NoFall() {}

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        // Flight protects its own falls (while flying and on the way down after), No Fall on or off.
        if (player != null && Flight.protectsFall() && !player.isFallFlying() && !player.isCreative()
                && !HuntFiles.onHypixel(minecraft)) {
            spoof = true;
            pausedForSlam = false;
            return;
        }
        if (!enabled || player == null || minecraft.level == null || player.isCreative() || player.isSpectator()
                || player.isFallFlying() || player.isPassenger() || HuntFiles.onHypixel(minecraft)
                || player.fallDistance < START_FALL) {
            spoof = false;
            pausedForSlam = false;
            return;
        }
        boolean slam = keepSlams && slamComing(minecraft, player);
        if (slam && !pausedForSlam) {
            UraniumLog.log("no fall: letting this fall count, a mace slam may need it");
        }
        pausedForSlam = slam;
        spoof = !slam;
    }

    private static boolean slamComing(Minecraft minecraft, LocalPlayer player) {
        if (player.getMainHandItem().is(Items.MACE)) {
            return true;
        }
        if (!MaceSwap.isEnabled() || MaceSwap.bestMace(player) < 0) {
            return false;
        }
        return MaceSwap.targetBelow(minecraft, player, SLAM_TARGET_RANGE) != null;
    }

    /** On the network thread: a movement packet that says on the ground, while No Fall is working. */
    static Object rewrite(Object message) {
        if (!spoof || !(message instanceof ServerboundMovePlayerPacket move) || move.isOnGround()) {
            return message;
        }
        boolean wall = move.horizontalCollision();
        if (move.hasPosition() && move.hasRotation()) {
            return new ServerboundMovePlayerPacket.PosRot(move.getX(0), move.getY(0), move.getZ(0),
                    move.getYRot(0), move.getXRot(0), true, wall);
        }
        if (move.hasPosition()) {
            return new ServerboundMovePlayerPacket.Pos(move.getX(0), move.getY(0), move.getZ(0), true, wall);
        }
        if (move.hasRotation()) {
            return new ServerboundMovePlayerPacket.Rot(move.getYRot(0), move.getXRot(0), true, wall);
        }
        return new ServerboundMovePlayerPacket.StatusOnly(true, wall);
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

    static boolean isKeepSlams() {
        return keepSlams;
    }

    static void setKeepSlams(boolean on) {
        keepSlams = on;
    }

    static void toggleKeepSlams() {
        keepSlams = !keepSlams;
    }

    static void reset() {
        enabled = false;
        spoof = false;
    }
}
