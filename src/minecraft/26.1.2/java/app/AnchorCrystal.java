package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.effect.MobEffects;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.boss.enderdragon.EndCrystal;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.RespawnAnchorBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;
import org.lwjgl.glfw.GLFW;

/**
 * Anchor Crystal: silent swaps for anchors and crystals. Every swap happens inside one frame
 * (pick the slot, click, pick your slot again), so your hotbar never shows it.
 * - Anchor: you place a respawn anchor and it charges it with glowstone, then sets it off with
 *   a totem in your hand (with any other item if you have no totem), then back to your slot.
 *   Not in the Nether, where an anchor sets your spawn instead of blowing up. Not while you
 *   sneak (a sneaking click doesn't use the block). An anchor that's already charged is just
 *   set off.
 * - Crystal: you place obsidian and it puts a crystal on it and breaks it at once. Keep right
 *   click held on that obsidian and it keeps going, at Speed crystals a second. Bedrock works
 *   too. A crystal from your offhand needs no swap. With Weakness it hits with your sword or
 *   axe. While it runs, the game's own right click is held back so no more obsidian goes down.
 * Your crosshair has to stay on the block: every click goes where you really look. Off on
 * Hypixel and on servers where combat modules are off.
 *
 * Macro mode: no silent swaps. It presses your own hotbar keys, right click and left click,
 * one press a tick, and the game does each switch and click itself, exactly as if your
 * fingers did it (the switches show). Crystals have to be in the hotbar then (with obsidian
 * in your hand a right click would place obsidian, not the offhand crystal), and the crystal
 * is hit with left click, so your crosshair has to be on it. At the end your slot goes back.
 */
final class AnchorCrystal {
    static final Num SPEED = Num.value(10, 20, 1, " crystals/s");
    // A placed anchor or obsidian has this long to show up under your crosshair after the click.
    private static final long PLACE_WINDOW_MS = 600;
    // A crystal that doesn't show up this long after placing: try again.
    private static final long CRYSTAL_WAIT_MS = 400;
    private static final long HIT_AGAIN_MS = 150;
    private static volatile boolean enabled;
    private static volatile boolean anchor = true;
    private static volatile boolean crystal = true;
    // Render thread only.
    private static boolean rightWasDown;
    private static long pressAtMs;
    private static Item pressItem;
    private static BlockPos base;
    private static boolean firstBroken;
    private static long baseSinceMs;
    private static long lastPlaceMs;
    private static long lastHitMs;
    private static int lastHitId = -1;
    // Macro mode: one press a tick; the slot to go back to; the anchor steps.
    private static volatile boolean macro;
    private static int lastPressTick = Integer.MIN_VALUE;
    private static int backSlot = -1;
    private static int pendingBack = -1;
    private static BlockPos anchorPos;
    private static int anchorStep;
    private static long noAimSinceMs;
    // The obsidian last crystalled, for a moment after: a fast click on it crystals it again.
    private static BlockPos lastBase;
    private static long lastBaseUntil;
    // Never stuck: a new player object or this long without a step ends the sequence.
    private static final long STUCK_MS = 2500;
    private static LocalPlayer lastPlayer;
    private static long busySinceMs;
    private static long lastActMs;

    private AnchorCrystal() {}

    /** A sequence is running: Fast Use and Drag Click stay out of the way, your clicks are held back. */
    static boolean isBusy() {
        return base != null || anchorStep > 0 || pendingBack >= 0;
    }

