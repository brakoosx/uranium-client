package app;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.Vec3;

/**
 * Three 1.8 pot PvP modules that act:
 * - Auto Buff: the moment your Speed, Strength or Fire Resistance runs out (or has under
 *   Refresh left), throws the splash pot for it from your hotbar at your feet, Auto Pot's
 *   way (smooth turn down, swap, throw, back, checked switch back).
 * - Auto Debuff: while you aim at a player 3.5 to 6 blocks away, throws a Slowness, Poison
 *   or Weakness splash pot where you look (at them, too far to splash you much). Each kind
 *   once per player per Recast.
 * - Auto Rod: an enemy running at you from 3 to 6 blocks, near your crosshair, while you
 *   hold a sword or axe: casts your rod at them and swaps back after Rod Swap's Rod time.
 * All wait while Auto Pot, Pot Refill or Auto Armor are busy, while you eat or use an item,
 * with a screen open, and where combat is off for the server.
 */
final class PvpAuto {
    static final Num REFRESH = Num.value(2, 10, 1, " s");
    static final Num RECAST = Num.value(20, 60, 1, " s");
    private static final long ROD_COOLDOWN_MS = 1500;
    private static volatile boolean buff;
    private static volatile boolean buffSpeed = true;
    private static volatile boolean buffStrength = true;
    private static volatile boolean buffFire = true;
    private static volatile boolean debuff;
    private static volatile boolean autoRod;
    // Render thread only.
    private static final Map<String, Long> DEBUFFED = new HashMap<>();
    private static long buffTriedMs;
    private static long rodMs;
    private static final Map<Integer, Double> LAST_DISTANCE = new HashMap<>();

    private PvpAuto() {}

