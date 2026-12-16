package app;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.player.Player;

/**
 * Auto Jump: presses your real jump key (whatever you bound it to, Space by default) each
 * time you land, so the game jumps exactly as if you pressed it: sprint-jumps, crits
 * on the way down and all.
 * - When In fight: only while a player is within Range and you swung in the last second.
 *   Moving: whenever you walk forward. Always: standing still too.
 * The key is held for Hold ticks and let go (unless you hold it yourself). Nothing happens
 * in water, lava, on a ladder, with a screen open, or where combat is off for the server.
 */
final class AutoJump {
    private static final String[] WHEN = {"In fight", "Moving", "Always"};
    static final Num RANGE = Num.tenths(4.0, 8.0, " blocks");
    static final Num HOLD = Num.value(1, 5, 1, " ticks");
    private static final long FIGHT_MS = 1000;
    private static volatile boolean enabled;
    private static volatile int when;
    // Wait for crits: while Auto Jump has you in the air, Hit Bot holds its clicks until you
    // fall, so every hit in the air is a crit.
    private static volatile boolean waitCrits = true;
    // Tick thread only.
    private static int releaseTick = -1;
    private static long swungMs = -10_000;
    private static long lastLogMs;
    private static int pressedTick = -1000;
    private static String lastWhy = "";

    private AutoJump() {}

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        KeyMapping jump = minecraft.options.keyJump;
        if (releaseTick >= 0 && (player == null || player.tickCount >= releaseTick)) {
            // Let go, unless your own finger is on it.
            Mc.key(minecraft, jump, WTap.physicallyDown(minecraft, jump));
            releaseTick = -1;
        }
        if (!enabled || player == null || minecraft.level == null) {
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        if (player.swinging) {
            swungMs = now;
        }
        // Axe only: jumps only while you hold an axe (axe crits).
        boolean axe = player.getMainHandItem().getItem() instanceof net.minecraft.world.item.AxeItem;
        boolean go = (!axeOnly || axe)
                && (when == 2 || (when == 1 ? minecraft.options.keyUp.isDown() : inFight(minecraft, player, now)));
        String why = releaseTick >= 0 ? null : !go ? (axeOnly && !axe ? "no axe in hand"
                : when == 1 ? "not walking forward" : "no fight")
                : !player.onGround() ? null : player.isInWater() || player.isInLava() ? "in water or lava"
                : player.onClimbable() ? "on a ladder" : Mc.screen(minecraft) != null ? "a screen is open"
                : !Settings.combatAllowed(minecraft) ? "combat is off here" : "";
        if (why == null || !why.isEmpty()) {
            if (why != null && !why.equals(lastWhy) && now - lastLogMs > 2000) {
                UraniumLog.log("auto jump: waiting, " + why);
                lastLogMs = now;
            }
            lastWhy = why;
            return;
        }
        lastWhy = "";
        // The game's own key press: a click for this tick, and held down until released.
        if (Mc.isKeyboardMode()) {
            Mc.key(minecraft, jump, true);
        } else {
            KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.getKey(jump.saveString()));
            jump.setDown(true);
        }
        pressedTick = player.tickCount;
        releaseTick = player.tickCount + Math.max(1, HOLD.low());
        if (now - lastLogMs > 1000) {
            UraniumLog.log("auto jump: pressed jump (tick " + player.tickCount + ", held " + HOLD.low() + ")");
            lastLogMs = now;
        }
    }

    private static boolean inFight(Minecraft minecraft, LocalPlayer player, long now) {
        if (now - swungMs > FIGHT_MS) {
            return false;
        }
        double range = RANGE.tenths();
        for (Player other : minecraft.level.players()) {
            if (other != player && other.isAlive() && !other.isSpectator() && player.distanceTo(other) <= range) {
                return true;
            }
        }
        return false;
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

    /** True while Hit Bot should hold a click: jumping and still going up (no crit yet). */
    static boolean holdsForCrit(LocalPlayer player) {
        // Only Auto Jump's own jumps: a jump of yours (or a knockback) never holds a click.
        return enabled && waitCrits && player.tickCount - pressedTick < 14 && !player.onGround()
                && !player.isInWater() && !player.onClimbable() && player.getDeltaMovement().y >= 0;
    }

    private static volatile boolean axeOnly = true;

    static boolean isAxeOnly() {
        return axeOnly;
    }

    static void setAxeOnly(boolean on) {
        axeOnly = on;
    }

    static void toggleAxeOnly() {
        axeOnly = !axeOnly;
    }

    static boolean isWaitCrits() {
        return waitCrits;
    }

    static void setWaitCrits(boolean on) {
        waitCrits = on;
    }

    static void toggleWaitCrits() {
        waitCrits = !waitCrits;
    }

    static int when() {
        return when;
    }

    static void setWhen(int value) {
        when = Math.floorMod(value, WHEN.length);
    }

    static void cycleWhen() {
        setWhen(when + 1);
    }

    static String whenLabel() {
        return WHEN[when];
    }

    static void reset() {
        enabled = false;
    }
}
