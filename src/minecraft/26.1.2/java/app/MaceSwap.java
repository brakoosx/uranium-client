package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.resources.ResourceKey;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.enchantment.Enchantment;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;

/**
 * Mace Swap: a slam worth the mace goes out with one. The attack packet is caught on its way
 * out (see AttackHook) and the mace is selected for it, the attack goes out and your slot
 * goes back, in one write: no delay and nothing to set. Only a drop of WORTH_FALL or more
 * swaps, since anything less does more with the weapon you hold. A Density mace is picked,
 * else a Breach mace, else any mace. Hits you already make with that mace, hits into a
 * shield raised toward you (they would waste the slam) and a second attack on the same
 * target right after are left alone.
 *
 * Ground hits (Breach on ground): jump crits and small drops, not a slam worth Density, swap
 * in your Breach mace instead, but only on a target wearing Breach from armor or more. The
 * same-packet swap keeps your sword's damage and attack speed and takes the mace's
 * enchantments: Breach ignores 60% of their armor but your sword's Sharpness is lost, so it
 * wins on armored players (netherite: about 8.7 for a jump crit against 4.8) and loses on
 * bare ones (12 against 15). Big drops, wind charge launches and elytra slams stay Density.
 *
 * Preswap, for servers that turned that same-packet swap off (they only count the item you
 * really held): while you fall onto someone, or dive at them on an elytra, the mace is
 * selected for real once they're within Preswap range, so it's in your hand before the hit.
 * Only when the drop will be worth a slam (WORTH_FALL by the time you reach them). Once the
 * drop is over (you land, or the hit resets your fall) your old slot comes back, unless you
 * picked another slot yourself meanwhile or Swap back is off.
 */
final class MaceSwap {
    // A mace hit is a slam once you have fallen more than this (MaceItem.canSmashAttack).
    private static final double SMASH_FALL_DISTANCE = 1.5;
    // Attacks on the same target this close together count as one hit.
    private static final long REPEAT_MS = 50;
    // The fall a slam needs before the mace beats your weapon: through full netherite, a
    // 3.8-block slam did 3.4 health and a 5.4-block one 9.6 (logged in fights).
    static final double WORTH_FALL = 4.5;
    private static volatile boolean enabled;
    private static volatile boolean preswap;
    private static volatile boolean swapBack = true;
    private static volatile boolean groundBreach = true;
    static final Num BREACH_ARMOR = Num.value(14, 20, 1, " armor");
    static final Num PRESWAP_RANGE = Num.tenths(5.0, 12, " blocks");
    // Render thread only: the slot a preswap came from (-1: none), the mace, and when.
    private static int preswapFrom = -1;
    private static int preswapMace = -1;
    private static long preswapAtMs;
    // The last swap, on the network thread only.
    private static int lastTargetId = -1;
    private static long lastSwapMs;

    private MaceSwap() {}

