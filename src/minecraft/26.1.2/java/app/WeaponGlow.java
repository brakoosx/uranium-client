package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.item.ItemStack;

/**
 * Kill Aura's "Light up weapon": while Kill Aura is on, whatever you hold lights up.
 * - The item gets the enchanted shimmer (on your side only), in your hand and the hotbar.
 * - Its hotbar slot gets a soft purple glow that breathes, so enchanted gear (which
 *   already shimmers) still shows it, and a faint purple light sits where your hand is.
 * The shimmer comes off when Kill Aura goes off, you switch items, open a menu (so nothing
 * odd is ever sent with an inventory click) or are in creative.
 */
final class WeaponGlow {
    private static volatile boolean enabled = true;
    // Render thread only: the stack we gave the shimmer, and what it had before.
    private static ItemStack lit;
    private static Boolean before;

    private WeaponGlow() {}

    private static boolean active(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        return enabled && KillAura.isEnabled() && player != null && !player.getMainHandItem().isEmpty();
    }

    /** From the input loop: puts the shimmer on the held item, or takes it off. */
    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        ItemStack held = player == null ? null : player.getMainHandItem();
        boolean shimmer = active(minecraft) && Mc.screen(minecraft) == null && !player.isCreative();
        if (lit != null && (!shimmer || lit != held)) {
            restore();
        }
        if (shimmer && lit == null && held != null && !held.isEmpty()) {
            before = held.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
            lit = held;
        }
    }

    private static void restore() {
        if (lit != null) {
            if (before == null) {
                lit.remove(DataComponents.ENCHANTMENT_GLINT_OVERRIDE);
            } else {
                lit.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, before);
            }
        }
        lit = null;
        before = null;
    }

    /** From the HUD: the glow on the hotbar slot and by your hand. */
    static void draw(GuiGraphicsExtractor graphics, Minecraft minecraft) {
        if (!active(minecraft) || Mc.hudHidden(minecraft)) {
            return;
        }
        float breathe = (float) (0.55 + 0.45 * Math.sin(System.nanoTime() / 2.5e8));
        int w = graphics.guiWidth();
        int h = graphics.guiHeight();
        int slot = minecraft.player.getInventory().getSelectedSlot();
        if (slot >= 0 && slot < 9) {
            int x = w / 2 - 91 + slot * 20;
            int y = h - 22;
            // Rings that fade outward around the selected slot.
            for (int ring = 0; ring < 4; ring++) {
                int alpha = Math.round((0x70 - ring * 0x18) * breathe);
                ring(graphics, x - ring, y - ring, x + 22 + ring, y + 22 + ring, (alpha << 24) | 0x913DE2);
            }
            graphics.fill(x + 1, y + 1, x + 21, y + 21, (Math.round(0x22 * breathe) << 24) | 0x913DE2);
        }
        if (minecraft.options.getCameraType().isFirstPerson()) {
            // A faint light low on the right, where your hand holds it.
            int cx = w - w / 5;
            int cy = h - h / 6;
            for (int r = 60; r > 0; r -= 6) {
                int alpha = Math.round(0x0A * breathe * (1 - r / 70F) + 2);
                graphics.fill(cx - r * 2, cy - r, cx + r * 2, cy + r, (alpha << 24) | 0x913DE2);
            }
        }
    }

    private static void ring(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(x1, y1, x2, y1 + 1, color);
        graphics.fill(x1, y2 - 1, x2, y2, color);
        graphics.fill(x1, y1 + 1, x1 + 1, y2 - 1, color);
        graphics.fill(x2 - 1, y1 + 1, x2, y2 - 1, color);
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
        restore();
    }
}
