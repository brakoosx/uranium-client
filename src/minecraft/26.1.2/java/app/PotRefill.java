package app;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import org.lwjgl.glfw.GLFW;

/**
 * Pot Refill: opens your inventory, glides the mouse along your rows of healing pots (top
 * row first, right to left, the way Cart Refill's glide moves: a different curve each
 * trip) and shift-clicks each one into your hotbar, then closes the inventory. It stops
 * when the hotbar is full or the pots run out.
 *
 * On its key, or with Auto on whenever no heal pot is left in your hotbar and the player
 * you last hit isn't on your screen (you turned away from them, or they're gone): it
 * starts straight away. Speed is the wait between
 * clicks. Closing the inventory yourself stops it.
 */
final class PotRefill {
    private enum Step { OPEN, MOVE, CLICK, CLOSE }

    static final Num SPEED = Num.ms(40, 80, 300);
    // After a hit, Auto waits this long before it opens your inventory.
    private static final int CALM_TICKS = 30;
    private static volatile boolean enabled;
    private static volatile boolean auto = true;
    private static volatile int keyCode = -1;
    private static volatile int mouseButton = -1;
    private static volatile boolean awaitingBinding;
    private static volatile boolean requested;
    // Render thread only.
    private static Step step;
    private static final List<Integer> QUEUE = new ArrayList<>();
    private static int target;
    private static long nextMs;
    private static long moveStartMs;
    private static long moveMs;
    private static double fromX;
    private static double fromY;
    private static double toX;
    private static double toY;
    private static double bend;
    private static long lastDoneMs;
    private static int lastHurtTick = -1000;
    private static Field leftPos;
    private static Field topPos;