    /**
     * An attack your client sends, on the network thread (see AttackHook): the mace to
     * select for that one packet, or -1 to let it go out as it is.
     */
    static int maceForAnyAttack(Minecraft minecraft, LivingEntity target, int heldSlot) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return -1;
        }
        // Every hit that goes out holding a mace is logged too, swapped or not (see MaceLog).
        boolean holdingMace = heldSlot >= 0 && heldSlot < 9 && player.getInventory().getItem(heldSlot).is(Items.MACE);
        if (!enabled || Mc.screen(minecraft) != null || !Settings.combatAllowed(minecraft)) {
            if (holdingMace) {
                MaceLog.attack(minecraft, target, heldSlot, heldSlot, "held, Mace Swap off");
            }
            return -1;
        }
        // A raised shield takes the hit, slam and all; leave it to Auto Stun or a plain hit.
        if (AutoStun.blockingToward(minecraft, target)) {
            MaceLog.attack(minecraft, target, holdingMace ? heldSlot : -1, heldSlot, "not swapped: shield up toward you");
            return -1;
        }
        // Your client can send two attacks for one click; the second one lands in the
        // target's damage immunity anyway, so one swap is enough.
        long now = System.nanoTime() / 1_000_000;
        if (target.getId() == lastTargetId && now - lastSwapMs < REPEAT_MS) {
            return -1;
        }
        int mace = bestMace(player);
        if (mace < 0) {
            return -1;
        }
        // On the ground (a crit, a small drop): the Breach mace, if their armor makes it worth it.
        if (groundBreach && player.fallDistance < WORTH_FALL && !player.isFallFlying()) {
            int breach = findMace(player, Enchantments.BREACH);
            if (breach >= 0 && target.getArmorValue() >= BREACH_ARMOR.low()) {
                if (breach == heldSlot) {
                    MaceLog.attack(minecraft, target, breach, heldSlot, "already held (Breach, ground hit)");
                    return -1;
                }
                lastTargetId = target.getId();
                lastSwapMs = now;
                MaceLog.attack(minecraft, target, breach, heldSlot, "swapped in (Breach, ground hit, armor "
                        + target.getArmorValue() + ")");
                return breach;
            }
        }
        // Only a slam worth more than about 3 hearts gets the mace: a plain mace hit or a short
        // drop does next to nothing through armor, less than the weapon you hold.
        if (player.fallDistance < WORTH_FALL || player.isFallFlying()) {
            if (holdingMace) {
                MaceLog.attack(minecraft, target, heldSlot, heldSlot, "held, fall under " + WORTH_FALL);
            } else if (player.fallDistance > SMASH_FALL_DISTANCE || player.isFallFlying()) {
                UraniumLog.log(String.format(java.util.Locale.ROOT,
                        "mace swap: not swapped on %s, %s", target.getName().getString(), player.isFallFlying()
                                ? "gliding (no slam while flying an elytra)"
                                : "fell only " + String.format(java.util.Locale.ROOT, "%.1f", player.fallDistance)
                                        + " blocks, a swap needs " + WORTH_FALL));
            }
            return -1;
        }
        if (mace == heldSlot) {
            MaceLog.attack(minecraft, target, mace, heldSlot, "already held");
            return -1;
        }
        lastTargetId = target.getId();
        lastSwapMs = now;
        MaceLog.attack(minecraft, target, mace, heldSlot, "swapped in");
        return mace;
    }

    /** From the input loop: the preswap, and the swap back once the drop is over. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            preswapFrom = -1;
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        int held = player.getInventory().getSelectedSlot();
        if (preswapFrom >= 0) {
            boolean over = player.onGround() || player.isInWater() || now - preswapAtMs > 4000
                    || !player.isFallFlying() && player.fallDistance < 1 && now - preswapAtMs > 150;
            if (over) {
                if (swapBack && held == preswapMace && preswapFrom != held && Mc.screen(minecraft) == null) {
                    player.getInventory().setSelectedSlot(preswapFrom);
                    UraniumLog.log("mace swap: preswap over, back to hotbar " + (preswapFrom + 1));
                }
                preswapFrom = -1;
            }
            return;
        }
        if (!enabled || !preswap || Mc.screen(minecraft) != null || !Settings.combatAllowed(minecraft)) {
            return;
        }
        boolean diving = player.isFallFlying() && player.getDeltaMovement().y < -0.3;
        boolean falling = !player.isFallFlying() && !player.onGround() && player.getDeltaMovement().y < 0
                && player.fallDistance > SMASH_FALL_DISTANCE;
        if (!diving && !falling) {
            return;
        }
        // Diving on an elytra ends in a slam once Elytra Mace takes it off: Density first then too.
        int density = findMace(player, Enchantments.DENSITY);
        int mace = density >= 0 && (diving || isSlam(player)) ? density : bestMace(player);
        if (mace < 0 || mace == held) {
            return;
        }
        LivingEntity target = targetBelow(minecraft, player, PRESWAP_RANGE.tenths());
        if (target == null) {
            return;
        }
        // Only if the fall by the time you reach them will be worth the mace.
        double fallAtHit = player.fallDistance + Math.max(0, player.getY() - target.getBoundingBox().maxY);
        if (fallAtHit < WORTH_FALL) {
            return;
        }
        preswapFrom = held;
        preswapMace = mace;
        preswapAtMs = now;
        player.getInventory().setSelectedSlot(mace);
        String kind = describe(player.getInventory().getItem(mace));
        SpearDash.setStatus("Preswap: " + kind);
        UraniumLog.log(String.format(java.util.Locale.ROOT, "mace swap: preswap to %s %d (%s onto %s, %.1f blocks away)",
                kind, mace + 1, diving ? "diving" : "falling", target.getName().getString(),
                Math.sqrt(target.getBoundingBox().distanceToSqr(player.position()))));
    }

    /** The nearest player or mob under you (or ahead and under you), within range now or a moment from now. */
    static LivingEntity targetBelow(Minecraft minecraft, LocalPlayer player, double range) {
        net.minecraft.world.phys.Vec3 here = player.position();
        net.minecraft.world.phys.Vec3 soon = here.add(player.getDeltaMovement().scale(5));
        LivingEntity best = null;
        double bestDistance = range * range;
        for (net.minecraft.world.entity.Entity entity : minecraft.level.getEntities(player,
                player.getBoundingBox().inflate(range + 3))) {
            if (!(entity instanceof LivingEntity living) || !living.isAlive() || living.isRemoved()
                    || living instanceof net.minecraft.world.entity.decoration.ArmorStand) {
                continue;
            }
            if (living instanceof net.minecraft.world.entity.player.Player other
                    && (other.isSpectator() || other.isCreative() || UraniumHud.isFriend(other))) {
                continue;
            }
            net.minecraft.world.phys.AABB box = living.getBoundingBox();
            if (box.maxY > here.y + 0.5) {
                continue; // not below you
            }
            double distance = Math.min(box.distanceToSqr(here), box.distanceToSqr(soon));
            if (distance < bestDistance) {
                bestDistance = distance;
                best = living;
            }
        }
        return best;
    }

    static boolean isPreswap() {
        return preswap;
    }

    static void setPreswap(boolean on) {
        preswap = on;
    }

    static void togglePreswap() {
        preswap = !preswap;
    }

    static boolean isGroundBreach() {
        return groundBreach;
    }

    static void setGroundBreach(boolean on) {
        groundBreach = on;
    }

    static void toggleGroundBreach() {
        groundBreach = !groundBreach;
    }

    static boolean isSwapBack() {
        return swapBack;
    }

    static void setSwapBack(boolean on) {
        swapBack = on;
    }

    static void toggleSwapBack() {
        swapBack = !swapBack;
    }

    /** After AttackHook sent an attack with the mace, on the render thread. */
    static void afterAnyAttack(Minecraft minecraft, int previousSlot, int maceSlot, LivingEntity target) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        InputLoop.guardSwitchBack(previousSlot, maceSlot);
        String kind = describe(player.getInventory().getItem(maceSlot));
        SpearDash.setStatus(kind + " hit");
        UraniumLog.log("mace swap: hotbar " + (previousSlot + 1) + " -> " + kind + " " + (maceSlot + 1)
                + " -> back to " + (previousSlot + 1) + (isSlam(player) ? " (slam)" : "")
                + " on " + target.getName().getString());
    }

    /** The best mace for a hit: Density for a slam, else Breach, else any mace; -1 if you have none. */
    static int bestMace(LocalPlayer player) {
        if (isSlam(player)) {
            int density = findMace(player, Enchantments.DENSITY);
            if (density >= 0) {
                return density;
            }
        }
        int breach = findMace(player, Enchantments.BREACH);
        return breach >= 0 ? breach : findMace(player, null);
    }

    static boolean isSlam(LocalPlayer player) {
        return player.fallDistance > SMASH_FALL_DISTANCE && !player.isFallFlying();
    }

    /** First hotbar mace with the enchantment, or any mace if it is null. */
    private static int findMace(LocalPlayer player, ResourceKey<Enchantment> enchantment) {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(Items.MACE) && (enchantment == null || hasEnchantment(stack, enchantment))) {
                return slot;
            }
        }
        return -1;
    }

    private static boolean hasEnchantment(ItemStack stack, ResourceKey<Enchantment> enchantment) {
        return enchantmentLevel(stack, enchantment) > 0;
    }

    static int enchantmentLevel(ItemStack stack, ResourceKey<Enchantment> enchantment) {
        ItemEnchantments enchantments = stack.getEnchantments();
        for (Holder<Enchantment> holder : enchantments.keySet()) {
            if (holder.unwrapKey().filter(enchantment::equals).isPresent()) {
                return enchantments.getLevel(holder);
            }
        }
        return 0;
    }

    static String describe(ItemStack mace) {
        if (hasEnchantment(mace, Enchantments.DENSITY)) {
            return "Density mace";
        }
        return hasEnchantment(mace, Enchantments.BREACH) ? "Breach mace" : "Mace";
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

    /** Turns the module off when this injection is unloaded. */
    static void reset() {
        enabled = false;
        preswapFrom = -1;
    }
}
