package app;

import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.player.ClientInput;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.Marker;
import net.minecraft.world.entity.player.Input;
import net.minecraft.world.phys.Vec2;
import org.lwjgl.glfw.GLFW;

/**
 * Free Cam: your view leaves your body and flies around (through walls too) while you
 * stand still. WASD moves, Space goes up, Shift goes down, Sprint goes three times as
 * fast. Your body stays where it was, looking the way it was, and the server sees nothing
 * change. Turn it off (or press its key again) and you're back in your body.
 *
 * How: the game is told to look through a marker (an invisible entity that only exists on
 * your side) instead of you. Your movement keys go to the marker, not your body. The mouse
 * still turns your body for a moment each frame; that turn is moved onto the marker and
 * your body is turned back before the next tick, so the server never sees it.
 *
 * While it's on, attack and use clicks are dropped: they would aim from the camera, which
 * the server would refuse anyway.
 */
final class FreeCam {
    static final Num SPEED = Num.value(10, 60, 1, " blocks/s");
    private static volatile boolean enabled;
    private static volatile int keyCode = -1;
    private static volatile int mouseButton = -1;
    private static volatile boolean awaitingBinding;
    private static boolean registered;
    private static boolean broken;
    // Render thread only.
    private static Marker camera;
    private static LocalPlayer body;
    private static ClientInput bodyInput;
    private static float bodyYaw;
    private static float bodyPitch;
    private static float yaw;
    private static float pitch;
    private static long lastFrameNs;
    private static boolean keyWasDown;

    private FreeCam() {}

