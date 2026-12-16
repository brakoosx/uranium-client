package app;

import java.util.Locale;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;

/**
 * Auto Reconnect: kicked or dropped, it joins the same server again after a wait that grows
 * each try (5, 10, 20, 40 s... up to 5 min), and gives up after 10 tries. The countdown shows
 * on the disconnect screen; Back cancels. Never for a reason that won't change (banned,
 * whitelist, outdated client, already logged in, bad session), never after Base Guard logged
 * you out, never for singleplayer or Realms.
 */
final class AutoReconnect {
    private static final int MAX_TRIES = 10;
    private static final long STAY_MS = 30_000;
    private static final String[] PERMANENT = {"banned", "whitelist", "white-list", "white list", "outdated",
            "already connected", "logged in from another location", "invalid session", "failed to verify",
            "multiplayer is disabled", "not allowed to join"};
    private static volatile boolean enabled;
    // Render thread only.
    private static ServerData last;
    private static long joinedAt;
    private static int tries;
    private static long retryAt = -1;
    private static Screen counting;
    private static String why = "";

    private AutoReconnect() {}

    static void update(Minecraft minecraft) {
        long now = System.currentTimeMillis();
        ServerData current = minecraft.getCurrentServer();
        if (minecraft.level != null && current != null && !minecraft.isSingleplayer() && !current.isRealm()) {
            last = current;
            if (joinedAt == 0) {
                joinedAt = now;
            }
            if (now - joinedAt > STAY_MS) {
                tries = 0; // you stayed on: the next drop starts from a short wait again
            }
            counting = null;
            return;
        }
        joinedAt = 0;
        Screen screen = Mc.screen(minecraft);
        if (!(screen instanceof DisconnectedScreen)) {
            if (counting != null && !(screen instanceof ConnectScreen)) {
                counting = null; // you pressed Back
                last = null;
                retryAt = -1;
            }
            return;
        }
        if (!enabled || last == null) {
            return;
        }
        if (screen != counting) {
            counting = screen;
            String reason = screen.getNarrationMessage().getString();
            String lower = reason.toLowerCase(Locale.ROOT);
            retryAt = -1;
            if (BaseGuard.loggedOutByGuard) {
                why = "Base Guard logged you out: not reconnecting";
            } else if (permanent(lower)) {
                why = "Not reconnecting: that won't change by trying again";
            } else if (tries >= MAX_TRIES) {
                why = "Gave up after " + MAX_TRIES + " tries";
            } else {
                retryAt = now + Math.min(300_000L, 5000L << Math.min(tries, 6));
                why = "";
            }
            UraniumLog.log("auto reconnect: disconnected (" + reason.replace('\n', ' ') + ")"
                    + (retryAt > 0 ? ", trying again in " + (retryAt - now) / 1000 + " s" : ", " + why));
            Screen hooked = screen;
            try {
                ScreenEvents.afterExtract(screen).register((s, graphics, mouseX, mouseY, partial) -> {
                    if (enabled && counting == hooked) {
                        draw(graphics, s);
                    }
                });
            } catch (RuntimeException | LinkageError error) {
                UraniumLog.log("auto reconnect: can't show the countdown (" + error + ")");
            }
        }
        if (retryAt > 0 && now >= retryAt) {
            retryAt = -1;
            tries++;
            ServerData target = last;
            UraniumLog.log("auto reconnect: try " + tries + " to " + target.ip);
            ConnectScreen.startConnecting(new JoinMultiplayerScreen(new TitleScreen()), minecraft,
                    ServerAddress.parseString(target.ip), target, false, null);
        }
    }

    private static boolean permanent(String reason) {
        for (String word : PERMANENT) {
            if (reason.contains(word)) {
                return true;
            }
        }
        return false;
    }

    private static void draw(GuiGraphicsExtractor graphics, Screen screen) {
        Minecraft minecraft = Minecraft.getInstance();
        String text = retryAt > 0
                ? "Reconnecting in " + Math.max(0, (retryAt - System.currentTimeMillis() + 999) / 1000) + " s (try "
                        + (tries + 1) + " of " + MAX_TRIES + "), Back cancels"
                : why;
        if (!text.isEmpty()) {
            graphics.centeredText(minecraft.font, text, screen.width / 2, 12, 0xFFC77DFF);
        }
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
        counting = null;
        retryAt = -1;
    }
}
