package app;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.player.Player;

/**
 * Base Guard:
 * - Alarm: a player who isn't your friend walks into your base zone (set where you stand,
 *   per server and dimension): a ping, a chat line and a log line, once a minute per player.
 * - Guard mode: a stranger comes within its range of you and you're logged out, with who and
 *   how far on the disconnect screen. Auto Reconnect won't bring you back after that.
 * 5 s grace after joining or changing dimension. Only knows players the server shows you.
 */
final class BaseGuard {
    static final Num RADIUS = Num.value(64, 256, 8, " blocks");
    static final Num GUARD_RANGE = Num.value(32, 128, 4, " blocks");
    private static final long GRACE_MS = 5000;
    private static final long REPEAT_MS = 60_000;
    private static volatile boolean enabled;
    private static volatile boolean alarm = true;
    private static volatile boolean guard;
    // "server|dimension|x|y|z", or "".
    private static volatile String base = "";
    // Read by Auto Reconnect: the last logout was ours, so don't go back.
    static volatile boolean loggedOutByGuard;
    // Render thread only.
    private static final Map<String, Long> LAST_ALARM = new HashMap<>();
    private static ClientLevel lastLevel;
    private static long graceUntil;

    private BaseGuard() {}

    static void update(Minecraft minecraft) {
        ClientLevel level = minecraft.level;
        LocalPlayer player = minecraft.player;
        if (level == null || player == null) {
            lastLevel = null;
            return;
        }
        long now = System.currentTimeMillis();
        if (level != lastLevel) {
            lastLevel = level;
            graceUntil = now + GRACE_MS;
            loggedOutByGuard = false; // you're back in a world
            LAST_ALARM.clear();
        }
        if (!enabled || now < graceUntil) {
            return;
        }
        double[] home = home(minecraft);
        for (Player other : level.players()) {
            if (other == player || other.isSpectator() || UraniumHud.isFriend(other)) {
                continue;
            }
            String name = other.getName().getString();
            double distance = other.distanceTo(player);
            if (guard && distance <= GUARD_RANGE.low()) {
                logOut(minecraft, name, distance);
                return;
            }
            if (alarm && home != null) {
                double dx = other.getX() - home[0];
                double dy = other.getY() - home[1];
                double dz = other.getZ() - home[2];
                if (dx * dx + dy * dy + dz * dz <= (double) RADIUS.low() * RADIUS.low()) {
                    Long last = LAST_ALARM.get(name);
                    if (last == null || now - last > REPEAT_MS) {
                        LAST_ALARM.put(name, now);
                        String text = name + " is in your base zone (" + (int) other.getX() + " " + (int) other.getY()
                                + " " + (int) other.getZ() + ")";
                        SpearDash.setStatus(text);
                        HuntFiles.tell(minecraft, "§c" + text);
                        HuntFiles.ping(minecraft, 0.5F);
                        UraniumLog.log("base guard: " + text);
                    }
                }
            }
        }
    }

    private static void logOut(Minecraft minecraft, String name, double distance) {
        ClientPacketListener connection = minecraft.getConnection();
        if (connection == null) {
            return;
        }
        loggedOutByGuard = true;
        String text = "Base Guard logged you out: " + name + " came within " + (int) distance + " blocks";
        UraniumLog.log("base guard: " + text);
        connection.getConnection().disconnect(Component.literal(text));
    }

    /** Your base here (this server and dimension), or null. */
    private static double[] home(Minecraft minecraft) {
        String key = HuntFiles.key(minecraft);
        String saved = base;
        if (key.isEmpty() || !saved.startsWith(key + "|")) {
            return null;
        }
        String[] xyz = saved.substring(key.length() + 1).split("\\|");
        try {
            return new double[] {Double.parseDouble(xyz[0]), Double.parseDouble(xyz[1]), Double.parseDouble(xyz[2])};
        } catch (RuntimeException bad) {
            return null;
        }
    }

    static void setBaseHere(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        base = HuntFiles.key(minecraft) + "|" + player.getBlockX() + "|" + player.getBlockY() + "|" + player.getBlockZ();
        SpearDash.setStatus("Base set at " + player.getBlockX() + " " + player.getBlockY() + " " + player.getBlockZ());
        Settings.save(minecraft);
    }

    static void clearBase(Minecraft minecraft) {
        base = "";
        SpearDash.setStatus("Base cleared");
        Settings.save(minecraft);
    }

    static String baseLabel() {
        String saved = base;
        if (saved.isEmpty()) {
            return "Set base here (none yet)";
        }
        String[] parts = saved.split("\\|");
        int n = parts.length;
        return n >= 5 ? "Set base here (now " + parts[n - 3] + " " + parts[n - 2] + " " + parts[n - 1] + ", "
                + parts[n - 4] + ")" : "Set base here";
    }

    static String base() {
        return base;
    }

    static void setBase(String value) {
        base = value == null ? "" : value;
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

    static boolean isAlarm() {
        return alarm;
    }

    static void setAlarm(boolean on) {
        alarm = on;
    }

    static void toggleAlarm() {
        alarm = !alarm;
    }

    static boolean isGuard() {
        return guard;
    }

    static void setGuard(boolean on) {
        guard = on;
    }

    static void toggleGuard() {
        guard = !guard;
    }

    static void reset() {
        enabled = false;
        lastLevel = null;
        LAST_ALARM.clear();
    }
}
