package app;

import java.lang.reflect.Field;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.CrossbowItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import org.lwjgl.glfw.GLFW;

/**
 * Inventory crossbow, for Crossbow Cart (High Tier): uses a crossbow in your inventory as
 * a second one.
 * - After a shot: your hotbar crossbow is empty and a loaded one is in your inventory, so
 *   it opens your inventory, glides to the loaded one and presses that hotbar slot's
 *   number key: the loaded one comes to your hotbar, the empty one goes where it was. Your
 *   next cart has a loaded crossbow straight away.
 * - When it's quiet (no shot for a few seconds, nothing going on): your hotbar crossbow is
 *   loaded but the one in your inventory is empty, so the two swap and Auto reload loads
 *   the empty one in your hotbar. Afterwards both are loaded.
 * Closing the inventory yourself stops it.
 */
final class InvCrossbow {
    private enum Step { OPEN, MOVE, SWAP, CLOSE }

    private static final long QUIET_MS = 3000;
    private static volatile boolean enabled = true;
    // Render thread only.
    private static Step step;
    private static int fromIndex;
    private static int toHotbar;
    private static long nextMs;
    private static long moveStartMs;
    private static long moveMs;
    private static double fromX;
    private static double fromY;
    private static double toX;
    private static double toY;
    private static double bend;
    private static long handledShotMs;
    private static long lastDoneMs;
    private static Field leftPos;
    private static Field topPos;

    private InvCrossbow() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Called every frame and tick. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.gameMode == null || !enabled || !CrossbowCart.isEnabled()) {
            step = null;
            return;
        }
        if (step != null) {
            run(minecraft, player);
            return;
        }
        long now = now();
        if (Mc.screen(minecraft) != null || player.isUsingItem() || player.isCreative() || now - lastDoneMs < 800
                || CrossbowCart.isBusy() || BowCart.isBusy() || CrossbowReload.isBusy() || CartRefill.isBusy()
                || InvGuard.blocked()
                || AntiCart.isBusy() || !Settings.combatAllowed(minecraft)) {
            return;
        }
        int hotbar = hotbarCrossbow(player);
        if (hotbar < 0) {
            return;
        }
        boolean hotbarLoaded = CrossbowItem.isCharged(player.getInventory().getItem(hotbar));
        long shot = CrossbowCart.lastShotMs();
        if (shot > handledShotMs && !hotbarLoaded) {
            // Right after a shot: the loaded one from the inventory comes in.
            handledShotMs = shot;
            int loaded = inventoryCrossbow(player, true);
            if (loaded >= 0) {
                start(minecraft, player, loaded, hotbar, "after the shot, the loaded inventory crossbow comes in");
            }
            return;
        }
        if (now - shot > QUIET_MS && hotbarLoaded && CrossbowCart.isAutoReload() && !InvGuard.restockBlocked("invCrossbow")
                && !WTap.physicallyDown(minecraft, minecraft.options.keyAttack)
                && !WTap.physicallyDown(minecraft, minecraft.options.keyUse)) {
            // Quiet: the empty one comes to the hotbar so Auto reload can load it.
            int empty = inventoryCrossbow(player, false);
            if (empty >= 0 && !player.getProjectile(menuStack(player, empty)).isEmpty()) {
                start(minecraft, player, empty, hotbar, "quiet, the empty inventory crossbow comes in to be loaded");
            }
        }
    }

    private static ItemStack menuStack(LocalPlayer player, int index) {
        return player.inventoryMenu.getSlot(index).getItem();
    }

    private static void start(Minecraft minecraft, LocalPlayer player, int index, int hotbar, String why) {
        fromIndex = index;
        toHotbar = hotbar;
        Mc.setScreen(minecraft, new InventoryScreen(player));
        step = Step.OPEN;
        nextMs = now() + ThreadLocalRandom.current().nextInt(40, 90);
        UraniumLog.log("inventory crossbow: " + why + " (hotbar " + (hotbar + 1) + ")");
    }

    /** The hotbar crossbow to swap with (the selected one first); -1 if none. */
    private static int hotbarCrossbow(LocalPlayer player) {
        int selected = player.getInventory().getSelectedSlot();
        if (player.getInventory().getItem(selected).is(Items.CROSSBOW)) {
            return selected;
        }
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().getItem(slot).is(Items.CROSSBOW)) {
                return slot;
            }
        }
        return -1;
    }

    /** A crossbow in the main inventory (menu index), loaded or empty as asked; -1 if none. */
    private static int inventoryCrossbow(LocalPlayer player, boolean loaded) {
        for (int index = InventoryMenu.INV_SLOT_START; index < InventoryMenu.INV_SLOT_END; index++) {
            ItemStack stack = menuStack(player, index);
            if (stack.is(Items.CROSSBOW) && CrossbowItem.isCharged(stack) == loaded) {
                return index;
            }
        }
        return -1;
    }

    private static void run(Minecraft minecraft, LocalPlayer player) {
        if (!(Mc.screen(minecraft) instanceof InventoryScreen screen)) {
            step = null;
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
            case OPEN -> startGlide(minecraft, screen, now);
            case MOVE -> {
                step = Step.SWAP;
                nextMs = now + ThreadLocalRandom.current().nextInt(30, 70);
            }
            case SWAP -> {
                InventoryMenu menu = screen.getMenu();
                if (menu.getCarried().isEmpty() && menu.getSlot(fromIndex).getItem().is(Items.CROSSBOW)) {
                    // The hotbar slot's number key over it: the two crossbows swap places.
                    minecraft.gameMode.handleContainerInput(menu.containerId, fromIndex, toHotbar,
                            ContainerInput.SWAP, player);
                }
                step = Step.CLOSE;
                nextMs = now + ThreadLocalRandom.current().nextInt(50, 110);
            }
            case CLOSE -> {
                screen.onClose();
                step = null;
                lastDoneMs = now;
            }
        }
    }

    private static void startGlide(Minecraft minecraft, AbstractContainerScreen<?> screen, long now) {
        Slot slot = screen.getMenu().getSlot(fromIndex);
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
        moveMs = Math.round((70 + 0.2 * distance) * random.nextDouble(0.85, 1.2));
        bend = distance * random.nextDouble(0.03, 0.12) * (random.nextBoolean() ? 1 : -1);
        moveStartMs = now;
        step = Step.MOVE;
        nextMs = now + moveMs;
    }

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

    static boolean isBusy() {
        return step != null;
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
        step = null;
    }
}
