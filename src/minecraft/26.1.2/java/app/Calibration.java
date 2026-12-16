package app;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.network.chat.Component;

/**
 * Calibration: a few seconds after you join a server it checks your connection (ping, how
 * much it jumps around, the server's brand) and shows the result in a popup like an
 * advancement. If your ping is over Max ping, or jumps around a lot, the Cart and Mace
 * categories are hidden from the menu for that server, because their timing won't land.
 * Run again re-checks; Show all brings everything back.
 */
final class Calibration {
    private static final int SAMPLES = 6;
    private static final long SAMPLE_MS = 1000;
    private static final Set<String> LAG_SENSITIVE = Set.of("Cart", "Mace");
    static final Num MAX_PING = Num.value(150, 400, 10, " ms");
    private static volatile boolean enabled = true;
    private static volatile boolean showAll;
    // Render thread only.
    private static String server;
    private static final List<Integer> PINGS = new ArrayList<>();
    private static long nextSampleMs;
    private static boolean done;
    private static boolean laggy;

    private Calibration() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        if (minecraft.player == null || minecraft.getConnection() == null) {
            server = null;
            return;
        }
        String here = Settings.currentServer(minecraft);
        if (!here.equals(server)) {
            server = here;
            restart();
        }
        if (!enabled || done || now() < nextSampleMs) {
            return;
        }
        int ping = AutoStun.pingMs(minecraft);
        if (ping > 0 || minecraft.hasSingleplayerServer()) {
            PINGS.add(ping);
        }
        nextSampleMs = now() + SAMPLE_MS;
        if (PINGS.size() >= SAMPLES) {
            finish(minecraft);
        }
    }

    private static void restart() {
        PINGS.clear();
        done = false;
        laggy = false;
        nextSampleMs = now() + 3000; // let the server send your ping first
    }

    private static void finish(Minecraft minecraft) {
        done = true;
        int sum = 0;
        int low = Integer.MAX_VALUE;
        int high = 0;
        for (int ping : PINGS) {
            sum += ping;
            low = Math.min(low, ping);
            high = Math.max(high, ping);
        }
        int average = PINGS.isEmpty() ? 0 : sum / PINGS.size();
        int jumps = PINGS.isEmpty() ? 0 : high - low;
        laggy = average > MAX_PING.low() || jumps > 80;
        String brand = minecraft.getConnection().serverBrand();
        String title = laggy ? "Laggy connection" : "Connection good";
        String steady = jumps <= 20 ? "steady" : jumps <= 80 ? "a bit jumpy" : "very jumpy";
        String message = average + " ms ping, " + steady
                + (brand == null || brand.isBlank() ? "" : ", " + brand)
                + (laggy && !showAll ? ". Hid Cart and Mace." : ".");
        SystemToast toast = SystemToast.multiline(minecraft, SystemToast.SystemToastId.PERIODIC_NOTIFICATION,
                Component.literal(title), Component.literal(message));
        minecraft.getToastManager().addToast(toast);
        UraniumLog.log("calibration: " + server + ", " + average + " ms average, " + low + "-" + high
                + " ms, brand " + brand + (laggy ? ", hid Cart and Mace" : ""));
    }

    /** False for a category the calibration hid on this server. */
    static boolean shows(String category) {
        return !enabled || showAll || !laggy || !LAG_SENSITIVE.contains(category);
    }

    static void runAgain() {
        restart();
        nextSampleMs = now();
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

    static boolean isShowAll() {
        return showAll;
    }

    static void setShowAll(boolean on) {
        showAll = on;
    }

    static void toggleShowAll() {
        showAll = !showAll;
    }
}
