package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;

/**
 * Auto Pot: when your health drops to Health or under, throws a healing splash pot from
 * your hotbar at your feet and goes back to the slot and look you had.
 *
 * Steps: look down, swap to the pot, throw, swap back and look up again.
 * - Speed Instant: look, swap and throw in one tick, back on the next (2 ticks).
 *   Fast: one step a tick. Normal: Delay between steps on top of that.
 * - Macro mode: the swaps and the throw are your own hotbar key and right-click being
 *   pressed, so they go through the game like your fingers would. That needs a tick
 *   each, so Instant acts like Fast.
 * After a throw it waits Cooldown before it can throw again, so one hit doesn't burn two
 * pots. Nothing happens while you hold an item in use (eating, a drawn bow), with a screen
 * open, or where combat is off for the server. With To full on, once it starts it keeps
 * potting (a Cooldown apart) until you're back to full health or out of pots.
 */
final class AutoPot {
    private enum Step { SWAP, THROW, BACK }

    private static final String[] SPEEDS = {"Instant", "Fast", "Normal"};
    private static final float DOWN = 90.0F;
    static final Num HEALTH = Num.tenths(6.0, 10.0, " hearts");
    static final Num DELAY = Num.ms(50, 100, 300);
    static final Num COOLDOWN = Num.ms(500, 500, 2000);
    private static volatile boolean enabled;
    private static volatile boolean macro;
    // Normal by default: a beat between steps, not all at once.
    private static volatile int speed = 2;
    private static final String[] THROW_AT = {"Feet", "Player"};
    // Player: with someone close under your crosshair, the pot goes where you look (it
    // splashes you both and your aim stays on them); nobody there, at your feet.
    private static volatile int throwAt;
    private static final double PLAYER_RANGE = 3.5;
    private static boolean lookDown;
    private static long finishedMs = -10_000;
    private static final HumanAim AIM = new HumanAim();
    // To full: once it starts, it keeps potting until you're back to full health.
    private static volatile boolean toFull = true;
    private static boolean healing;
    // Render/tick thread only.
    private static Step step;
    private static int potSlot;
    private static int homeSlot;
    private static float homePitch;
    private static long nextMs;
    private static long lastThrowMs = -10_000;
    private static int stepTick;

