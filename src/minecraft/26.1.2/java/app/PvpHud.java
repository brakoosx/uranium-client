package app;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.item.alchemy.PotionContents;
import net.minecraft.world.item.alchemy.Potions;

/**
 * Old-school 1.8 pot PvP HUD, the kind prison servers fight with. Display only: nothing
 * here clicks, aims or moves for you.
 * - Combo Counter: your hits in a row under the crosshair. Getting hit, or 2.5 s without
 *   a hit, ends the combo; your best one stays beside it.
 * - Pot Counter: healing splash pots, golden apples and pearls left (whole inventory),
 *   by the hotbar, going red when you're down to your last few.
 * - Target HUD: the player you last hit: name, health and absorption bar, armor, distance,
 *   and whether you or they are ahead on health.
 */
final class PvpHud {
    private static final int PURPLE = 0xFFB388FF;
    private static final int PURPLE_DEEP = 0xFF7C4DFF;
    private static final int RED = 0xFFFF5252;
    private static final int GOLD = 0xFFFFD54F;
    private static final int GREY = 0xFFAAAAAA;
    private static final long COMBO_END_MS = 2500;
    // A hit counts if you swung this recently at the one who got hurt.
    private static final long SWING_WINDOW_MS = 350;
    private static final long TARGET_KEEP_MS = 8000;
    private static volatile boolean combo;
    private static volatile boolean pots;
    private static volatile boolean target;
    // Render thread only.
    private static final Map<Integer, Integer> LAST_HURT = new HashMap<>();
    private static int comboCount;
    private static int bestCombo;
    private static long lastHitMs;
    private static long comboBumpMs;
    private static int ownLastHurt;
    private static long swingMs;
    private static int swingTarget = -1;
    private static Player targetPlayer;
    private static long targetMs;

    private PvpHud() {}

    static boolean anyOn() {
        return combo || pots || target;
    }