    /** Doesn't move you: what your keys do to your body while the camera is out. */
    private static final class StandStill extends ClientInput {
        @Override
        public void tick() {
            keyPresses = Input.EMPTY;
            moveVector = Vec2.ZERO;
        }
    }

    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(FreeCam::frame);
            } catch (RuntimeException | LinkageError error) {
                broken = true;
                UraniumLog.log("free cam: could not hook the frame (" + error + ")");
            }
        }
        boolean down = Mc.screen(minecraft) == null && (keyCode >= 0 || mouseButton >= 0) && (mouseButton >= 0
                ? GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), mouseButton) == GLFW.GLFW_PRESS
                : Mc.isKeyDown(minecraft, keyCode));
        if (down && !keyWasDown) {
            enabled = !enabled;
        }
        keyWasDown = down;
        LocalPlayer player = minecraft.player;
        ClientLevel level = minecraft.level;
        if (camera != null && (!enabled || broken || player != body || level == null || camera.level() != level)) {
            stop(minecraft);
        }
        if (!enabled || broken || player == null || level == null) {
            if (enabled && (player == null || level == null)) {
                enabled = false; // left the world
            }
            return;
        }
        if (camera == null) {
            start(minecraft, player, level);
        }
        if (!(player.input instanceof StandStill)) {
            bodyInput = player.input; // something put a new one in; keep it for later
            player.input = new StandStill();
        }
        // Clicks would hit from the camera's spot; drop them.
        for (KeyMapping key : new KeyMapping[] {minecraft.options.keyAttack, minecraft.options.keyUse,
                minecraft.options.keyPickItem}) {
            while (key.consumeClick()) {
                // dropped
            }
            key.setDown(false);
        }
    }

    private static void start(Minecraft minecraft, LocalPlayer player, ClientLevel level) {
        camera = new Marker(EntityType.MARKER, level);
        body = player;
        bodyYaw = player.getYRot();
        bodyPitch = player.getXRot();
        yaw = bodyYaw;
        pitch = bodyPitch;
        place(player.getX(), player.getEyeY(), player.getZ());
        bodyInput = player.input;
        player.input = new StandStill();
        lastFrameNs = System.nanoTime();
        minecraft.setCameraEntity(camera);
    }

    private static void stop(Minecraft minecraft) {
        if (body != null) {
            if (body.input instanceof StandStill && bodyInput != null) {
                body.input = bodyInput;
            }
            body.setYRot(bodyYaw);
            body.setXRot(bodyPitch);
            body.yRotO = bodyYaw;
            body.xRotO = bodyPitch;
        }
        if (minecraft.player != null) {
            minecraft.setCameraEntity(minecraft.player);
        }
        camera = null;
        body = null;
        bodyInput = null;
    }

    private static void place(double x, double y, double z) {
        camera.setPos(x, y, z);
        camera.xo = x;
        camera.yo = y;
        camera.zo = z;
        camera.xOld = x;
        camera.yOld = y;
        camera.zOld = z;
        camera.setYRot(yaw);
        camera.setXRot(pitch);
        camera.yRotO = yaw;
        camera.xRotO = pitch;
    }

    /** Every frame: move the mouse turn onto the camera, then fly it with the movement keys. */
    private static void frame(LevelRenderContext context) {
        try {
            fly(Minecraft.getInstance());
        } catch (RuntimeException | LinkageError error) {
            // An error here would crash the game mid-frame: turn Free Cam off instead.
            broken = true;
            UraniumLog.log("free cam: stopped after an error: " + error);
        }
    }

    private static void fly(Minecraft minecraft) {
        Marker cam = camera;
        LocalPlayer player = body;
        if (cam == null || player == null || player != minecraft.player) {
            return;
        }
        long now = System.nanoTime();
        double seconds = Math.min(0.1, (now - lastFrameNs) / 1e9);
        lastFrameNs = now;

        yaw += player.getYRot() - bodyYaw;
        pitch = Math.max(-90, Math.min(90, pitch + player.getXRot() - bodyPitch));
        player.setYRot(bodyYaw);
        player.setXRot(bodyPitch);
        player.yRotO = bodyYaw;
        player.xRotO = bodyPitch;

        double x = cam.getX();
        double y = cam.getY();
        double z = cam.getZ();
        if (Mc.screen(minecraft) == null) {
            var options = minecraft.options;
            double forward = (options.keyUp.isDown() ? 1 : 0) - (options.keyDown.isDown() ? 1 : 0);
            double strafe = (options.keyLeft.isDown() ? 1 : 0) - (options.keyRight.isDown() ? 1 : 0);
            double up = (options.keyJump.isDown() ? 1 : 0) - (options.keyShift.isDown() ? 1 : 0);
            double length = Math.sqrt(forward * forward + strafe * strafe);
            if (length > 0) {
                forward /= length;
                strafe /= length;
            }
            double step = SPEED.low() * (options.keySprint.isDown() ? 3 : 1) * seconds;
            double radians = Math.toRadians(yaw);
            double sin = Math.sin(radians);
            double cos = Math.cos(radians);
            x += (-sin * forward + cos * strafe) * step;
            z += (cos * forward + sin * strafe) * step;
            y += up * step;
        }
        place(x, y, z);
    }

    static boolean isActive() {
        return camera != null;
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

    static int keyCode() {
        return keyCode;
    }

    static int mouseButton() {
        return mouseButton;
    }

    static void setBinding(int key, int button) {
        keyCode = key;
        mouseButton = button;
    }

    static void bindKeyboard(int key) {
        keyCode = key;
        mouseButton = -1;
        awaitingBinding = false;
        keyWasDown = true; // the press that bound it isn't a toggle
    }

    static void bindMouse(int button) {
        mouseButton = button;
        keyCode = -1;
        awaitingBinding = false;
        keyWasDown = true;
    }

    static boolean isAwaitingBinding() {
        return awaitingBinding;
    }

    static void awaitBinding() {
        awaitingBinding = true;
    }

    static void cancelBinding() {
        awaitingBinding = false;
    }

    static void reset() {
        enabled = false;
        awaitingBinding = false;
        if (camera != null) {
            stop(Minecraft.getInstance());
        }
    }
}
