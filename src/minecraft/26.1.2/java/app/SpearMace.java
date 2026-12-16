package app;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.EntityHitResult;

/**
 * Spear Mace: a spear hit, then the mace.
 * Right away (the default): the mace hits the moment your spear hit shows, while they're in
 * reach. Inside their half-second hit protection the two don't add up: they take the bigger
 * of the two (a slam is big), but nobody gets away or lands first.
 * Wait for protection: the mace waits for that half second instead, so it counts in full.
 * After any hit a player or mob is protected for half a second: a second hit in that time only
 * deals what it beats the first by. So the mace waits until their protection is over (counting
 * your ping, the same check Slam Combo uses), then comes out and hits: a slam if you're still
 * falling (Density mace), else a plain hit (Breach mace first), and your slot comes back.
 * - The spear hit is seen when someone near you flinches while you hold a spear: the charge
 *   (holding right click) hits on the server, with no attack your game sends.
 * - Only while they're under your crosshair and in reach, never into a raised shield; gives up
 *   after 1.5 s. Friends never; not during a Spear Dash lunge.
 * Combat Stats shows how each one went: the spear's damage, the mace's, and the wait.
 */
final class SpearMace {
    private static final long GIVE_UP_MS = 1500;
    private static final long SHOW_MS = 150;
    private static final long MEASURE_MS = 450;
    private static final double SEE_RANGE = 8;
    private static volatile boolean enabled;
    private static volatile boolean waitProtection;
    // Input loop only.
    private static final Map<Integer, Integer> LAST_HURT = new HashMap<>();
    private static final Map<Integer, Float> LAST_HEALTH = new HashMap<>();
    private static int targetId = -1;
    private static long spearMs;
    private static float healthBefore;
    private static float healthAtMace;
    private static float spearDamage;
    private static boolean slam;
    private static double slamFall;
    private static long maceMs;
    private static int measureId = -1;
    private static int backToSlot = -1;
    private static long backAtMs;
    private static long lastSpearHeldMs;
    // For Combat Stats.
    private static volatile String result = "-";
    private static volatile boolean resultGood;