    /** Called every frame by the HUD: notes hits, then draws whatever is on. */
    static void draw(GuiGraphicsExtractor graphics, Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null || !anyOn() || player.isSpectator()) {
            return;
        }
        track(minecraft, player);
        int w = graphics.guiWidth();
        int h = graphics.guiHeight();
        if (combo) {
            drawCombo(graphics, minecraft, w, h);
        }
        if (pots) {
            drawPots(graphics, minecraft, player, w, h);
        }
        if (target) {
            drawTarget(graphics, minecraft, player, w, h);
        }
    }

    // ---- who hit whom ----

    private static void track(Minecraft minecraft, LocalPlayer player) {
        long now = System.nanoTime() / 1_000_000;
        // Your swing at a player: remember who it was aimed at.
        if (player.swinging && player.swingTime == 0 && minecraft.crosshairPickEntity instanceof Player aimed) {
            swingMs = now;
            swingTarget = aimed.getId();
        }
        // You got hit: the combo is over.
        if (player.hurtTime > ownLastHurt && player.hurtTime >= 9) {
            comboCount = 0;
        }
        ownLastHurt = player.hurtTime;
        for (Player other : minecraft.level.players()) {
            if (other == player) {
                continue;
            }
            int before = LAST_HURT.getOrDefault(other.getId(), 0);
            if (other.hurtTime > before && other.hurtTime >= 9 && other.getId() == swingTarget
                    && now - swingMs < SWING_WINDOW_MS) {
                comboCount = now - lastHitMs > COMBO_END_MS ? 1 : comboCount + 1;
                bestCombo = Math.max(bestCombo, comboCount);
                lastHitMs = now;
                comboBumpMs = now;
                targetPlayer = other;
                targetMs = now;
            }
            LAST_HURT.put(other.getId(), other.hurtTime);
        }
        if (now - lastHitMs > COMBO_END_MS) {
            comboCount = 0;
        }
        if (LAST_HURT.size() > 256) {
            LAST_HURT.clear();
        }
    }

    // ---- combo ----

    private static void drawCombo(GuiGraphicsExtractor graphics, Minecraft minecraft, int w, int h) {
        if (comboCount < 2) {
            return;
        }
        long now = System.nanoTime() / 1_000_000;
        // A little pop each time it goes up, and a fade over the last half second.
        float pop = Math.max(0, 1 - (now - comboBumpMs) / 150F);
        float left = COMBO_END_MS - (now - lastHitMs);
        float fade = Math.max(0.15F, Math.min(1, left / 500F));
        String text = comboCount + " COMBO";
        float scale = 1.25F + 0.35F * pop;
        int color = alpha(comboCount >= 5 ? GOLD : PURPLE, fade);
        graphics.pose().pushMatrix();
        graphics.pose().translate(w / 2.0F, h / 2.0F + 14);
        graphics.pose().scale(scale, scale);
        graphics.centeredText(minecraft.font, text, 0, 0, color);
        graphics.pose().popMatrix();
        String best = "best " + bestCombo;
        graphics.centeredText(minecraft.font, best, w / 2, h / 2 + 28, alpha(GREY, fade));
        // How long until it runs out, as a thin bar.
        int bar = Math.round(40 * Math.max(0, left) / COMBO_END_MS);
        graphics.fill(w / 2 - 20, h / 2 + 38, w / 2 + 20, h / 2 + 39, alpha(0x40FFFFFF, fade));
        graphics.fill(w / 2 - 20, h / 2 + 38, w / 2 - 20 + bar, h / 2 + 39, alpha(PURPLE_DEEP, fade));
    }

    // ---- pots ----

    private static void drawPots(GuiGraphicsExtractor graphics, Minecraft minecraft, LocalPlayer player, int w,
            int h) {
        int heals = 0;
        int apples = 0;
        int pearls = 0;
        int hotbarHeals = 0;
        ItemStack healIcon = ItemStack.EMPTY;
        for (int slot = 0; slot < player.getInventory().getContainerSize(); slot++) {
            ItemStack stack = player.getInventory().getItem(slot);
            if (stack.isEmpty()) {
                continue;
            }
            if (isHealPot(stack)) {
                heals += stack.getCount();
                if (slot < 9) {
                    hotbarHeals += stack.getCount();
                }
                if (healIcon.isEmpty()) {
                    healIcon = stack;
                }
            } else if (stack.is(Items.GOLDEN_APPLE) || stack.is(Items.ENCHANTED_GOLDEN_APPLE)) {
                apples += stack.getCount();
            } else if (stack.is(Items.ENDER_PEARL)) {
                pearls += stack.getCount();
            }
        }
        // To the right of the hotbar (and its offhand slot), one icon and count each.
        int x = w / 2 + 91 + 32;
        int y = h - 19;
        // Pots: in your hotbar / in all (hotbar plus inventory).
        ItemStack icon = healIcon.isEmpty() ? new ItemStack(Items.SPLASH_POTION) : healIcon;
        graphics.item(icon, x, y);
        String potText = hotbarHeals + "/" + heals;
        graphics.text(minecraft.font, potText, x + 17, y + 5, heals == 0 ? GREY : heals <= 3 ? RED
                : hotbarHeals == 0 ? GOLD : 0xFFFFFFFF);
        x += 22 + minecraft.font.width(potText);
        x = potEntry(graphics, minecraft, new ItemStack(Items.GOLDEN_APPLE), apples, 2, x, y);
        potEntry(graphics, minecraft, new ItemStack(Items.ENDER_PEARL), pearls, 2, x, y);
    }

    private static int potEntry(GuiGraphicsExtractor graphics, Minecraft minecraft, ItemStack icon, int count,
            int low, int x, int y) {
        graphics.item(icon, x, y);
        String text = String.valueOf(count);
        int color = count == 0 ? GREY : count <= low ? RED : 0xFFFFFFFF;
        graphics.text(minecraft.font, text, x + 17, y + 5, color);
        return x + 22 + minecraft.font.width(text);
    }

    static boolean isHealPot(ItemStack stack) {
        if (!stack.is(Items.SPLASH_POTION)) {
            return false;
        }
        PotionContents contents = stack.get(DataComponents.POTION_CONTENTS);
        return contents != null && (contents.is(Potions.HEALING) || contents.is(Potions.STRONG_HEALING));
    }

    // ---- target ----

    private static void drawTarget(GuiGraphicsExtractor graphics, Minecraft minecraft, LocalPlayer player, int w,
            int h) {
        long now = System.nanoTime() / 1_000_000;
        Player other = targetPlayer;
        if (other == null || other.isRemoved() || !other.isAlive() || now - targetMs > TARGET_KEEP_MS) {
            return;
        }
        int x = w / 2 + 14;
        int y = h / 2 + 14;
        int bw = 120;
        int bh = 42;
        graphics.fill(x, y, x + bw, y + bh, 0xB0100A1A);
        graphics.fill(x, y, x + 2, y + bh, PURPLE_DEEP);
        String name = minecraft.font.plainSubstrByWidth(other.getName().getString(), bw - 50);
        graphics.text(minecraft.font, name, x + 6, y + 4, 0xFFFFFFFF);
        String distance = String.format(Locale.ROOT, "%.1fm", player.distanceTo(other));
        graphics.text(minecraft.font, distance, x + bw - 4 - minecraft.font.width(distance), y + 4, GREY);
        // Health (red) and absorption (gold) out of max health plus absorption.
        float health = Math.max(0, other.getHealth());
        float absorb = Math.max(0, other.getAbsorptionAmount());
        float max = Math.max(1, other.getMaxHealth() + absorb);
        int barX = x + 6;
        int barW = bw - 12;
        int barY = y + 15;
        graphics.fill(barX, barY, barX + barW, barY + 4, 0x50FFFFFF);
        int hw = Math.round(barW * health / max);
        int aw = Math.round(barW * absorb / max);
        graphics.fill(barX, barY, barX + hw, barY + 4, RED);
        graphics.fill(barX + hw, barY, barX + hw + aw, barY + 4, GOLD);
        // Armor pieces, small.
        int ax = x + 5;
        for (EquipmentSlot slot : new EquipmentSlot[] {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS,
            EquipmentSlot.FEET}) {
            ItemStack piece = other.getItemBySlot(slot);
            if (!piece.isEmpty()) {
                graphics.pose().pushMatrix();
                graphics.pose().translate(ax, y + 22);
                graphics.pose().scale(0.75F, 0.75F);
                graphics.item(piece, 0, 0);
                graphics.pose().popMatrix();
            }
            ax += 13;
        }
        // Who's ahead: your health against theirs.
        float mine = player.getHealth() + player.getAbsorptionAmount();
        float theirs = health + absorb;
        String verdict = Math.abs(mine - theirs) < 2 ? "EVEN" : mine > theirs ? "WINNING" : "LOSING";
        int verdictColor = verdict.equals("WINNING") ? 0xFF69F0AE : verdict.equals("LOSING") ? RED : GREY;
        String hearts = String.format(Locale.ROOT, "%.1f❤", theirs / 2);
        graphics.text(minecraft.font, hearts, x + bw - 4 - minecraft.font.width(hearts), y + 23, 0xFFFFFFFF);
        graphics.text(minecraft.font, verdict, x + bw - 4 - minecraft.font.width(verdict), y + 32, verdictColor);
    }

    private static int alpha(int color, float amount) {
        int a = Math.round(((color >>> 24) & 0xFF) * Math.max(0, Math.min(1, amount)));
        return (a << 24) | (color & 0xFFFFFF);
    }

    // ---- switches ----

    static boolean isCombo() {
        return combo;
    }

    static void setCombo(boolean on) {
        combo = on;
    }

    static void toggleCombo() {
        combo = !combo;
    }

    static boolean isPots() {
        return pots;
    }

    static void setPots(boolean on) {
        pots = on;
    }

    static void togglePots() {
        pots = !pots;
    }

    static boolean isTarget() {
        return target;
    }

    static void setTarget(boolean on) {
        target = on;
    }

    static void toggleTarget() {
        target = !target;
    }

    static void resetBest() {
        bestCombo = 0;
    }

    static void reset() {
        combo = false;
        pots = false;
        target = false;
    }
}
