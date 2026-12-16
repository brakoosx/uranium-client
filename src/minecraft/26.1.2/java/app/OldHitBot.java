package app;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.AxeItem;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.phys.EntityHitResult;
import org.lwjgl.glfw.GLFW;

/**
 * Hit Bot (1.8): Trigger Bot changed for old combat. 1.8 has no attack cooldown, so it
 * doesn't wait for one: while something living is under your crosshair and in reach it
 * clicks at CPS (a fresh gap every click, between the low and high CPS), the way 1.8
 * players spam-click to keep a combo going.
 * - Players only: mobs and animals are left alone.
 * - Sword or axe only: nothing happens while you hold a pot, a rod or blocks.
 * - While holding attack: it only clicks while your attack button is down, so it's an
 *   even-paced click instead of a bot that swings on its own.
 * - Macro mode: each click is your attack key being pressed, so the game handles it like
 *   your own click. Off: the hit goes straight out, like Trigger Bot's.
 * - Shake camera: every click kicks your view a little, like a hand jitter-clicking, then it
 *   springs straight back. The kick never leaves their hitbox (it shrinks the further away
 *   they are) and always returns to where you aimed, so your aim never drifts.
 * It waits while Auto Pot or Pot Refill is busy, while you eat or use an item, with a screen
 * open, and where combat is off for the server.
 */
final class OldHitBot {
    static final Num CPS = Num.cps(10, 13, 20);
    /** How hard each click shakes your view. */
    static final Num SHAKE = Num.percent(50);
    /** Biggest kick sideways at 100%, in degrees; up and down is SHAKE_PITCH of that. */
    private static final double SHAKE_MAX_YAW = 1.6;
    private static final double SHAKE_PITCH = 0.7;
    /** A kick never goes past this share of their half-width, seen from you. */
    private static final double SHAKE_IN_BOX = 0.6;
    /** How fast the view springs back: half the kick is gone after this long. */
    private static final double SHAKE_RETURN_HALF_MS = 30;
    private static volatile boolean shake;
    // Render thread only: how far the shake has your view moved right now.
    private static double shakeYaw;
    private static double shakePitch;
    private static double lastShakeMs;
    private static volatile boolean enabled;
    private static volatile boolean playersOnly = true;
    private static volatile boolean weaponOnly = true;
    private static volatile boolean holdOnly;
    private static volatile boolean macro;
    // Slot after pot: once Auto Pot is done, this hotbar slot comes out (1 to 9).
    private static volatile boolean swordAfterPot = true;
    static final Num AFTER_POT_SLOT = Num.value(1, 9, 1, "");
    // Render thread only.
    private static double nextClickMs;
    private static long potSeenMs = -10_000;

    private OldHitBot() {}

