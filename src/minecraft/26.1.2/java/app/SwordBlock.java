package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.tags.ItemTags;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.component.BlocksAttacks;

/**
 * Sword Block: gives the swords in your hotbar the shield's blocking ability on your side,
 * so right-click raises the sword in the game's blocking pose and the use packet goes out,
 * like 1.8 sword blocking. On a 1.8 server (through ViaVersion) that packet is a real 1.8
 * sword block. A newer server decides blocking itself and doesn't give swords it, so there
 * it is only the look. The server re-sending your items takes it away, so it is put back
 * every tick; turning the module off takes it off again.
 */
final class SwordBlock {
    private static volatile boolean enabled;
    private static BlocksAttacks shieldBlock;
    // Render thread only: whether swords may still carry it (to clean up once after off).
    private static boolean applied;

    private SwordBlock() {}

    /** Called every tick from the input loop. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        if (!enabled) {
            if (applied) {
                for (int slot = 0; slot < 9; slot++) {
                    ItemStack stack = player.getInventory().getItem(slot);
                    if (stack.is(ItemTags.SWORDS) && stack.has(DataComponents.BLOCKS_ATTACKS)
                            && !stack.getPrototype().has(DataComponents.BLOCKS_ATTACKS)) {
                        stack.remove(DataComponents.BLOCKS_ATTACKS);
                    }
                }
                applied = false;
            }
            return;
        }
        if (shieldBlock == null) {
            shieldBlock = new ItemStack(Items.SHIELD).get(DataComponents.BLOCKS_ATTACKS);
            if (shieldBlock == null) {
                return;
            }
        }
        for (int slot = 0; slot < 9; slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.is(ItemTags.SWORDS) && !stack.has(DataComponents.BLOCKS_ATTACKS)) {
                stack.set(DataComponents.BLOCKS_ATTACKS, shieldBlock);
                applied = true;
            }
        }
    }

    /** You hold a sword that can block right now. */
    static boolean canBlock(LocalPlayer player) {
        return enabled && player.getMainHandItem().is(ItemTags.SWORDS);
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
    }
}