    private AutoPot() {}

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.gameMode == null) {
            step = null;
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        if (step != null) {
            run(minecraft, player, now); // a run keeps going even if it was Heal Chain's
            return;
        }
        if (!enabled) {
            return;
        }
        if (checkUntilTick >= 0) {
            checkBack(minecraft, player);
        }
        if (Mc.screen(minecraft) != null || player.isUsingItem() || !Settings.combatAllowed(minecraft)
                || now - lastThrowMs < COOLDOWN.pick()) {
            return;
        }
        if (player.isDeadOrDying()) {
            healing = false;
            return;
        }
        float hearts = (player.getHealth() + player.getAbsorptionAmount()) / 2;
        // Full: within half a heart of your max health (absorption doesn't count).
        boolean full = player.getHealth() >= player.getMaxHealth() - 1;
        if (full || !toFull) {
            healing = false;
        }
        if (hearts > HEALTH.tenths() && !healing) {
            return;
        }
        // Regen skip: Regeneration is already healing you, so hold the pot unless you're
        // down to half of Health.
        if (regenSkip && player.hasEffect(net.minecraft.world.effect.MobEffects.REGENERATION)
                && hearts > HEALTH.tenths() / 2) {
            return;
        }
        // Double throw guard: your last pot is still in the air; wait for it to land.
        if (potInFlight(minecraft, player)) {
            return;
        }
        int slot = potSlot(player);
        if (slot < 0) {
            healing = false;
            SpearDash.setStatus("No heal pots in hotbar");
            return;
        }
        healing = toFull;
        potSlot = slot;
        homeSlot = player.getInventory().getSelectedSlot();
        homePitch = player.getXRot();
        lookDown = !(throwAt == 1 && minecraft.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit
                && hit.getEntity() instanceof net.minecraft.world.entity.player.Player other
                && player.distanceTo(other) <= PLAYER_RANGE);
        if (lookDown) {
            // One smooth turn down to your feet; the swap and throw wait until it's there.
            AIM.glide(0, DOWN - player.getXRot(), 90 + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 40));
        }
        step = Step.SWAP;
        stepTick = player.tickCount - 1;
        nextMs = now;
        run(minecraft, player, now);
    }

    private static void run(Minecraft minecraft, LocalPlayer player, long now) {
        // One step a tick at most, and the delay on Normal.
        if (player.tickCount == stepTick || now < nextMs) {
            return;
        }
        if (Mc.screen(minecraft) != null) {
            finish(minecraft, player);
            return;
        }
        if (AIM.active()) {
            return; // still turning down
        }
        if (step == Step.SWAP && speed == 0 && !macro && player.getInventory().getItem(potSlot).is(Items.SPLASH_POTION)) {
            // Instant: swap and throw in the same tick, back on the next.
            swap(minecraft, player, potSlot);
            throwPot(minecraft, player);
            lastThrowMs = now;
            advance(Step.BACK, player, now);
            return;
        }
        switch (step) {
            case SWAP -> {
                if (!player.getInventory().getItem(potSlot).is(Items.SPLASH_POTION)) {
                    finish(minecraft, player);
                    return;
                }
                swap(minecraft, player, potSlot);
                advance(Step.THROW, player, now);
            }
            case THROW -> {
                if (player.getInventory().getSelectedSlot() != potSlot && !macro) {
                    finish(minecraft, player); // you picked another slot yourself
                    return;
                }
                throwPot(minecraft, player);
                lastThrowMs = now;
                advance(Step.BACK, player, now);
            }
            case BACK -> finish(minecraft, player);
        }
    }

    private static void advance(Step then, LocalPlayer player, long now) {
        step = then;
        stepTick = player.tickCount;
        nextMs = speed == 2 ? now + DELAY.pick() : now;
    }

    /** Back to your slot and your look. */
    private static void finish(Minecraft minecraft, LocalPlayer player) {
        // Back to your slot, or Hit Bot's Slot after pot when that is on.
        backSlot = OldHitBot.afterPotSlot();
        if (backSlot < 0) {
            backSlot = homeSlot;
        }
        if (player.getInventory().getSelectedSlot() != backSlot) {
            swap(minecraft, player, backSlot);
        }
        // Then check it really happened, for a few ticks.
        checkUntilTick = player.tickCount + CHECK_TICKS;
        checkTries = 0;
        checkedTick = player.tickCount;
        if (lookDown) {
            // One smooth turn back up to where you were looking.
            AIM.glide(0, homePitch - player.getXRot(), 100 + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 50));
        }
        step = null;
        finishedMs = System.nanoTime() / 1_000_000;
    }

    // Checking the switch back: until this tick, at most CHECK_TRIES more switches.
    private static final int CHECK_TICKS = 6;
    private static final int CHECK_TRIES = 3;
    private static int backSlot = -1;
    private static int checkUntilTick = -1;
    private static int checkTries;
    private static int checkedTick;

    /**
     * After the switch back: still on the pot slot a tick later (a macro press the game
     * didn't take, or the server put you back) means it switches again. On another slot
     * altogether, that was you picking one: it leaves it alone.
     */
    private static void checkBack(Minecraft minecraft, LocalPlayer player) {
        if (player.tickCount == checkedTick) {
            return; // the switch gets a tick to land
        }
        checkedTick = player.tickCount;
        int held = player.getInventory().getSelectedSlot();
        if (held == backSlot) {
            if (checkTries > 0) {
                UraniumLog.log("auto pot: back on hotbar " + (backSlot + 1) + " after " + checkTries + " more tries");
            }
            checkUntilTick = -1;
            return;
        }
        if (held != potSlot) {
            checkUntilTick = -1; // you picked a slot yourself
            return;
        }
        if (checkTries >= CHECK_TRIES || player.tickCount > checkUntilTick + CHECK_TRIES) {
            UraniumLog.log("auto pot: still on the pot slot after " + checkTries + " tries, gave up switching back");
            checkUntilTick = -1;
            return;
        }
        checkTries++;
        UraniumLog.log("auto pot: the switch back to hotbar " + (backSlot + 1) + " didn't happen, switching again");
        // A macro press goes through the game; if that keeps failing, the direct switch.
        if (macro && checkTries < CHECK_TRIES) {
            Cart.pressSlot(minecraft, player, backSlot);
        } else {
            player.getInventory().setSelectedSlot(backSlot);
            SpearDash.sendSelectedSlot(minecraft, false);
        }
    }

    private static void swap(Minecraft minecraft, LocalPlayer player, int slot) {
        if (macro) {
            Cart.pressSlot(minecraft, player, slot);
            return;
        }
        player.getInventory().setSelectedSlot(slot);
        SpearDash.sendSelectedSlot(minecraft, false);
    }

    private static void throwPot(Minecraft minecraft, LocalPlayer player) {
        if (macro) {
            Cart.pressUse(minecraft, player);
        } else {
            minecraft.gameMode.useItem(player, InteractionHand.MAIN_HAND);
            player.swing(InteractionHand.MAIN_HAND);
        }
        SpearDash.setStatus("Pot");
        UraniumLog.log("auto pot: threw a pot at " + String.format(java.util.Locale.ROOT, "%.1f",
                (player.getHealth() + player.getAbsorptionAmount()) / 2) + " hearts");
    }

    private static volatile boolean regenSkip = true;

    /** One of your splash pots is still flying (thrown in the last 2 s, near you). */
    private static boolean potInFlight(Minecraft minecraft, LocalPlayer player) {
        if (System.nanoTime() / 1_000_000 - lastThrowMs > 2000) {
            return false;
        }
        for (var pot : minecraft.level.getEntitiesOfClass(
                net.minecraft.world.entity.projectile.throwableitemprojectile.ThrownSplashPotion.class,
                player.getBoundingBox().inflate(12))) {
            if (pot.getOwner() == player || pot.getOwner() == null && pot.tickCount < 40) {
                return true;
            }
        }
        return false;
    }

    /**
     * Heal Chain's pot: throws one now, health or not, and comes back to this slot after.
     * False if there is no pot in the hotbar or one is already going.
     */
    static boolean forcePot(Minecraft minecraft, int home) {
        LocalPlayer player = minecraft.player;
        if (player == null || step != null) {
            return false;
        }
        int slot = potSlot(player);
        if (slot < 0) {
            SpearDash.setStatus("No heal pots in hotbar");
            return false;
        }
        return throwFrom(minecraft, slot, home, !(throwAt == 1
                && minecraft.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit
                && hit.getEntity() instanceof net.minecraft.world.entity.player.Player));
    }

    /**
     * Throws the splash pot in this hotbar slot, at your feet (a smooth turn down) or where
     * you look, Auto Pot's way, then back to home. For Heal Chain, Auto Buff and Auto Debuff.
     * False if a throw is already going.
     */
    static boolean throwFrom(Minecraft minecraft, int slot, int home, boolean atFeet) {
        LocalPlayer player = minecraft.player;
        if (player == null || step != null || slot < 0) {
            return false;
        }
        potSlot = slot;
        homeSlot = home;
        homePitch = player.getXRot();
        lookDown = atFeet;
        if (lookDown) {
            AIM.glide(0, DOWN - player.getXRot(), 90 + java.util.concurrent.ThreadLocalRandom.current().nextLong(0, 40));
        }
        step = Step.SWAP;
        stepTick = player.tickCount - 1;
        nextMs = System.nanoTime() / 1_000_000;
        return true;
    }

    static boolean isRegenSkip() {
        return regenSkip;
    }

    static void setRegenSkip(boolean on) {
        regenSkip = on;
    }

    static void toggleRegenSkip() {
        regenSkip = !regenSkip;
    }

    /** Called every frame by the HUD: moves the turn down (or back up) along. */
    static void frame(Minecraft minecraft) {
        if (AIM.active() && minecraft.player != null) {
            AIM.step(minecraft.player);
        }
    }

    /** A hotbar slot with a healing splash pot, or -1. */
    static int potSlot(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            if (isHealPot(player.getInventory().getItem(slot))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean isHealPot(ItemStack stack) {
        return PvpHud.isHealPot(stack);
    }

    static boolean isBusy() {
        return step != null || checkUntilTick >= 0;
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

    /** When the last pot run ended (ms), for Hit Bot's sword after pot. */
    static long finishedMs() {
        return finishedMs;
    }

    static int throwAt() {
        return throwAt;
    }

    static void setThrowAt(int value) {
        throwAt = Math.floorMod(value, THROW_AT.length);
    }

    static void cycleThrowAt() {
        setThrowAt(throwAt + 1);
    }

    static String throwAtLabel() {
        return THROW_AT[throwAt];
    }

    static boolean isToFull() {
        return toFull;
    }

    static void setToFull(boolean on) {
        toFull = on;
    }

    static void toggleToFull() {
        toFull = !toFull;
    }

    static boolean isMacro() {
        return macro;
    }

    static void setMacro(boolean on) {
        macro = on;
    }

    static void toggleMacro() {
        macro = !macro;
    }

    static int speed() {
        return speed;
    }

    static void setSpeed(int value) {
        speed = Math.floorMod(value, SPEEDS.length);
    }

    static void cycleSpeed() {
        setSpeed(speed + 1);
    }

    static String speedLabel() {
        return SPEEDS[speed];
    }

    static void reset() {
        enabled = false;
        step = null;
    }
}