    /** Called from the input loop and every frame, so the clicks keep their pace. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        double now = System.nanoTime() / 1.0E6;
        settleShake(player, now);
        if (blockUntilMs >= 0 && (player == null || now >= blockUntilMs)) {
            // Let go of the block (unless you hold right-click yourself), then click again.
            Mc.key(minecraft, minecraft.options.keyUse, player != null
                    && WTap.physicallyDown(minecraft, minecraft.options.keyUse));
            blockUntilMs = -1;
        }
        if (blockUntilMs >= 0) {
            return; // blocking between hits
        }
        String skip = !enabled || player == null || minecraft.gameMode == null ? "off"
                : Mc.screen(minecraft) != null ? "a menu is open"
                : !Settings.combatAllowed(minecraft) ? "combat is off here"
                : player.isUsingItem() ? "using an item"
                : AutoPot.isBusy() || PotRefill.isBusy() || AutoArmor.isBusy() ? "potting or fixing armor"
                : DragClick.isDragging() ? "Drag Click is clicking"
                : weaponOnly && !isWeapon(player.getMainHandItem()) ? "no sword or axe in hand"
                : holdOnly && !WTap.physicallyDown(minecraft, minecraft.options.keyAttack) ? "attack not held"
                : AutoJump.holdsForCrit(player) ? "waiting for the crit"
                : null;
        LivingEntity target = null;
        if (skip == null) {
            if (minecraft.hitResult instanceof EntityHitResult result && result.getEntity() instanceof LivingEntity aimed
                    && aimed.isAlive() && !(aimed instanceof ArmorStand)
                    && !(playersOnly && !(aimed instanceof Player))
                    && !(aimed instanceof Player other && UraniumHud.isFriend(other))) {
                target = aimed;
            } else {
                skip = "no player under the crosshair";
            }
            if (target != null && reachGate
                    && player.getEyePosition().distanceTo(closest(target.getBoundingBox(), player.getEyePosition()))
                    > REACH.tenths()) {
                skip = "out of reach";
                target = null;
            }
        }
        if (enabled) {
            note(skip, now);
        }
        if (skip != null) {
            // Next time a target shows up, the first click comes after one gap, not at once.
            nextClickMs = Math.max(nextClickMs, now + 1000.0 / Math.max(1, CPS.pick()) * 0.5);
            return;
        }
        if (now < nextClickMs) {
            return;
        }
        click(minecraft, player, target);
        nextClickMs = now + 1000.0 / Math.max(1, CPS.pick());
        // Block hit: right after the hit, block with the sword for Block time, let go
        // before the next click (the 1.8 blockhit rhythm).
        if (blockHit && SwordBlock.canBlock(player)) {
            double gap = nextClickMs - now;
            double hold = Math.min(BLOCK_TIME.pick(), gap * 0.7);
            if (hold >= 25) {
                Mc.key(minecraft, minecraft.options.keyUse, true);
                blockUntilMs = now + hold;
            }
        }
    }

    // Why clicks didn't go, summed up in the log every 5 s while it isn't clicking much.
    private static final java.util.Map<String, Integer> SKIPS = new java.util.TreeMap<>();
    private static int sentClicks;
    private static double notedAtMs;

    private static void note(String skip, double now) {
        if (skip != null && !skip.equals("off")) {
            SKIPS.merge(skip, 1, Integer::sum);
        }
        if (now - notedAtMs < 5000) {
            return;
        }
        if (!SKIPS.isEmpty() && (sentClicks > 0 || SKIPS.keySet().stream().anyMatch(k -> !k.startsWith("no player")))) {
            UraniumLog.log("hit bot: " + sentClicks + " clicks in the last 5 s; held back by " + SKIPS);
        }
        SKIPS.clear();
        sentClicks = 0;
        notedAtMs = now;
    }

    /** Springs the view back toward where you aimed, a bit more every frame. */
    private static void settleShake(LocalPlayer player, double now) {
        double elapsed = lastShakeMs == 0 ? 0 : now - lastShakeMs;
        lastShakeMs = now;
        if (player == null) {
            shakeYaw = 0;
            shakePitch = 0;
            return;
        }
        if (shakeYaw == 0 && shakePitch == 0) {
            return;
        }
        double keep = Math.pow(0.5, Math.min(200, elapsed) / SHAKE_RETURN_HALF_MS);
        double yaw = Math.abs(shakeYaw * keep) < 0.01 ? 0 : shakeYaw * keep;
        double pitch = Math.abs(shakePitch * keep) < 0.01 ? 0 : shakePitch * keep;
        moveView(player, yaw - shakeYaw, pitch - shakePitch);
        shakeYaw = yaw;
        shakePitch = pitch;
    }

    /**
     * One click's kick: a fresh random spot around where you aimed (not added onto the last
     * one, so it can't wander), small enough to stay on their hitbox.
     */
    private static void kick(LocalPlayer player, LivingEntity target) {
        double strength = SHAKE.low() / 100.0;
        if (strength <= 0) {
            return;
        }
        double distance = Math.max(0.5, player.getEyePosition().distanceTo(target.getBoundingBox().getCenter()));
        double inBox = Math.toDegrees(Math.atan(target.getBbWidth() / 2 / distance)) * SHAKE_IN_BOX;
        double maxYaw = Math.min(SHAKE_MAX_YAW * strength, inBox);
        double maxPitch = maxYaw * SHAKE_PITCH;
        var random = java.util.concurrent.ThreadLocalRandom.current();
        double yaw = random.nextDouble(-maxYaw, maxYaw);
        double pitch = random.nextDouble(-maxPitch, maxPitch);
        moveView(player, yaw - shakeYaw, pitch - shakePitch);
        shakeYaw = yaw;
        shakePitch = pitch;
    }

    /** Turns the view like the mouse does, the previous rotation going along so it shows at once. */
    private static void moveView(LocalPlayer player, double yaw, double pitch) {
        float newPitch = net.minecraft.util.Mth.clamp(player.getXRot() + (float) pitch, -90F, 90F);
        float turnedPitch = newPitch - player.getXRot();
        player.setYRot(player.getYRot() + (float) yaw);
        player.setXRot(newPitch);
        player.yRotO += (float) yaw;
        player.xRotO += turnedPitch;
    }

