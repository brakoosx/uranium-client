package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.entity.ai.attributes.AttributeModifier;
import net.minecraft.world.entity.ai.attributes.Attributes;

/**
 * Reach: your crosshair reaches players and mobs farther away, so you can hit them from there.
 * A normal server takes a hit up to 3 blocks past its own reach (6 in all, measured to their
 * hitbox) to allow for lag; past that it quietly drops the hit, so Reach stops at 6. Blocks
 * too: 1 more block for breaking and placing (5.5), the slack the server gives blocks.
 * - Done through your reach stat, on your side only. The server sends your stats again now and
 *   then (gear changes), which wipes it; it goes straight back on.
 * - Creative already reaches farther: only a longer setting changes anything there.
 * - Spears keep their own reach (Reach Swap uses that).
 * - Off on Hypixel and on servers where combat modules are off. Anticheats can still notice
 *   long hits; this doesn't try to hide them.
 */
final class Reach {
    static final Num ENTITY = Num.tenths(4.0, 6.0, " blocks");
    private static final double BLOCK_EXTRA = 1.0;
    private static final Identifier ID = Identifier.fromNamespaceAndPath("uranium", "reach");
    private static volatile boolean enabled;
    private static volatile boolean blocks;

    private Reach() {}

    static void update(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        boolean on = enabled && minecraft.level != null && !HuntFiles.onHypixel(minecraft)
                && Settings.combatAllowed(minecraft);
        apply(player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE), on, ENTITY.tenths(), false);
        apply(player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE), on && blocks, 0, true);
    }

    /** Puts the extra on (or takes it off), only when it changed. */
    private static void apply(AttributeInstance range, boolean on, double total, boolean addOne) {
        if (range == null) {
            return;
        }
        AttributeModifier current = range.getModifier(ID);
        double without = range.getValue() - (current == null ? 0 : current.amount());
        double extra = !on ? 0 : addOne ? BLOCK_EXTRA : Math.max(0, total - without);
        if (current != null && Math.abs(current.amount() - extra) < 1e-6) {
            return;
        }
        range.removeModifier(ID);
        if (extra > 0) {
            range.addTransientModifier(new AttributeModifier(ID, extra, AttributeModifier.Operation.ADD_VALUE));
        }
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

    static boolean isBlocks() {
        return blocks;
    }

    static void setBlocks(boolean on) {
        blocks = on;
    }

    static void toggleBlocks() {
        blocks = !blocks;
    }

    static void reset() {
        enabled = false;
        LocalPlayer player = Minecraft.getInstance().player;
        if (player != null) {
            AttributeInstance entity = player.getAttribute(Attributes.ENTITY_INTERACTION_RANGE);
            AttributeInstance block = player.getAttribute(Attributes.BLOCK_INTERACTION_RANGE);
            if (entity != null) {
                entity.removeModifier(ID);
            }
            if (block != null) {
                block.removeModifier(ID);
            }
        }
    }
}
