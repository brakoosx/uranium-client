package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.protocol.game.ServerboundPlayerCommandPacket;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.ItemAttributeModifiers;
import net.minecraft.world.item.equipment.Equippable;

/**
 * Elytra Swap: on its bind, swaps what you wear on your chest between an elytra and the best
 * chestplate in your hotbar, the way right-clicking the hotbar item puts it on (the worn one
 * goes to that hotbar slot), then switches back to what you held. Swap delay, Use delay
 * and Swap back put a random pause in their range before each step.
 */
final class ElytraSwap {
    private static volatile boolean enabled;
    private static volatile int keyCode = -1;
    private static volatile int mouseButton = -1;
    private static volatile boolean awaitingBinding;
    static final Num SWAP_DELAY = Num.ms(0, 0, 300);
    static final Num USE_DELAY = Num.ms(0, 0, 300);
    static final Num SWAP_BACK = Num.ms(0, 0, 500);
    private static final SwapAction ACTION = new SwapAction();
    static final Num REPLACE_AT = Num.value(10, 100, 1, " left");
    private static final int CHEST_SLOT = 6;
    private static volatile boolean replace;
    private static boolean warnedNoSpare;
    private static long nextReplaceMs;

    private ElytraSwap() {}

    /** Runs from its bind; true if it swapped, so the press is used up. */
    static boolean activate(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null || minecraft.gameMode == null || Mc.screen(minecraft) != null) {
            return false;
        }
        if (ACTION.busy()) {
            return true; // the last swap is still on its way
        }
        boolean wearingElytra = player.getItemBySlot(EquipmentSlot.CHEST).is(Items.ELYTRA);
        int slot = -1;
        double bestArmor = 0;
        for (int i = 0; i < 9; i++) {
            ItemStack stack = player.getInventory().getItem(i);
            if (!wearingElytra && stack.is(Items.ELYTRA)) {
                slot = i;
                break;
            }
            double armor = wearingElytra ? chestArmor(stack) : 0;
            if (armor > bestArmor) {
                slot = i;
                bestArmor = armor;
            }
        }
        if (slot < 0) {
            SpearDash.setStatus(wearingElytra ? "No chestplate in hotbar" : "No elytra in hotbar");
            return false;
        }
        ACTION.start(minecraft, slot, true, SWAP_DELAY, USE_DELAY, SWAP_BACK, game -> {
            game.gameMode.useItem(game.player, InteractionHand.MAIN_HAND);
            return true;
        }, (game, worn, from, used) -> {
            InputLoop.stopGuard();
            if (worn) {
                SpearDash.setStatus(wearingElytra ? "Chestplate on" : "Elytra on");
                UraniumLog.log("elytra swap: " + (wearingElytra ? "chestplate" : "elytra") + " from hotbar " + (used + 1));
            }
        });
        return true;
    }

    /** Called from the input loop: the steps of a delayed swap. */
    static void update(Minecraft minecraft) {
        ACTION.update(minecraft);
        replaceWornOut(minecraft);
    }

    /**
     * Replace worn-out: an elytra down to Replace at gets swapped for your freshest spare. Mid
     * flight it waits until 2 are left (at 1 it stops working and you fall), swaps then and
     * opens the glide again if it closed. A spare only in the inventory goes through your held
     * hotbar slot and everything goes back. No spare: one warning.
     */
    private static void replaceWornOut(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (!enabled || !replace || player == null || minecraft.gameMode == null || Mc.screen(minecraft) != null
                || player.isCreative() || HuntFiles.onHypixel(minecraft)) {
            return;
        }
        ItemStack chest = player.getItemBySlot(EquipmentSlot.CHEST);
        if (!chest.is(Items.ELYTRA)) {
            warnedNoSpare = false;
            return;
        }
        int left = chest.getMaxDamage() - chest.getDamageValue();
        boolean flying = player.isFallFlying();
        long now = System.nanoTime() / 1_000_000;
        if ((flying ? left > 2 : left > REPLACE_AT.low()) || now < nextReplaceMs) {
            return;
        }
        nextReplaceMs = now + 1000;
        int best = -1;
        int bestLeft = Math.max(left, REPLACE_AT.low());
        for (int slot = 0; slot < 36; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            int spareLeft = stack.getMaxDamage() - stack.getDamageValue();
            if (stack.is(Items.ELYTRA) && spareLeft > bestLeft) {
                best = slot;
                bestLeft = spareLeft;
            }
        }
        if (best < 0) {
            if (!warnedNoSpare) {
                warnedNoSpare = true;
                SpearDash.setStatus("Elytra at " + left + ", no spare to swap in");
                HuntFiles.tell(minecraft, "Elytra at " + left + " durability and no spare elytra on you");
            }
            return;
        }
        int id = player.inventoryMenu.containerId;
        int held = player.getInventory().getSelectedSlot();
        if (best < 9) {
            // Chest slot (6) and that hotbar slot trade places.
            minecraft.gameMode.handleContainerInput(id, CHEST_SLOT, best, ContainerInput.SWAP, player);
        } else {
            // Through the held slot: spare to hotbar, onto your chest, the old one back where the spare was.
            minecraft.gameMode.handleContainerInput(id, best, held, ContainerInput.SWAP, player);
            minecraft.gameMode.handleContainerInput(id, CHEST_SLOT, held, ContainerInput.SWAP, player);
            minecraft.gameMode.handleContainerInput(id, best, held, ContainerInput.SWAP, player);
        }
        warnedNoSpare = false;
        SpearDash.setStatus("Fresh elytra on (" + bestLeft + " left)");
        UraniumLog.log("elytra swap: worn-out elytra (" + left + ") replaced from " + (best < 9 ? "hotbar " + (best + 1)
                : "inventory slot " + best) + (flying ? " mid-flight" : ""));
        if (flying && !player.isFallFlying() && !player.onGround()) {
            player.connection.send(new ServerboundPlayerCommandPacket(player, ServerboundPlayerCommandPacket.Action.START_FALL_FLYING));
        }
    }

    /** Armor points of a chestplate; 0 for anything else. */
    private static double chestArmor(ItemStack stack) {
        Equippable equippable = stack.get(DataComponents.EQUIPPABLE);
        ItemAttributeModifiers modifiers = stack.get(DataComponents.ATTRIBUTE_MODIFIERS);
        if (equippable == null || equippable.slot() != EquipmentSlot.CHEST || modifiers == null) {
            return 0;
        }
        return modifiers.compute(Attributes.ARMOR, 0, EquipmentSlot.CHEST);
    }

    static boolean isEnabled() {
        return enabled;
    }

    static boolean isReplace() {
        return replace;
    }

    static void setReplace(boolean on) {
        replace = on;
    }

    static void toggleReplace() {
        replace = !replace;
    }

    static void setEnabled(boolean on) {
        enabled = on;
    }

    static void toggleEnabled() {
        enabled = !enabled;
    }

    static int keyCode() {
        return keyCode;
    }

    static int mouseButton() {
        return mouseButton;
    }

    static void setBinding(int key, int button) {
        keyCode = key;
        mouseButton = button;
    }

    static void bindKeyboard(int key) {
        keyCode = key;
        mouseButton = -1;
        awaitingBinding = false;
    }

    static void bindMouse(int button) {
        mouseButton = button;
        awaitingBinding = false;
    }

    static boolean isAwaitingBinding() {
        return awaitingBinding;
    }

    static void awaitBinding() {
        awaitingBinding = true;
    }

    static void cancelBinding() {
        awaitingBinding = false;
    }

    static void reset(Minecraft minecraft) {
        ACTION.cancel(minecraft);
        enabled = false;
        awaitingBinding = false;
    }
}
