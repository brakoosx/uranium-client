package app;

import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import org.lwjgl.glfw.GLFW;

/**
 * Fast Use: while you hold right click, it right-clicks for you, fast. Holding right click
 * only uses an item every 4 ticks (the game's use delay); separate clicks are each used at
 * once, like spam-clicking by hand. So blocks, wind charges, snowballs, eggs, XP bottles and
 * the like go out as fast as the clicks come.
 *
 * Real right-button presses and releases, sent down the same path as your mouse (so CPS
 * counters count them). Every gap between clicks is different: picked from the CPS range,
 * with a little wobble, and now and then a short hitch like a finger resetting.
 *
 * Not for items you hold down to use (food, potions, bows, crossbows, shields, tridents,
 * spyglasses): a click would only restart them. Not in menus.
 */
final class FastUse {
    /** How fast it clicks; each gap is picked from this range. */
    static final Num CPS = Num.cps(14, 22, 40);
    /** About one click in this many waits a bit longer, like a finger resetting. */
    private static final int HITCH_EVERY = 9;
    private static final int MAX_PER_FRAME = 4;
    private static volatile boolean enabled;
    // Render thread only.
    private static boolean clicking;
    private static long nextClickMs;
    private static int clicks;
    private static long startMs;
    private static boolean sending;

    private FastUse() {}

    /** Every frame (HUD) and from the input loop. */
    static void update(Minecraft minecraft) {
        long now = System.nanoTime() / 1_000_000;
        LocalPlayer player = minecraft.player;
        boolean held = enabled && player != null && Mc.screen(minecraft) == null && !player.isUsingItem()
                && GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), GLFW.GLFW_MOUSE_BUTTON_RIGHT) == GLFW.GLFW_PRESS
                && !CrossbowCart.isBusy() && !BowCart.isBusy() && !AnchorCrystal.isBusy() // let a cart lay its own rails, no double clicks
                && quickUse(player);
        if (!held) {
            if (clicking) {
                long ms = Math.max(1, now - startMs);
                UraniumLog.log(String.format(java.util.Locale.ROOT, "fast use: %d clicks in %d ms (%.0f CPS)",
                        clicks, ms, clicks * 1000.0 / ms));
            }
            clicking = false;
            return;
        }
        if (!clicking) {
            clicking = true;
            clicks = 0;
            startMs = now;
            nextClickMs = now + gap(); // your own press already used it once
        }
        for (int sent = 0; sent < MAX_PER_FRAME && now >= nextClickMs; sent++) {
            sending = true;
            try {
                // Up then down again: the button is held, so each click starts from "down".
                if (!InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_RELEASE)
                        || !InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_RIGHT, GLFW.GLFW_PRESS)) {
                    return;
                }
            } finally {
                sending = false;
            }
            clicks++;
            nextClickMs += gap();
        }
        if (now - nextClickMs > 100) {
            nextClickMs = now; // fell behind (a freeze): don't burst to catch up
        }
    }

    /** True while Fast Use itself is sending a click (so other modules can tell it apart). */
    static boolean isSending() {
        return sending;
    }

    /** Whether what you hold is used in one click (not held down like food or a bow). */
    private static boolean quickUse(LocalPlayer player) {
        for (InteractionHand hand : InteractionHand.values()) {
            ItemStack stack = player.getItemInHand(hand);
            if (!stack.isEmpty() && stack.getUseDuration(player) > 0) {
                return false;
            }
        }
        return !player.getMainHandItem().isEmpty() || !player.getOffhandItem().isEmpty();
    }

    /** The wait before the next click: a fresh speed from CPS, wobbled, now and then a hitch. */
    private static long gap() {
        ThreadLocalRandom random = ThreadLocalRandom.current();
        int low = Math.max(1, CPS.low());
        int high = Math.max(low, CPS.high());
        double cps = low + random.nextDouble() * (high - low);
        double ms = 1000 / cps * (0.85 + random.nextDouble() * 0.3);
        if (random.nextInt(HITCH_EVERY) == 0) {
            ms += 40 + random.nextInt(60);
        }
        return Math.max(1, Math.round(ms));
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
        clicking = false;
    }
}
