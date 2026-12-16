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
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import org.lwjgl.glfw.GLFW;

/**
 * Auto Buff (Combat): you look straight down (or up) and throw a splash pot yourself, and it
 * carries on for you, one buff at a time, for every effect you don't have yet:
 * - that pot is in your hotbar: it's thrown the same way (your look isn't touched);
 * - it's only in your inventory: your inventory opens, the mouse glides over to it (a
 *   curved path, a different one each time), shift-clicks it into your hotbar, the
 *   inventory closes, and it's thrown;
 * and on to the next, Gap apart. Afterwards you're back on the slot you had before your
 * first pot. Bad pots (Slowness, Poison, Weakness, Harming) are never thrown; healing only
 * if you're missing at least 2 hearts. Closing the inventory yourself stops it.
 */
final class PotChain {
    private enum Step { PICK, OPEN, MOVE, CLICK, CLOSE, THROW }

    private static final float STEEP = 60.0F;
    static final Num GAP = Num.ms(100, 180, 600);
    private static volatile boolean enabled;
    // Render thread only.
    private static int lastSlot = -1;
    private static int lastCount;
    private static boolean lastWasPot;
    private static long usedMs = -10_000;
    private static int homeSlot = -1;
    private static Step step;
    private static final List<String> DONE = new ArrayList<>();
    private static int fromIndex;
    private static long nextMs;
    private static long moveStartMs;
    private static long moveMs;
    private static double fromX;
    private static double fromY;
    private static double toX;
    private static double toY;
    private static double bend;
    private static int rounds;
    private static Field leftPos;
    private static Field topPos;