    private static long now() {
        return System.nanoTime() / 1_000_000;
    }

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || minecraft.gameMode == null || !(buff || debuff || autoRod)) {
            return;
        }
        if (Mc.screen(minecraft) != null || player.isUsingItem() || AutoPot.isBusy() || PotRefill.isBusy() || PotChain.isBusy()
                || AutoArmor.isBusy() || !Settings.combatAllowed(minecraft)) {
            return;
        }
        if (autoRod && rod(minecraft, player)) {
            return;
        }
        if (debuff && debuff(minecraft, player)) {
            return;
        }
        if (buff) {
            buff(minecraft, player);
        }
    }

    // ---- auto buff ----

    private static void buff(Minecraft minecraft, LocalPlayer player) {
        if (now() - buffTriedMs < 1500) {
            return; // a throw just went out: let it land and the effect show up
        }
        tryBuff(minecraft, player, buffSpeed, MobEffects.SPEED);
        tryBuff(minecraft, player, buffStrength, MobEffects.STRENGTH);
        tryBuff(minecraft, player, buffFire, MobEffects.FIRE_RESISTANCE);
    }

    private static void tryBuff(Minecraft minecraft, LocalPlayer player, boolean on, Holder<MobEffect> effect) {
        if (!on || AutoPot.isBusy()) {
            return;
        }
        MobEffectInstance active = player.getEffect(effect);
        if (active != null && (active.isInfiniteDuration() || active.getDuration() > REFRESH.low() * 20)) {
            return;
        }
        int slot = splashWith(player, effect);
        if (slot >= 0 && AutoPot.throwFrom(minecraft, slot, player.getInventory().getSelectedSlot(), true)) {
            buffTriedMs = now();
            UraniumLog.log("auto buff: threw " + effect.value().getDisplayName().getString());
        }
    }

    // ---- auto debuff ----

    private static boolean debuff(Minecraft minecraft, LocalPlayer player) {
        if (!(minecraft.hitResult instanceof EntityHitResult hit) || !(hit.getEntity() instanceof Player target)
                || UraniumHud.isFriend(target) || !target.isAlive()) {
            return false;
        }
        double distance = player.distanceTo(target);
        if (distance < 3.5 || distance > 6) {
            return false;
        }
        for (Holder<MobEffect> effect : java.util.List.of(MobEffects.SLOWNESS, MobEffects.POISON, MobEffects.WEAKNESS)) {
            String key = target.getUUID() + effect.getRegisteredName();
            if (now() - DEBUFFED.getOrDefault(key, -1_000_000L) < RECAST.low() * 1000L) {
                continue;
            }
            int slot = splashWith(player, effect);
            if (slot >= 0 && AutoPot.throwFrom(minecraft, slot, player.getInventory().getSelectedSlot(), false)) {
                DEBUFFED.put(key, now());
                UraniumLog.log("auto debuff: threw " + effect.value().getDisplayName().getString() + " at "
                        + target.getName().getString());
                return true;
            }
        }
        return false;
    }

    // ---- auto rod ----

    private static boolean rod(Minecraft minecraft, LocalPlayer player) {
        if (now() - rodMs < ROD_COOLDOWN_MS || PvpKeys.isRodOut()) {
            return false;
        }
        ItemStack held = player.getMainHandItem();
        if (!(held.is(net.minecraft.tags.ItemTags.SWORDS) || held.getItem() instanceof net.minecraft.world.item.AxeItem)) {
            return false;
        }
        Vec3 look = player.getViewVector(1.0F);
        for (Player other : minecraft.level.players()) {
            if (other == player || !other.isAlive() || other.isSpectator() || UraniumHud.isFriend(other)) {
                continue;
            }
            double distance = player.distanceTo(other);
            Double before = LAST_DISTANCE.put(other.getId(), distance);
            if (distance < 3 || distance > 6 || before == null || before - distance < 0.15) {
                continue; // not in rod range, or not running at you
            }
            Vec3 to = other.getBoundingBox().getCenter().subtract(player.getEyePosition()).normalize();
            if (look.dot(to) < Math.cos(Math.toRadians(12))) {
                continue; // not near your crosshair
            }
            if (PvpKeys.castRod(minecraft, player)) {
                rodMs = now();
                UraniumLog.log("auto rod: cast at " + other.getName().getString() + String.format(
                        java.util.Locale.ROOT, " (%.1f blocks, closing)", distance));
                return true;
            }
        }
        if (LAST_DISTANCE.size() > 256) {
            LAST_DISTANCE.clear();
        }
        return false;
    }

    // ---- helpers ----

    /** A hotbar slot with a splash pot that gives this effect, or -1. */
    private static int splashWith(LocalPlayer player, Holder<MobEffect> effect) {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (!stack.is(Items.SPLASH_POTION)) {
                continue;
            }
            PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
            if (contents == null) {
                continue;
            }
            for (MobEffectInstance instance : contents.getAllEffects()) {
                if (instance.getEffect().equals(effect)) {
                    return slot;
                }
            }
        }
        return -1;
    }

    static boolean isBuff() { return buff; }
    static void setBuff(boolean on) { buff = on; }
    static void toggleBuff() { buff = !buff; }
    static boolean isBuffSpeed() { return buffSpeed; }
    static void setBuffSpeed(boolean on) { buffSpeed = on; }
    static void toggleBuffSpeed() { buffSpeed = !buffSpeed; }
    static boolean isBuffStrength() { return buffStrength; }
    static void setBuffStrength(boolean on) { buffStrength = on; }
    static void toggleBuffStrength() { buffStrength = !buffStrength; }
    static boolean isBuffFire() { return buffFire; }
    static void setBuffFire(boolean on) { buffFire = on; }
    static void toggleBuffFire() { buffFire = !buffFire; }
    static boolean isDebuff() { return debuff; }
    static void setDebuff(boolean on) { debuff = on; }
    static void toggleDebuff() { debuff = !debuff; }
    static boolean isAutoRod() { return autoRod; }
    static void setAutoRod(boolean on) { autoRod = on; }
    static void toggleAutoRod() { autoRod = !autoRod; }

    static void reset() {
        buff = false;
        debuff = false;
        autoRod = false;
        DEBUFFED.clear();
    }

}
