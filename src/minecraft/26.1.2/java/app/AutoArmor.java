package app;

import java.lang.reflect.Field;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.equipment.Equippable;
import org.lwjgl.glfw.GLFW;

/**
 * Auto Armor: when one of your armor pieces breaks (the slot goes empty) it opens your
 * inventory, glides the mouse to the best spare for that slot and shift-clicks it on, then
 * closes the inventory. Swap worn: a piece under Worn durability is taken off first (shift-
 * clicked into your inventory) and the best spare goes on, if you have a spare at all.
 * "Best" counts armor, toughness and Protection. Wait for clear holds it while an enemy is
 * within Clear range. Closing the inventory yourself stops it.
 */
final class AutoArmor {
    private enum Step { OPEN, MOVE, CLICK, CLOSE }

    private static final EquipmentSlot[] SLOTS = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
        EquipmentSlot.FEET};
    static final Num SPEED = Num.ms(40, 80, 300);
    static final Num WORN = Num.percent(10);
    static final Num CLEAR_RANGE = Num.tenths(6.0, 16.0, " blocks");
    private static volatile boolean enabled;
    private static volatile boolean swapWorn = true;
    private static volatile boolean waitForClear;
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
    private static Field leftPos;
    private static Field topPos;

    private AutoArmor() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Called every frame and tick. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.gameMode == null) {
            step = null;
            return;
        }
        if (step != null) {
            run(minecraft, player);
            return;
        }
        if (now() - lastDoneMs < 1000 || Mc.screen(minecraft) != null || player.isCreative() || player.isUsingItem()
                || AutoPot.isBusy() || PotRefill.isBusy() || PotChain.isBusy() || InvGuard.restockBlocked("autoArmor")
                || !Settings.combatAllowed(minecraft)
                || waitForClear && UraniumHud.enemyWithin(minecraft, player, CLEAR_RANGE.tenths())) {
            return;
        }
        if (!plan(player)) {
            return;
        }
        Mc.setScreen(minecraft, new InventoryScreen(player));
        step = Step.OPEN;
        nextMs = now();
        UraniumLog.log("auto armor: " + QUEUE.size() + " clicks to fix your armor");
    }

    /** The shift-clicks needed (menu slots), in order; false if nothing to do. */
    private static boolean plan(LocalPlayer player) {
        QUEUE.clear();
        InventoryMenu menu = player.inventoryMenu;
        for (int i = 0; i < SLOTS.length; i++) {
            EquipmentSlot slot = SLOTS[i];
            ItemStack worn = player.getItemBySlot(slot);
            boolean needs = worn.isEmpty() || swapWorn && isWorn(worn);
            if (!needs) {
                continue;
            }
            int spare = bestSpare(menu, slot, worn.isEmpty() ? -1 : score(worn) - 0.01);
            if (spare < 0) {
                continue;
            }
            if (!worn.isEmpty()) {
                if (!hasRoom(menu)) {
                    continue; // nowhere to put the worn piece
                }
                QUEUE.add(InventoryMenu.ARMOR_SLOT_START + i); // take the worn one off first
            }
            QUEUE.add(spare);
        }
        return !QUEUE.isEmpty();
    }

    private static boolean isWorn(ItemStack stack) {
        return stack.isDamageableItem() && stack.getMaxDamage() > 0
                && (stack.getMaxDamage() - stack.getDamageValue()) * 100.0 / stack.getMaxDamage() < WORN.low();
    }

    /** The best piece for this slot in your inventory or hotbar (a menu index), better than floor; -1 if none. */
    private static int bestSpare(InventoryMenu menu, EquipmentSlot slot, double floor) {
        int best = -1;
        double bestScore = floor;
        for (int index = InventoryMenu.INV_SLOT_START; index < InventoryMenu.USE_ROW_SLOT_END; index++) {
            ItemStack stack = menu.getSlot(index).getItem();
            Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
            if (equippable == null || equippable.slot() != slot || isWorn(stack)) {
                continue;
            }
            double s = score(stack);
            if (s > bestScore) {
                bestScore = s;
                best = index;
            }
        }
        return best;
    }

    /** Armor plus toughness plus a point a level of Protection. */
    private static double score(ItemStack stack) {
        double[] total = {0};
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        if (equippable == null) {
            return 0;
        }
        stack.forEachModifier(equippable.slot(), (attribute, modifier) -> {
            if (attribute.is(Attributes.ARMOR) || attribute.is(Attributes.ARMOR_TOUGHNESS)) {
                total[0] += modifier.amount();
            }
        });
        return total[0] + MaceSwap.enchantmentLevel(stack, Enchantments.PROTECTION);
    }

    private static boolean hasRoom(InventoryMenu menu) {
        for (int index = InventoryMenu.INV_SLOT_START; index < InventoryMenu.USE_ROW_SLOT_END; index++) {
            if (menu.getSlot(index).getItem().isEmpty()) {
                return true;
            }
        }
        return false;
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
                    if (menu.getCarried().isEmpty() && !menu.getSlot(target).getItem().isEmpty()) {
                        minecraft.gameMode.handleContainerInput(menu.containerId, target, 0,
                                ContainerInput.QUICK_MOVE, player);
                    }
                }
                if (QUEUE.isEmpty()) {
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
                SpearDash.setStatus("Armor fixed");
            }
        }
    }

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

    static boolean isSwapWorn() {
        return swapWorn;
    }

    static void setSwapWorn(boolean on) {
        swapWorn = on;
    }

    static void toggleSwapWorn() {
        swapWorn = !swapWorn;
    }

    static boolean isWaitForClear() {
        return waitForClear;
    }

    static void setWaitForClear(boolean on) {
        waitForClear = on;
    }

    static void toggleWaitForClear() {
        waitForClear = !waitForClear;
    }

    static void reset() {
        enabled = false;
        step = null;
    }
}