    private PotChain() {}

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
        int slot = player.getInventory().getSelectedSlot();
        ItemStack held = player.getMainHandItem();
        if (WTap.physicallyDown(minecraft, minecraft.options.keyUse)) {
            usedMs = now(); // a quick click is often let go before the pot leaves your hand
        }
        if (step != null) {
            run(minecraft, player);
            remember(slot, player.getMainHandItem());
            return;
        }
        if (!held.is(Items.SPLASH_POTION)) {
            homeSlot = slot;
        }
        boolean threw = slot == lastSlot && lastWasPot && lastCount > 0 && held.getCount() < lastCount
                && now() - usedMs < 300 && Math.abs(player.getXRot()) >= STEEP;
        String thrownKind = lastKind;
        remember(slot, held);
        if (!threw || Mc.screen(minecraft) != null || !Settings.combatAllowed(minecraft) || AutoPot.isBusy()) {
            return;
        }
        DONE.clear();
        if (thrownKind != null) {
            DONE.add(thrownKind); // yours is on its way: not another of the same
        }
        rounds = 0;
        step = Step.PICK;
        nextMs = now() + GAP.pick();
        UraniumLog.log("auto buff: you threw a pot looking " + (player.getXRot() > 0 ? "down" : "up")
                + ", carrying on");
    }

    private static void remember(int slot, ItemStack held) {
        lastSlot = slot;
        lastCount = held.getCount();
        lastWasPot = held.is(Items.SPLASH_POTION);
        lastKind = kind(held);
    }

    private static String lastKind;

    /** The effect a splash pot is for (heal for healing), or null. */
    private static String kind(ItemStack stack) {
        PotionContents contents = stack.is(Items.SPLASH_POTION) ? stack.get(DataComponents.POTION_CONTENTS) : null;
        if (contents == null) {
            return null;
        }
        for (MobEffectInstance effect : contents.getAllEffects()) {
            return effect.getEffect().equals(MobEffects.INSTANT_HEALTH) ? "heal" : effect.getEffect().getRegisteredName();
        }
        return null;
    }

    /** What this pot gives that's worth throwing now, or null (bad, already have it, done). */
    private static String wanted(LocalPlayer player, ItemStack stack) {
        if (!stack.is(Items.SPLASH_POTION)) {
            return null;
        }
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        if (contents == null) {
            return null;
        }
        String key = null;
        for (MobEffectInstance effect : contents.getAllEffects()) {
            var type = effect.getEffect();
            if (type.equals(MobEffects.SLOWNESS) || type.equals(MobEffects.POISON)
                    || type.equals(MobEffects.WEAKNESS) || type.equals(MobEffects.INSTANT_DAMAGE)) {
                return null;
            }
            if (type.equals(MobEffects.INSTANT_HEALTH)) {
                if (player.getMaxHealth() - player.getHealth() >= 4) {
                    key = "heal";
                }
            } else if (!player.hasEffect(type)) {
                key = type.getRegisteredName();
            }
        }
        return key == null || DONE.contains(key) ? null : key;
    }

    private static void run(Minecraft minecraft, LocalPlayer player) {
        long now = now();
        if (step == Step.MOVE) {
            glide(minecraft, now);
        }
        if (now < nextMs) {
            return;
        }
        switch (step) {
            case PICK -> pick(minecraft, player, now);
            case OPEN -> {
                if (!(Mc.screen(minecraft) instanceof InventoryScreen screen)) {
                    stop("the inventory closed");
                    return;
                }
                startGlide(minecraft, screen, now);
            }
            case MOVE -> {
                step = Step.CLICK;
                nextMs = now + ThreadLocalRandom.current().nextInt(40, 90);
            }
            case CLICK -> {
                if (!(Mc.screen(minecraft) instanceof InventoryScreen screen)) {
                    stop("the inventory closed");
                    return;
                }
                InventoryMenu menu = screen.getMenu();
                if (menu.getCarried().isEmpty() && menu.getSlot(fromIndex).getItem().is(Items.SPLASH_POTION)) {
                    minecraft.gameMode.handleContainerInput(menu.containerId, fromIndex, 0, ContainerInput.QUICK_MOVE,
                            player);
                }
                step = Step.CLOSE;
                nextMs = now + ThreadLocalRandom.current().nextInt(60, 120);
            }
            case CLOSE -> {
                if (Mc.screen(minecraft) instanceof InventoryScreen screen) {
                    screen.onClose();
                }
                step = Step.THROW;
                nextMs = now + ThreadLocalRandom.current().nextInt(60, 110);
            }
            case THROW -> {
                step = Step.PICK; // the pot is in your hotbar now: the next pick throws it
                nextMs = now;
            }
        }
    }

    /** The next buff: thrown from your hotbar, or fetched from your inventory first. */
    private static void pick(Minecraft minecraft, LocalPlayer player, long now) {
        if (Mc.screen(minecraft) != null || AutoPot.isBusy()) {
            nextMs = now + 20;
            return;
        }
        if (++rounds > 16) {
            stop("done");
            return;
        }
        for (int slot = 0; slot < 9; slot++) {
            String key = wanted(player, player.getInventory().getItem(slot));
            if (key != null) {
                int back = homeSlot >= 0 ? homeSlot : player.getInventory().getSelectedSlot();
                if (AutoPot.throwFrom(minecraft, slot, back, false)) {
                    DONE.add(key);
                    UraniumLog.log("auto buff: threw " + key + " from hotbar " + (slot + 1));
                    nextMs = now + GAP.pick();
                } else {
                    nextMs = now + 20;
                }
                return;
            }
        }
        if (!hasRoom(player)) {
            stop("no free hotbar slot for the next pot");
            return;
        }
        for (int index = InventoryMenu.INV_SLOT_START; index < InventoryMenu.INV_SLOT_END; index++) {
            if (wanted(player, player.inventoryMenu.getSlot(index).getItem()) != null) {
                if (InvGuard.blocked()) {
                    rounds--; // another module is in your inventory: wait for it
                    nextMs = now + 50;
                    return;
                }
                fromIndex = index;
                Mc.setScreen(minecraft, new InventoryScreen(player));
                step = Step.OPEN;
                nextMs = now + ThreadLocalRandom.current().nextInt(50, 100);
                return;
            }
        }
        stop("every buff is on");
    }

    private static void stop(String why) {
        step = null;
        UraniumLog.log("auto buff: stopped, " + why);
    }

    private static boolean hasRoom(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().getItem(slot).isEmpty()) {
                return true;
            }
        }
        return false;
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
        moveMs = Math.round((80 + 0.22 * distance) * random.nextDouble(0.85, 1.2));
        bend = distance * random.nextDouble(0.04, 0.14) * (random.nextBoolean() ? 1 : -1);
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

    /** Your inventory is open for a pot right now. */
    static boolean isFetching() {
        return step == Step.OPEN || step == Step.MOVE || step == Step.CLICK || step == Step.CLOSE;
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
        step = null;
    }
}
