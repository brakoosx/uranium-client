package app;

import java.util.concurrent.ThreadLocalRandom;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * Drag Click: while you hold the mouse button, it drag-clicks for you: real presses and
 * releases sent down the same input path as your mouse (Uranium's click hooks, the game,
 * and every mod hooked into it, so CPS counters count them). Button picks which: Left
 * (hits), Right (placing, using) or Both, each with its own drag.
 *
 * Like a real drag: each drag runs about half a second, starts around half speed, climbs to
 * its top speed (a new one from CPS for every drag, never under 60% of its max), wobbles a
 * little click to click, and tails off at the end; then a short pause while the finger sets
 * up the next drag. Not in a menu or while using an item (eating, blocking). Left clicks
 * whatever you look at, blocks too, so turn it off to mine.
 */
final class DragClick {
    /** The top speed of a drag; each drag picks one from this range. */
    static final Num CPS = Num.cps(60, 70, 200);
    private static final long DRAG_MIN_MS = 380;
    private static final long DRAG_MAX_MS = 720;
    private static final long GAP_MIN_MS = 40;
    private static final long GAP_MAX_MS = 110;
    /** At most this many clicks in one frame, so a lag spike doesn't dump a burst. */
    private static final int MAX_PER_FRAME = 8;
    private static final String[] BUTTONS = {"Left", "Right", "Both"};
    private static volatile boolean enabled;
    private static volatile int buttons;
    // Which modules took Drag Click's clicks instead of letting the game have them.
    private static final java.util.Map<String, Integer> SWALLOWED = new java.util.TreeMap<>();
    private static boolean sending;
    private static final Drag LEFT = new Drag(GLFW.GLFW_MOUSE_BUTTON_LEFT, "left");
    private static final Drag RIGHT = new Drag(GLFW.GLFW_MOUSE_BUTTON_RIGHT, "right");

    private DragClick() {}

    /** One button's drag: render thread only. */
    private static final class Drag {
        final int button;
        final String name;
        boolean dragging;
        long dragStartMs;
        long dragEndMs;
        long nextClickMs;
        double peak;
        int clicks;
        long heldSinceMs;
        int swung;
        int lastSwingTime = -1;

        Drag(int button, String name) {
            this.button = button;
            this.name = name;
        }

        void update(Minecraft minecraft, boolean wanted, long now) {
            String stop = !wanted || !enabled || minecraft.player == null ? "off"
                    : Mc.screen(minecraft) != null ? "a menu opened"
                    : !Settings.combatAllowed(minecraft) ? "combat off on this server"
                    : minecraft.player.isUsingItem() ? "using an item"
                    : button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && (CrossbowCart.isBusy() || BowCart.isBusy())
                            ? "a cart is going down"
                    : button == GLFW.GLFW_MOUSE_BUTTON_RIGHT && AnchorCrystal.isBusy() ? "anchor or crystal going"
                    : GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), button) != GLFW.GLFW_PRESS
                            ? "let go" : null;
            if (stop != null) {
                if (dragging) {
                    long ms = Math.max(1, now - heldSinceMs);
                    UraniumLog.log(String.format(java.util.Locale.ROOT,
                            "drag click (%s): %d clicks in %d ms (%.0f CPS)%s, stopped: %s%s", name, clicks, ms,
                            clicks * 1000.0 / ms, button == GLFW.GLFW_MOUSE_BUTTON_LEFT
                                    ? ", the game swung " + swung + " times" : "", stop,
                            SWALLOWED.isEmpty() ? "" : ", taken by " + SWALLOWED));
                }
                dragging = false;
                return;
            }
            if (!dragging) {
                dragging = true;
                clicks = 0;
                heldSinceMs = now;
                SWALLOWED.clear();
                swung = 0;
                newDrag(now);
            }
            if (button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
                // A new swing started since last frame: the game took a click.
                int swingTime = minecraft.player.swingTime;
                if (minecraft.player.swinging && swingTime < lastSwingTime) {
                    swung++;
                }
                lastSwingTime = minecraft.player.swinging ? swingTime : Integer.MAX_VALUE;
            }
            for (int sent = 0; sent < MAX_PER_FRAME && now >= nextClickMs; sent++) {
                if (now >= dragEndMs) {
                    // the finger lifts and sets up the next drag
                    long gap = ThreadLocalRandom.current().nextLong(GAP_MIN_MS, GAP_MAX_MS + 1);
                    newDrag(now + gap);
                    return;
                }
                // Up then down again: the button is held, so each click starts from "down".
                sending = true;
                try {
                    if (!InputLoop.sendMouse(minecraft, button, GLFW.GLFW_RELEASE)
                            || !InputLoop.sendMouse(minecraft, button, GLFW.GLFW_PRESS)) {
                        return;
                    }
                } finally {
                    sending = false;
                }
                clicks++;
                nextClickMs += interval(nextClickMs);
            }
            if (now - nextClickMs > 100) {
                nextClickMs = now; // fell behind (a freeze): don't try to catch up
            }
        }

        /** A new drag from this time: its length and top speed. */
        void newDrag(long startMs) {
            ThreadLocalRandom random = ThreadLocalRandom.current();
            dragStartMs = startMs;
            dragEndMs = startMs + random.nextLong(DRAG_MIN_MS, DRAG_MAX_MS + 1);
            int low = CPS.low();
            int high = Math.max(low, CPS.high());
            // Never a near-dead drag: each drag's top speed is at least 60% of the max (and 5 CPS).
            low = Math.max(low, Math.max(5, (int) Math.round(high * 0.6)));
            high = Math.max(low, high);
            peak = low + random.nextDouble() * (high - low);
            nextClickMs = startMs;
        }

        /** The time to the next click, by where in the drag it is. */
        long interval(long atMs) {
            double t = (atMs - dragStartMs) / (double) Math.max(1, dragEndMs - dragStartMs);
            double share;
            if (t < 0.25) {
                share = 0.5 + 0.5 * (t / 0.25); // climbing from half speed
            } else if (t > 0.8) {
                share = 1 - 0.35 * ((t - 0.8) / 0.2); // tailing off
            } else {
                share = 1;
            }
            double cps = peak * share * (0.88 + ThreadLocalRandom.current().nextDouble() * 0.24);
            return Math.max(1, Math.round(1000 / Math.max(1, cps)));
        }
    }

    /** Every frame (HUD) and from the input loop. */
    static void update(Minecraft minecraft) {
        long now = System.nanoTime() / 1_000_000;
        LEFT.update(minecraft, buttons != 1, now);
        RIGHT.update(minecraft, buttons != 0, now);
    }

    /** From Uranium's attack-click hooks: which module took a click (null: the game got it). */
    static void swallowedBy(String module) {
        if (sending && module != null) {
            SWALLOWED.merge(module, 1, Integer::sum);
        }
    }

    /** You're holding left click and Drag Click is sending its clicks. */
    static boolean isDragging() {
        return LEFT.dragging;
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

    static int buttons() {
        return buttons;
    }

    static void setButtons(int value) {
        buttons = Math.floorMod(value, BUTTONS.length);
    }

    static void cycleButtons() {
        setButtons(buttons + 1);
    }

    static String buttonsLabel() {
        return BUTTONS[buttons];
    }

    static void reset() {
        enabled = false;
        LEFT.dragging = false;
        RIGHT.dragging = false;
    }
}