    /**
     * Your right click, as you press it: true when the game must not act on it.
     * - Mid-sequence (a macro step, the crystal loop): it would land on whatever slot is in
     *   your hand that moment (glowstone, crystals, obsidian), the way fast clicks gave double
     *   rails. The loop still sees your button, so holding or clicking keeps it going.
     * - Clicking fast on the obsidian you just crystalled, obsidian in hand: the game would put
     *   more obsidian on top and the next crystal would go up there. It crystals that same
     *   block again instead.
     */
    static boolean eatsUse(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || Mc.screen(minecraft) != null) {
            return false;
        }
        if (isBusy()) {
            if (ours(player.getMainHandItem())) {
                return true;
            }
            // You picked something else yourself (a pearl, food, a bow): that click is yours.
            cancel(minecraft);
            return false;
        }
        return crystal && lastBase != null && System.currentTimeMillis() < lastBaseUntil
                && player.getMainHandItem().is(Items.OBSIDIAN)
                && minecraft.hitResult instanceof BlockHitResult block && minecraft.hitResult.getType() == HitResult.Type.BLOCK
                && block.getBlockPos().equals(lastBase);
    }

    /** The items a sequence has out; only clicks with one of these are ever held back. */
    private static boolean ours(ItemStack stack) {
        return stack.is(Items.OBSIDIAN) || stack.is(Items.RESPAWN_ANCHOR) || stack.is(Items.GLOWSTONE)
                || stack.is(Items.END_CRYSTAL) || stack.is(Items.TOTEM_OF_UNDYING);
    }

    /** Drops whatever is running and gives your right click back as your finger has it. */
    private static void cancel(Minecraft minecraft) {
        boolean was = isBusy();
        stop();
        anchorStep = 0;
        anchorPos = null;
        pendingBack = -1;
        backSlot = -1;
        if (was) {
            Mc.key(minecraft, minecraft.options.keyUse, Mc.screen(minecraft) == null
                    && WTap.physicallyDown(minecraft, minecraft.options.keyUse));
        }
    }

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        long clock = System.currentTimeMillis();
        if (player != lastPlayer) {
            // Died, respawned or changed world: the old sequence (and its tick count) is over.
            lastPlayer = player;
            lastPressTick = Integer.MIN_VALUE;
            cancel(minecraft);
        }
        if (!isBusy()) {
            busySinceMs = clock;
        } else if (clock - Math.max(busySinceMs, lastActMs) > STUCK_MS) {
            UraniumLog.log("anchor crystal: nothing happened for " + STUCK_MS + " ms, right click given back");
            cancel(minecraft);
        }
        if (!enabled || player == null || minecraft.level == null || minecraft.gameMode == null
                || Mc.screen(minecraft) != null || HuntFiles.onHypixel(minecraft) || !Settings.combatAllowed(minecraft)) {
            cancel(minecraft);
            rightWasDown = false;
            return;
        }
        long now = System.currentTimeMillis();
        boolean rightDown = GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), GLFW.GLFW_MOUSE_BUTTON_RIGHT)
                == GLFW.GLFW_PRESS;
        if (rightDown && !rightWasDown) {
            ItemStack held = player.getMainHandItem();
            pressAtMs = now;
            pressItem = held.is(Items.RESPAWN_ANCHOR) ? Items.RESPAWN_ANCHOR
                    : held.is(Items.OBSIDIAN) ? Items.OBSIDIAN : null;
        }
        rightWasDown = rightDown;
        HitResult hit = minecraft.hitResult;
        boolean fresh = pressItem != null && now - pressAtMs <= PLACE_WINDOW_MS;
        if (fresh && hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK) {
            BlockState state = minecraft.level.getBlockState(block.getBlockPos());
            if (anchor && pressItem == Items.RESPAWN_ANCHOR && state.is(Blocks.RESPAWN_ANCHOR) && anchorStep == 0) {
                pressItem = null;
                if (macro) {
                    startAnchorMacro(minecraft, player, block, state);
                } else {
                    blowAnchor(minecraft, player, block, state);
                }
            } else if (crystal && pressItem == Items.OBSIDIAN && state.is(Blocks.OBSIDIAN) && base == null) {
                pressItem = null;
                base = block.getBlockPos();
                baseSinceMs = now;
                firstBroken = false;
                lastPlaceMs = 0;
                noAimSinceMs = 0;
                backSlot = player.getInventory().getSelectedSlot();
            }
        }
        if (macro) {
            macroStep(minecraft, player, hit, rightDown, now);
        } else if (base != null) {
            crystalLoop(minecraft, player, hit, rightDown, now);
        }
    }

    /** Macro mode: at most one press a tick, after the game has acted on the last one. */
    private static void macroStep(Minecraft minecraft, LocalPlayer player, HitResult hit, boolean rightDown, long now) {
        if (isBusy()) {
            // A held right click repeats every 4 ticks with whatever is in your hand: not now.
            Mc.key(minecraft, minecraft.options.keyUse, false);
        }
        // The same tick, not "a later one": the count starts again at 0 when you respawn.
        if (player.tickCount == lastPressTick || Cart.macroBusy(player)) {
            return;
        }
        if (anchorStep > 0) {
            anchorMacro(minecraft, player, hit);
        } else if (base != null) {
            crystalMacro(minecraft, player, hit, rightDown, now);
        } else if (pendingBack >= 0) {
            int back = pendingBack;
            pendingBack = -1;
            if (ours(player.getMainHandItem()) && Cart.heldSlot(player) != back) {
                press(minecraft, player, back);
            }
        }
    }

    private static void startAnchorMacro(Minecraft minecraft, LocalPlayer player, BlockHitResult click, BlockState state) {
        if (HuntFiles.dimension(HuntFiles.key(minecraft)).equals("the_nether")) {
            SpearDash.setStatus("Anchor: sets your spawn in the Nether, no blast");
            return;
        }
        if (player.isShiftKeyDown()) {
            SpearDash.setStatus("Anchor: let go of sneak, a sneaking click doesn't use it");
            return;
        }
        boolean charged = state.getValue(RespawnAnchorBlock.CHARGE) > 0;
        if (!charged && hotbar(player, Items.GLOWSTONE) < 0) {
            SpearDash.setStatus("Anchor: no glowstone in your hotbar");
            return;
        }
        anchorPos = click.getBlockPos();
        backSlot = player.getInventory().getSelectedSlot();
        // 1 pick glowstone, 2 right click, 3 pick the totem, 4 right click.
        anchorStep = charged ? 3 : 1;
    }

    private static void anchorMacro(Minecraft minecraft, LocalPlayer player, HitResult hit) {
        boolean aimed = hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                && block.getBlockPos().equals(anchorPos)
                && minecraft.level.getBlockState(anchorPos).is(Blocks.RESPAWN_ANCHOR);
        if (!aimed || player.isShiftKeyDown()) {
            SpearDash.setStatus("Anchor: stopped, crosshair left the anchor");
            finishMacro();
            return;
        }
        switch (anchorStep) {
            case 1 -> {
                press(minecraft, player, hotbar(player, Items.GLOWSTONE));
                anchorStep = 2;
            }
            case 2 -> {
                use(minecraft, player);
                anchorStep = 3;
            }
            case 3 -> {
                int totem = hotbar(player, Items.TOTEM_OF_UNDYING);
                if (totem >= 0) {
                    press(minecraft, player, totem);
                } else if (player.getInventory().getItem(Cart.heldSlot(player)).is(Items.GLOWSTONE)) {
                    press(minecraft, player, backSlot); // glowstone would only charge it more
                }
                anchorStep = 4;
            }
            default -> {
                use(minecraft, player);
                SpearDash.setStatus(hotbar(player, Items.TOTEM_OF_UNDYING) >= 0 ? "Anchor: boom (totem)"
                        : "Anchor: boom (no totem in hotbar)");
                UraniumLog.log("anchor crystal: macro charged and set off the anchor at " + anchorPos.toShortString());
                finishMacro();
            }
        }
    }

    private static void crystalMacro(Minecraft minecraft, LocalPlayer player, HitResult hit, boolean rightDown, long now) {
        BlockState state = minecraft.level.getBlockState(base);
        if (!state.is(Blocks.OBSIDIAN) && !state.is(Blocks.BEDROCK)
                || firstBroken && !rightDown || !firstBroken && now - baseSinceMs > 2000) {
            finishMacro();
            return;
        }
        EndCrystal onTop = crystalOn(minecraft, base);
        boolean onBase = hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                && block.getBlockPos().equals(base);
        boolean onCrystal = onTop != null && hit instanceof EntityHitResult entityHit && entityHit.getEntity() == onTop;
        if (!onBase && !onCrystal) {
            // A moment off is fine (the crystal popping in and out moves what you point at).
            if (noAimSinceMs == 0) {
                noAimSinceMs = now;
            } else if (now - noAimSinceMs > 500) {
                finishMacro();
            }
            return;
        }
        noAimSinceMs = 0;
        int held = Cart.heldSlot(player);
        if (onTop != null) {
            if (!onCrystal) {
                return; // the crystal is there but you're not pointing at it: left click would mine the obsidian
            }
            int weapon = player.hasEffect(MobEffects.WEAKNESS) ? weaponSlot(player) : -1;
            if (weapon >= 0 && held != weapon) {
                press(minecraft, player, weapon);
                return;
            }
            if (onTop.getId() != lastHitId || now - lastHitMs > HIT_AGAIN_MS) {
                net.minecraft.client.KeyMapping.click(com.mojang.blaze3d.platform.InputConstants.getKey(
                        minecraft.options.keyAttack.saveString()));
                lastPressTick = player.tickCount;
                lastActMs = now;
                lastHitId = onTop.getId();
                lastHitMs = now;
                firstBroken = true;
            }
            return;
        }
        long gap = 1000L / Math.max(1, SPEED.low());
        if (now - lastPlaceMs < Math.max(gap, lastPlaceMs > lastHitMs ? CRYSTAL_WAIT_MS : 0)) {
            return;
        }
        int crystals = hotbar(player, Items.END_CRYSTAL);
        if (crystals < 0) {
            SpearDash.setStatus("Crystal macro: put end crystals in your hotbar");
            finishMacro();
            return;
        }
        if (held != crystals) {
            press(minecraft, player, crystals);
            return;
        }
        if (onBase && spotFree(minecraft, base)) {
            use(minecraft, player);
            lastPlaceMs = now;
        }
    }

    private static void press(Minecraft minecraft, LocalPlayer player, int slot) {
        if (slot < 0) {
            return;
        }
        Cart.pressSlot(minecraft, player, slot);
        lastPressTick = player.tickCount;
        lastActMs = System.currentTimeMillis();
    }

    private static void use(Minecraft minecraft, LocalPlayer player) {
        Cart.pressUse(minecraft, player);
        lastPressTick = player.tickCount;
        lastActMs = System.currentTimeMillis();
    }

    /** Done: your slot goes back on the next tick. */
    private static void finishMacro() {
        if (backSlot >= 0) {
            pendingBack = backSlot;
        }
        backSlot = -1;
        anchorStep = 0;
        anchorPos = null;
        stop();
    }

    private static void blowAnchor(Minecraft minecraft, LocalPlayer player, BlockHitResult click, BlockState state) {
        if (HuntFiles.dimension(HuntFiles.key(minecraft)).equals("the_nether")) {
            SpearDash.setStatus("Anchor: sets your spawn in the Nether, no blast");
            return;
        }
        if (player.isShiftKeyDown()) {
            SpearDash.setStatus("Anchor: let go of sneak, a sneaking click doesn't use it");
            return;
        }
        if (state.getValue(RespawnAnchorBlock.CHARGE) == 0) {
            int glowstone = hotbar(player, Items.GLOWSTONE);
            if (glowstone < 0) {
                SpearDash.setStatus("Anchor: no glowstone in your hotbar");
                return;
            }
            useWith(minecraft, player, glowstone, click);
        }
        // Any item but glowstone sets a charged anchor off; a totem keeps you alive if it's close.
        int totem = hotbar(player, Items.TOTEM_OF_UNDYING);
        int with = totem >= 0 ? totem : player.getInventory().getSelectedSlot();
        if (player.getInventory().getItem(with).is(Items.GLOWSTONE)) {
            SpearDash.setStatus("Anchor: charged, but nothing to set it off with");
            return;
        }
        useWith(minecraft, player, with, click);
        SpearDash.setStatus(totem >= 0 ? "Anchor: boom (totem)" : "Anchor: boom (no totem in hotbar)");
        UraniumLog.log("anchor crystal: anchor at " + click.getBlockPos().toShortString() + " charged and set off");
    }

    private static void crystalLoop(Minecraft minecraft, LocalPlayer player, HitResult hit, boolean rightDown, long now) {
        BlockState state = minecraft.level.getBlockState(base);
        if (!state.is(Blocks.OBSIDIAN) && !state.is(Blocks.BEDROCK)) {
            stop();
            return;
        }
        // The first click gives one crystal; after that only while right click stays held.
        if (firstBroken && !rightDown || !firstBroken && now - baseSinceMs > 2000) {
            stop();
            return;
        }
        EndCrystal onTop = crystalOn(minecraft, base);
        boolean aimed = hit instanceof BlockHitResult block && hit.getType() == HitResult.Type.BLOCK
                && block.getBlockPos().equals(base)
                || hit instanceof EntityHitResult entityHit && entityHit.getEntity() == onTop && onTop != null;
        if (!aimed) {
            stop();
            return;
        }
        // Hold the game's own right click back, or it keeps placing obsidian.
        Mc.key(minecraft, minecraft.options.keyUse, false);
        if (onTop != null) {
            if (onTop.getId() != lastHitId || now - lastHitMs > HIT_AGAIN_MS) {
                breakCrystal(minecraft, player, onTop);
                lastHitId = onTop.getId();
                lastHitMs = now;
                firstBroken = true;
            }
            return;
        }
        long gap = 1000L / Math.max(1, SPEED.low());
        if (now - lastPlaceMs < Math.max(gap, lastPlaceMs > lastHitMs ? CRYSTAL_WAIT_MS : 0)) {
            return;
        }
        if (!(hit instanceof BlockHitResult block) || !spotFree(minecraft, base)) {
            return;
        }
        if (player.getOffhandItem().is(Items.END_CRYSTAL)) {
            InteractionResult result = minecraft.gameMode.useItemOn(player, InteractionHand.OFF_HAND, block);
            if (Mc.swingsOnClient(result)) {
                Mc.swing(player, InteractionHand.OFF_HAND);
            }
        } else {
            int slot = hotbar(player, Items.END_CRYSTAL);
            if (slot < 0) {
                SpearDash.setStatus("Crystal: no end crystals in your hotbar or offhand");
                stop();
                return;
            }
            useWith(minecraft, player, slot, block);
        }
        lastPlaceMs = now;
    }

    /** A crystal fits: air above, and nothing standing or lying in the two blocks above. */
    private static boolean spotFree(Minecraft minecraft, BlockPos at) {
        BlockPos above = at.above();
        if (!minecraft.level.getBlockState(above).isAir()) {
            return false;
        }
        AABB room = new AABB(above.getX(), above.getY(), above.getZ(), above.getX() + 1, above.getY() + 2, above.getZ() + 1);
        return minecraft.level.getEntities((Entity) null, room).isEmpty();
    }

    private static EndCrystal crystalOn(Minecraft minecraft, BlockPos at) {
        AABB room = new AABB(at.above()).inflate(0.1);
        for (Entity entity : minecraft.level.getEntities((Entity) null, room)) {
            if (entity instanceof EndCrystal found && found.isAlive() && found.blockPosition().equals(at.above())) {
                return found;
            }
        }
        return null;
    }

    private static void breakCrystal(Minecraft minecraft, LocalPlayer player, EndCrystal target) {
        Inventory inventory = player.getInventory();
        int back = inventory.getSelectedSlot();
        int weapon = player.hasEffect(MobEffects.WEAKNESS) ? weaponSlot(player) : -1;
        AttackHook.markOwn(target.getId());
        try {
            if (weapon >= 0 && weapon != back) {
                inventory.setSelectedSlot(weapon);
                SpearDash.sendSelectedSlot(minecraft, false);
            }
            minecraft.gameMode.attack(player, target);
            player.swing(InteractionHand.MAIN_HAND);
        } finally {
            if (inventory.getSelectedSlot() != back) {
                inventory.setSelectedSlot(back);
                SpearDash.sendSelectedSlot(minecraft, false);
            }
        }
        InputLoop.stopGuard();
    }

    /** Pick the slot, click, pick your slot again: all inside one frame, so nothing shows. */
    private static void useWith(Minecraft minecraft, LocalPlayer player, int slot, BlockHitResult click) {
        Inventory inventory = player.getInventory();
        int back = inventory.getSelectedSlot();
        try {
            inventory.setSelectedSlot(slot);
            InteractionResult result = minecraft.gameMode.useItemOn(player, InteractionHand.MAIN_HAND, click);
            if (Mc.swingsOnClient(result)) {
                Mc.swing(player, InteractionHand.MAIN_HAND);
            }
        } finally {
            inventory.setSelectedSlot(back);
            SpearDash.sendSelectedSlot(minecraft, false);
        }
        InputLoop.stopGuard();
    }

    private static int hotbar(LocalPlayer player, Item item) {
        for (int slot = 0; slot < 9; slot++) {
            if (player.getInventory().getItem(slot).is(item)) {
                return slot;
            }
        }
        return -1;
    }

    private static int weaponSlot(LocalPlayer player) {
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(ItemTags.SWORDS) || stack.is(ItemTags.AXES)) {
                return slot;
            }
        }
        return -1;
    }

    private static void stop() {
        if (base != null) {
            lastBase = base;
            lastBaseUntil = System.currentTimeMillis() + 1500;
        }
        base = null;
        firstBroken = false;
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

    static boolean isMacro() {
        return macro;
    }

    static void setMacro(boolean on) {
        macro = on;
    }

    static void toggleMacro() {
        macro = !macro;
    }

    static boolean isAnchor() {
        return anchor;
    }

    static void setAnchor(boolean on) {
        anchor = on;
    }

    static void toggleAnchor() {
        anchor = !anchor;
    }

    static boolean isCrystal() {
        return crystal;
    }

    static void setCrystal(boolean on) {
        crystal = on;
    }

    static void toggleCrystal() {
        crystal = !crystal;
    }

    static void reset() {
        enabled = false;
        stop();
        pressItem = null;
        anchorStep = 0;
        pendingBack = -1;
        backSlot = -1;
        lastPlayer = null;
    }
}