    private SpearMace() {}

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        long now = System.nanoTime() / 1_000_000;
        if (backToSlot >= 0 && now >= backAtMs) {
            if (player != null) {
                select(minecraft, backToSlot);
            }
            backToSlot = -1;
        }
        if (!enabled || player == null || minecraft.level == null || minecraft.gameMode == null) {
            targetId = -1;
            LAST_HURT.clear();
            LAST_HEALTH.clear();
            return;
        }
        if (SpearDash.isSpear(player.getMainHandItem())) {
            lastSpearHeldMs = now;
        }
        measure(minecraft, now);
        watch(minecraft, player, now);
        if (targetId >= 0) {
            follow(minecraft, player, now);
        }
    }

    /** Who flinched just now while you held a spear: that's your spear hit. */
    private static void watch(Minecraft minecraft, LocalPlayer player, long now) {
        Map<Integer, Integer> hurtNow = new HashMap<>();
        Map<Integer, Float> healthNow = new HashMap<>();
        LivingEntity hit = null;
        double nearest = Double.MAX_VALUE;
        for (Entity entity : minecraft.level.getEntities(player, player.getBoundingBox().inflate(SEE_RANGE))) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive()) {
                continue;
            }
            int id = living.getId();
            hurtNow.put(id, living.hurtTime);
            healthNow.put(id, living.getHealth() + living.getAbsorptionAmount());
            Integer before = LAST_HURT.get(id);
            boolean justHurt = living.hurtTime > 0 && before != null && before == 0;
            boolean spearInHand = now - lastSpearHeldMs < 150;
            if (justHurt && spearInHand && targetId < 0 && !friend(living)) {
                double distance = player.distanceToSqr(living);
                if (distance < nearest) {
                    nearest = distance;
                    hit = living;
                }
            }
        }
        if (hit != null && Settings.combatAllowed(minecraft) && Mc.screen(minecraft) == null && !SpearDash.isDashing()) {
            targetId = hit.getId();
            spearMs = now;
            Float health = LAST_HEALTH.get(targetId);
            healthBefore = health == null ? hit.getHealth() + hit.getAbsorptionAmount() : health;
            say("spear hit " + hit.getName().getString() + (waitProtection ? ", waiting for their protection" : ""), true);
        }
        LAST_HURT.clear();
        LAST_HURT.putAll(hurtNow);
        LAST_HEALTH.clear();
        LAST_HEALTH.putAll(healthNow);
    }

    /** Waits out their protection, then the mace hit. */
    private static void follow(Minecraft minecraft, LocalPlayer player, long now) {
        Entity entity = minecraft.level.getEntity(targetId);
        if (!(entity instanceof LivingEntity target) || !target.isAlive()) {
            say("they died from the spear", true);
            targetId = -1;
            return;
        }
        if (now - spearMs > GIVE_UP_MS || Mc.screen(minecraft) != null || !Settings.combatAllowed(minecraft)) {
            say(now - spearMs > GIVE_UP_MS ? "gave up: they left your crosshair or reach" : "stopped", false);
            targetId = -1;
            return;
        }
        if (SpearDash.isDashing() || target.isBlocking()) {
            return; // never into a shield
        }
        if (waitProtection) {
            if (AutoStun.immuneWhenHitArrives(minecraft, target)
                    || !(minecraft.hitResult instanceof EntityHitResult aim) || aim.getEntity() != target) {
                return; // still protected when a hit would get there, or not where you're pointing
            }
        } else if (!player.isWithinEntityInteractionRange(target, 0)) {
            return; // right away: as soon as they're in reach
        }
        int mace = MaceSwap.bestMace(player);
        if (mace < 0) {
            say("no mace in your hotbar", false);
            targetId = -1;
            return;
        }
        slam = MaceSwap.isSlam(player);
        slamFall = player.fallDistance;
        healthAtMace = target.getHealth() + target.getAbsorptionAmount();
        spearDamage = Math.max(0, healthBefore - healthAtMace);
        int previous = player.getInventory().getSelectedSlot();
        select(minecraft, mace);
        TriggerBot.strike(minecraft, player, target, slam, now);
        if (previous != mace) {
            backToSlot = previous;
            backAtMs = now + SHOW_MS;
        }
        maceMs = now;
        measureId = targetId;
        targetId = -1;
        UraniumLog.log(String.format(Locale.ROOT, "spear mace: %s %d ms after the spear on %s%s",
                MaceSwap.describe(player.getInventory().getItem(mace)), maceMs - spearMs, target.getName().getString(),
                slam ? String.format(Locale.ROOT, " (slam, %.1f blocks)", slamFall) : ""));
        say("mace out, measuring...", true);
    }

    /** A moment after the mace: how much each hit took off, for Combat Stats. */
    private static void measure(Minecraft minecraft, long now) {
        if (measureId < 0 || now - maceMs < MEASURE_MS) {
            return;
        }
        Entity entity = minecraft.level.getEntity(measureId);
        measureId = -1;
        String spear = String.format(Locale.ROOT, "spear %.1f\u2764", spearDamage / 2);
        if (!(entity instanceof LivingEntity target) || !target.isAlive()) {
            say(spear + " + mace: killed (" + (maceMs - spearMs) + " ms)", true);
            return;
        }
        float maceDamage = Math.max(0, healthAtMace - (target.getHealth() + target.getAbsorptionAmount()));
        String text = String.format(Locale.ROOT, "%s + %s %.1f\u2764, %d ms", spear,
                slam ? String.format(Locale.ROOT, "slam(%.1fb)", slamFall) : "mace", maceDamage / 2, maceMs - spearMs);
        say(maceDamage > 0 ? text : text + " (missed?)", maceDamage > 0);
    }

    private static boolean friend(LivingEntity living) {
        return living instanceof Player other && (UraniumHud.isFriend(other) || other.isSpectator() || other.isCreative());
    }

    private static void select(Minecraft minecraft, int slot) {
        if (minecraft.player.getInventory().getSelectedSlot() != slot) {
            minecraft.player.getInventory().setSelectedSlot(slot);
            SpearDash.sendSelectedSlot(minecraft, false);
        }
        InputLoop.stopGuard();
    }

    private static void say(String text, boolean good) {
        result = text;
        resultGood = good;
    }

    static String result() {
        return result;
    }

    static boolean resultGood() {
        return resultGood;
    }

    static boolean isWaitProtection() {
        return waitProtection;
    }

    static void setWaitProtection(boolean on) {
        waitProtection = on;
    }

    static void toggleWaitProtection() {
        waitProtection = !waitProtection;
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
        targetId = -1;
        measureId = -1;
        backToSlot = -1;
        LAST_HURT.clear();
        LAST_HEALTH.clear();
    }
}