    private static void click(Minecraft minecraft, LocalPlayer player, LivingEntity target) {
        if (shake) {
            kick(player, target);
        }
        sentClicks++;
        if (macro) {
            // Your left button through the game's mouse path. Held down: up then down again,
            // so it stays held like your finger; not held: down then up.
            boolean held = GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), GLFW.GLFW_MOUSE_BUTTON_LEFT)
                    == GLFW.GLFW_PRESS;
            boolean sent = held
                    ? InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE)
                            && InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS)
                    : InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_PRESS)
                            && InputLoop.sendMouse(minecraft, GLFW.GLFW_MOUSE_BUTTON_LEFT, GLFW.GLFW_RELEASE);
            if (!sent) {
                Mc.pressMouseBind(minecraft, minecraft.options.keyAttack);
            }
            return;
        }
        TriggerBot.strike(minecraft, player, target, false, System.nanoTime() / 1_000_000);
    }

    private static boolean isWeapon(ItemStack stack) {
        return stack.is(ItemTags.SWORDS) || stack.getItem() instanceof AxeItem;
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

    static boolean isPlayersOnly() {
        return playersOnly;
    }

    static void setPlayersOnly(boolean on) {
        playersOnly = on;
    }

    static void togglePlayersOnly() {
        playersOnly = !playersOnly;
    }

    static boolean isWeaponOnly() {
        return weaponOnly;
    }

    static void setWeaponOnly(boolean on) {
        weaponOnly = on;
    }

    static void toggleWeaponOnly() {
        weaponOnly = !weaponOnly;
    }

    static boolean isHoldOnly() {
        return holdOnly;
    }

    static void setHoldOnly(boolean on) {
        holdOnly = on;
    }

    static void toggleHoldOnly() {
        holdOnly = !holdOnly;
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

    static boolean isShake() {
        return shake;
    }

    static void setShake(boolean on) {
        shake = on;
    }

    static void toggleShake() {
        shake = !shake;
    }

    /** Your chosen hotbar slot in hand, if it isn't already. */
    private static void drawSword(Minecraft minecraft, LocalPlayer player) {
        int slot = Math.max(1, Math.min(9, AFTER_POT_SLOT.low())) - 1;
        if (player.getInventory().getSelectedSlot() == slot) {
            return;
        }
        if (macro) {
            Cart.pressSlot(minecraft, player, slot);
        } else {
            player.getInventory().setSelectedSlot(slot);
            SpearDash.sendSelectedSlot(minecraft, false);
        }
    }

    /** The hotbar slot (0 to 8) Auto Pot switches to when it's done, or -1 for yours. */
    static int afterPotSlot() {
        return enabled && swordAfterPot ? Math.max(1, Math.min(9, AFTER_POT_SLOT.low())) - 1 : -1;
    }

    // Block hit: blocks with the sword between clicks (needs Sword Block).
    private static volatile boolean blockHit;
    static final Num BLOCK_TIME = Num.ms(50, 80, 300);
    private static double blockUntilMs = -1;

    static boolean isBlockHit() {
        return blockHit;
    }

    static void setBlockHit(boolean on) {
        blockHit = on;
    }

    static void toggleBlockHit() {
        blockHit = !blockHit;
    }

    // Reach gate: clicks only when the target's hitbox is within Reach of your eyes (1.8 is 3).
    private static volatile boolean reachGate = true;
    static final Num REACH = Num.tenths(3.0, 6.0, " blocks");

    private static net.minecraft.world.phys.Vec3 closest(net.minecraft.world.phys.AABB box,
            net.minecraft.world.phys.Vec3 from) {
        return new net.minecraft.world.phys.Vec3(Math.max(box.minX, Math.min(from.x, box.maxX)),
                Math.max(box.minY, Math.min(from.y, box.maxY)), Math.max(box.minZ, Math.min(from.z, box.maxZ)));
    }

    static boolean isReachGate() {
        return reachGate;
    }

    static void setReachGate(boolean on) {
        reachGate = on;
    }

    static void toggleReachGate() {
        reachGate = !reachGate;
    }

    static boolean isSwordAfterPot() {
        return swordAfterPot;
    }

    static void setSwordAfterPot(boolean on) {
        swordAfterPot = on;
    }

    static void toggleSwordAfterPot() {
        swordAfterPot = !swordAfterPot;
    }

    static void reset() {
        enabled = false;
    }
}
