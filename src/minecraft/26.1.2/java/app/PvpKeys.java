package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.Items;

/**
 * Two one-key moves for 1.8 fights:
 * - Heal Chain: eats a golden apple from your hotbar (holds use until it's eaten), then
 *   throws a healing pot the way Auto Pot does, then you're back on the slot you started on.
 * - Rod Swap: casts your fishing rod and swaps back to the slot you were on after Rod time,
 *   for the rod-into-sword combo.
 * Both stop if you open a screen or pick a slot yourself, and do nothing where combat is off.
 */
final class PvpKeys {
    private enum Heal { EAT, POT }

    static final Num ROD_TIME = Num.ms(150, 200, 600);
    private static final long EAT_TIMEOUT_MS = 2800;
    private static volatile boolean healEnabled;
    private static volatile boolean rodEnabled;
    private static volatile int healKey = -1;
    private static volatile int healMouse = -1;
    private static volatile int rodKey = -1;
    private static volatile int rodMouse = -1;
    private static volatile boolean awaitingHeal;
    private static volatile boolean awaitingRod;
    // Render thread only.
    private static Heal heal;
    private static int healHome;
    private static int appleSlot;
    private static int applesBefore;
    private static long healStartMs;
    private static int rodHome = -1;
    private static int rodSlot = -1;
    private static long rodBackMs;

    private PvpKeys() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.gameMode == null) {
            heal = null;
            rodSlot = -1;
            return;
        }
        if (heal != null) {
            runHeal(minecraft, player);
        }
        if (rodSlot >= 0) {
            boolean moved = player.getInventory().getSelectedSlot() != rodSlot;
            if (moved || Mc.screen(minecraft) != null || now() >= rodBackMs) {
                if (!moved) {
                    select(minecraft, player, rodHome);
                }
                rodSlot = -1;
            }
        }
    }

    // ---- heal chain ----

    static boolean activateHeal(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!healEnabled || player == null || minecraft.gameMode == null || Mc.screen(minecraft) != null) {
            return false;
        }
        if (!Settings.combatAllowed(minecraft)) {
            SpearDash.setStatus("Off on this server");
            return false;
        }
        if (heal != null) {
            return true;
        }
        int slot = BucketUse.findSlot(player, Items.GOLDEN_APPLE);
        if (slot < 0) {
            slot = BucketUse.findSlot(player, Items.ENCHANTED_GOLDEN_APPLE);
        }
        healHome = player.getInventory().getSelectedSlot();
        if (slot < 0) {
            // No apple: straight to the pot.
            heal = Heal.POT;
            AutoPot.forcePot(minecraft, healHome);
            return true;
        }
        appleSlot = slot;
        applesBefore = player.getInventory().getItem(slot).getCount();
        healStartMs = now();
        select(minecraft, player, slot);
        minecraft.options.keyUse.setDown(true);
        heal = Heal.EAT;
        SpearDash.setStatus("Heal chain");
        return true;
    }

    private static void runHeal(Minecraft minecraft, LocalPlayer player) {
        if (heal == Heal.POT) {
            if (!AutoPot.isBusy()) {
                heal = null;
            }
            return;
        }
        boolean eaten = player.getInventory().getItem(appleSlot).getCount() < applesBefore;
        boolean stopped = Mc.screen(minecraft) != null || player.getInventory().getSelectedSlot() != appleSlot
                && !Cart.macroBusy(player);
        if (!eaten && !stopped && now() - healStartMs < EAT_TIMEOUT_MS) {
            minecraft.options.keyUse.setDown(true);
            return;
        }
        minecraft.options.keyUse.setDown(WTap.physicallyDown(minecraft, minecraft.options.keyUse));
        if (stopped || !eaten) {
            heal = null;
            return;
        }
        heal = Heal.POT;
        if (!AutoPot.forcePot(minecraft, healHome)) {
            select(minecraft, player, healHome); // no pot: just back
            heal = null;
        }
    }

    // ---- rod swap ----

    static boolean activateRod(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!rodEnabled || player == null || minecraft.gameMode == null || Mc.screen(minecraft) != null) {
            return false;
        }
        if (!Settings.combatAllowed(minecraft)) {
            SpearDash.setStatus("Off on this server");
            return false;
        }
        return castRod(minecraft, player);
    }

    /** True while a cast is out and waiting to swap back. */
    static boolean isRodOut() {
        return rodSlot >= 0;
    }

    /** Casts your rod and swaps back after Rod time (also for Auto Rod). False with no rod. */
    static boolean castRod(Minecraft minecraft, LocalPlayer player) {
        int slot = BucketUse.findSlot(player, Items.FISHING_ROD);
        if (slot < 0 || rodSlot >= 0) {
            if (slot < 0) {
                SpearDash.setStatus("No rod in hotbar");
            }
            return false;
        }
        rodHome = player.getInventory().getSelectedSlot();
        select(minecraft, player, slot);
        minecraft.gameMode.useItem(player, InteractionHand.MAIN_HAND);
        player.swing(InteractionHand.MAIN_HAND);
        rodSlot = slot;
        rodBackMs = now() + ROD_TIME.pick();
        return true;
    }

    private static void select(Minecraft minecraft, LocalPlayer player, int slot) {
        if (slot < 0 || player.getInventory().getSelectedSlot() == slot) {
            return;
        }
        player.getInventory().setSelectedSlot(slot);
        SpearDash.sendSelectedSlot(minecraft, false);
    }

    // ---- switches and binds ----

    static boolean isHealEnabled() { return healEnabled; }
    static void setHealEnabled(boolean on) { healEnabled = on; }
    static void toggleHeal() { healEnabled = !healEnabled; }
    static boolean isRodEnabled() { return rodEnabled; }
    static void setRodEnabled(boolean on) { rodEnabled = on; }
    static void toggleRod() { rodEnabled = !rodEnabled; }
    static int healKey() { return healKey; }
    static int healMouse() { return healMouse; }
    static int rodKey() { return rodKey; }
    static int rodMouse() { return rodMouse; }

    static void setHealBinding(int key, int button) {
        healKey = key;
        healMouse = button;
    }

    static void setRodBinding(int key, int button) {
        rodKey = key;
        rodMouse = button;
    }

    static boolean isAwaitingHeal() { return awaitingHeal; }
    static void awaitHeal() { awaitingHeal = true; }
    static boolean isAwaitingRod() { return awaitingRod; }
    static void awaitRod() { awaitingRod = true; }

    static void bindHealKeyboard(int key) {
        healKey = key == 256 ? -1 : key;
        healMouse = -1;
        awaitingHeal = false;
    }

    static void bindHealMouse(int button) {
        healMouse = button;
        healKey = -1;
        awaitingHeal = false;
    }

    static void cancelHeal() { awaitingHeal = false; }

    static void bindRodKeyboard(int key) {
        rodKey = key == 256 ? -1 : key;
        rodMouse = -1;
        awaitingRod = false;
    }

    static void bindRodMouse(int button) {
        rodMouse = button;
        rodKey = -1;
        awaitingRod = false;
    }

    static void cancelRod() { awaitingRod = false; }

    static void reset() {
        healEnabled = false;
        rodEnabled = false;
        heal = null;
        rodSlot = -1;
    }
}