    private PotRefill() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Called every frame and tick. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.gameMode == null) {
            step = null;
            requested = false;
            return;
        }
        if (player.hurtTime > 0) {
            lastHurtTick = player.tickCount;
        }
        // Who you're fighting: the last player you swung at.
        if (player.swinging && minecraft.crosshairPickEntity instanceof net.minecraft.world.entity.player.Player aimed) {
            lastTarget = aimed;
            lastTargetMs = now();
        }
        if (step != null) {
            run(minecraft, player);
            return;
        }
        // Auto: out of pots in the hotbar, and the one you were fighting isn't on your screen
        // (you turned away, or they're gone): straight away, no waiting.
        boolean want = requested || auto && AutoPot.potSlot(player) < 0 && !targetInView(minecraft, player)
                && !(waitForClear && UraniumHud.enemyWithin(minecraft, player, CLEAR_RANGE.tenths()))
                && now() - lastDoneMs > 300;
        boolean byKey = requested; // your key: right away, no quiet wait
        requested = false;
        if (!want || Mc.screen(minecraft) != null || player.isCreative() || player.isUsingItem()
                || AutoPot.isBusy() || AutoArmor.isBusy() || PotChain.isBusy() || (byKey ? InvGuard.blocked() : InvGuard.restockBlocked("potRefill"))
                || !Settings.combatAllowed(minecraft)) {
            return;
        }
        if (!plan(player)) {
            return;
        }
        Mc.setScreen(minecraft, new InventoryScreen(player));
        step = Step.OPEN;
        nextMs = now(); // the first glide starts on the next frame
        UraniumLog.log("pot refill: " + QUEUE.size() + " pots to move");
    }

    /** The pots to shift-click, top row first and right to left in each row; false if none or no room. */
    private static boolean plan(LocalPlayer player) {
        QUEUE.clear();
        int room = 0;
        for (int slot = 0; slot < 9; slot++) {
            room += player.getInventory().getItem(slot).isEmpty() ? 1 : 0;
        }
        if (room == 0) {
            return false;
        }
        InventoryMenu menu = player.inventoryMenu;
        for (int row = 0; row < 3 && QUEUE.size() < room; row++) {
            for (int col = 8; col >= 0 && QUEUE.size() < room; col--) {
                int index = InventoryMenu.INV_SLOT_START + row * 9 + col;
                if (PvpHud.isHealPot(menu.getSlot(index).getItem())) {
                    QUEUE.add(index);
                }
            }
        }
        return !QUEUE.isEmpty();
    }

    private static void run(Minecraft minecraft, LocalPlayer player) {
        if (!(Mc.screen(minecraft) instanceof InventoryScreen screen)) {
            step = null; // you closed it
            lastDoneMs = now();
            return;
        }
        long now = now();
        if (step == Step.MOVE) {
            glide(minecraft, now);
        }
        if (now < nextMs) {
            return;
        }
        switch (step) {
            case OPEN, CLICK -> {
                if (step == Step.CLICK) {
                    InventoryMenu menu = screen.getMenu();
                    if (menu.getCarried().isEmpty() && PvpHud.isHealPot(menu.getSlot(target).getItem())) {
                        minecraft.gameMode.handleContainerInput(menu.containerId, target, 0,
                                ContainerInput.QUICK_MOVE, player);
                    }
                }
                if (QUEUE.isEmpty() || !hasRoom(player)) {
                    step = Step.CLOSE;
                    nextMs = now + ThreadLocalRandom.current().nextInt(70, 140);
                } else {
                    startGlide(minecraft, screen, QUEUE.remove(0), now);
                }
            }
            case MOVE -> {
                step = Step.CLICK;
                nextMs = now + SPEED.pick();
            }
            case CLOSE -> {
                screen.onClose();
                step = null;
                lastDoneMs = now;
                SpearDash.setStatus("Pots refilled");
            }
        }
    }

    private static net.minecraft.world.entity.player.Player lastTarget;
    private static long lastTargetMs;
    private static final long TARGET_KEEP_MS = 15_000;

    /** The player you last swung at is alive, near, and inside your view (the game's FOV). */
    private static boolean targetInView(Minecraft minecraft, LocalPlayer player) {
        net.minecraft.world.entity.player.Player other = lastTarget;
        if (other == null || other.isRemoved() || !other.isAlive() || now() - lastTargetMs > TARGET_KEEP_MS
                || player.distanceTo(other) > 32) {
            return false;
        }
        net.minecraft.world.phys.Vec3 to = other.getBoundingBox().getCenter().subtract(player.getEyePosition());
        double yaw = Math.toDegrees(Math.atan2(-to.x, to.z));
        double pitch = -Math.toDegrees(Math.atan2(to.y, Math.hypot(to.x, to.z)));
        double vertical = minecraft.options.fov().get();
        double aspect = minecraft.getWindow().getWidth() / (double) Math.max(1, minecraft.getWindow().getHeight());
        double horizontal = Math.toDegrees(2 * Math.atan(Math.tan(Math.toRadians(vertical / 2)) * aspect));
        double dYaw = Math.abs(net.minecraft.util.Mth.wrapDegrees(yaw - player.getYRot()));
        double dPitch = Math.abs(pitch - player.getXRot());
        return dYaw <= horizontal / 2 + 5 && dPitch <= vertical / 2 + 5;
    }

    private static boolean hasRoom(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) {
                return true;
            }
        }
        return false;
    }

    /** Starts the mouse toward the middle of this slot, on a slightly bowed line. */
    private static void startGlide(Minecraft minecraft, AbstractContainerScreen<?> screen, int index, long now) {
        target = index;
        Slot slot = screen.getMenu().getSlot(index);
        double scaleX = minecraft.getWindow().getScreenWidth() / (double) minecraft.getWindow().getGuiScaledWidth();
        double scaleY = minecraft.getWindow().getScreenHeight() / (double) minecraft.getWindow().getGuiScaledHeight();
        ThreadLocalRandom random = ThreadLocalRandom.current();
        toX = (left(screen) + slot.x + 8 + random.nextDouble(-3, 3)) * scaleX;
        toY = (top(screen) + slot.y + 8 + random.nextDouble(-3, 3)) * scaleY;
        double[] x = new double[1];
        double[] y = new double[1];
        GLFW.glfwGetCursorPos(minecraft.getWindow().handle(), x, y);
        fromX = x[0];
        fromY = y[0];
        double distance = Math.hypot(toX - fromX, toY - fromY);
        moveMs = Math.round((60 + 0.2 * distance) * random.nextDouble(0.85, 1.2));
        bend = distance * random.nextDouble(0.03, 0.12) * (random.nextBoolean() ? 1 : -1);
        moveStartMs = now;
        step = Step.MOVE;
        nextMs = now + moveMs;
    }

    /** Slow start, fast middle, slow end. */
    private static void glide(Minecraft minecraft, long now) {
        double t = Math.min(1.0, (now - moveStartMs) / (double) Math.max(1, moveMs));
        double s = t * t * t * (10 + t * (-15 + 6 * t));
        double dx = toX - fromX;
        double dy = toY - fromY;
        double length = Math.max(1, Math.hypot(dx, dy));
        double side = bend * Math.sin(Math.PI * s);
        GLFW.glfwSetCursorPos(minecraft.getWindow().handle(), fromX + dx * s - dy / length * side,
                fromY + dy * s + dx / length * side);
    }

    private static int left(AbstractContainerScreen<?> screen) {
        try {
            if (leftPos == null) {
                leftPos = AbstractContainerScreen.class.getDeclaredField("leftPos");
                leftPos.setAccessible(true);
            }
            return leftPos.getInt(screen);
        } catch (ReflectiveOperationException error) {
            return (screen.width - 176) / 2;
        }
    }

    private static int top(AbstractContainerScreen<?> screen) {
        try {
            if (topPos == null) {
                topPos = AbstractContainerScreen.class.getDeclaredField("topPos");
                topPos.setAccessible(true);
            }
            return topPos.getInt(screen);
        } catch (ReflectiveOperationException error) {
            return (screen.height - 166) / 2;
        }
    }

    // Wait for clear: Auto only refills with no enemy within Clear range.
    private static volatile boolean waitForClear = true;
    static final Num CLEAR_RANGE = Num.tenths(6.0, 16.0, " blocks");

    static boolean isWaitForClear() {
        return waitForClear;
    }

    static void setWaitForClear(boolean on) {
        waitForClear = on;
    }

    static void toggleWaitForClear() {
        waitForClear = !waitForClear;
    }

    static boolean isBusy() {
        return step != null;
    }

    /** Its key: refill now. True if the press is used. */
    static boolean activate(Minecraft minecraft) {
        if (!enabled) {
            return false;
        }
        requested = true;
        return true;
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

    static boolean isAuto() {
        return auto;
    }

    static void setAuto(boolean on) {
        auto = on;
    }

    static void toggleAuto() {
        auto = !auto;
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
        keyCode = key == 256 ? -1 : key;
        mouseButton = -1;
        awaitingBinding = false;
    }

    static void bindMouse(int button) {
        mouseButton = button;
        keyCode = -1;
        awaitingBinding = false;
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
        step = null;
    }
}
