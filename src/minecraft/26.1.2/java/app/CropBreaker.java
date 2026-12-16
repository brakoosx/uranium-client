package app;

import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

/**
 * Crop Breaker: you look at a fully grown crop, it left-clicks it. Own worlds only
 * (singleplayer, or a server on your own PC or home network), same as Route Recorder.
 * Young crops are left alone, and each crop gets one click.
 */
final class CropBreaker {
    private static final long GAP_MS = 90;
    private static volatile boolean enabled;
    // Render thread only.
    private static BlockPos lastPos;
    private static long lastMs;

    private CropBreaker() {}

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        if (!enabled || minecraft.player == null || minecraft.level == null || Mc.screen(minecraft) != null
                || !RouteRecorder.ownWorld(minecraft) || minecraft.player.isUsingItem()
                || !(minecraft.hitResult instanceof BlockHitResult hit) || hit.getType() != HitResult.Type.BLOCK) {
            return;
        }
        BlockPos pos = hit.getBlockPos();
        long now = System.nanoTime() / 1_000_000;
        if (!grown(minecraft.level.getBlockState(pos)) || now - lastMs < GAP_MS
                || pos.equals(lastPos) && now - lastMs < 400) {
            return;
        }
        if (InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS)) {
            InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
        } else {
            Mc.pressMouseBind(minecraft, minecraft.options.keyAttack);
        }
        lastPos = pos.immutable();
        lastMs = now;
    }

    private static boolean grown(BlockState state) {
        if (state.getBlock() instanceof CropBlock crop) {
            return crop.isMaxAge(state);
        }
        return state.getBlock() instanceof NetherWartBlock && state.getValue(NetherWartBlock.AGE) >= 3;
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
        lastPos = null;
    }
}
