package app;

import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.Holder;
import net.minecraft.world.effect.MobEffect;
import net.minecraft.world.effect.MobEffects;

/**
 * No Debuffs: takes the screen-wrecking effects off your side only. Blindness (the black
 * fog), Nausea (the wobble) and Darkness (the pulsing dark) are removed from your player on
 * your game, so they stop drawing. The server still has them on you, and they come back if
 * the server sends them again (it gets removed again on the next tick).
 *
 * Steady FOV: speed, slowness and sprinting stop zooming your view in and out. It sets the
 * game's own "FOV Effects" slider to 0 while on and puts yours back when it's off.
 *
 * Effects that change how you move (slowness, levitation, mining fatigue) are left alone:
 * the server works those out too, so removing them here would only make you rubber-band.
 */
final class NoDebuffs {
    private static volatile boolean enabled;
    private static volatile boolean blindness = true;
    private static volatile boolean nausea = true;
    private static volatile boolean darkness = true;
    private static volatile boolean steadyFov = true;
    // Render thread only: your FOV Effects value while Steady FOV holds it at 0.
    private static Double savedFov;

    private NoDebuffs() {}

    static void update(Minecraft minecraft) {
        // Let go while any menu is open: the options screens save FOV Effects to options.txt,
        // and a held 0 written there would stay after the game closes.
        holdFov(minecraft, enabled && steadyFov && Mc.screen(minecraft) == null);
        LocalPlayer player = minecraft.player;
        if (!enabled || player == null) {
            return;
        }
        remove(player, blindness, MobEffects.BLINDNESS);
        remove(player, nausea, MobEffects.NAUSEA);
        remove(player, darkness, MobEffects.DARKNESS);
    }

    private static void remove(LocalPlayer player, boolean on, Holder<MobEffect> effect) {
        if (on && player.hasEffect(effect)) {
            player.removeEffectNoUpdate(effect);
        }
    }

    private static void holdFov(Minecraft minecraft, boolean hold) {
        OptionInstance<Double> fov = minecraft.options.fovEffectScale();
        if (hold) {
            if (savedFov == null) {
                savedFov = fov.get();
            }
            if (fov.get() != 0.0) {
                fov.set(0.0);
            }
        } else if (savedFov != null) {
            fov.set(savedFov);
            savedFov = null;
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

    static boolean isBlindness() {
        return blindness;
    }

    static void setBlindness(boolean on) {
        blindness = on;
    }

    static void toggleBlindness() {
        blindness = !blindness;
    }

    static boolean isNausea() {
        return nausea;
    }

    static void setNausea(boolean on) {
        nausea = on;
    }

    static void toggleNausea() {
        nausea = !nausea;
    }

    static boolean isDarkness() {
        return darkness;
    }

    static void setDarkness(boolean on) {
        darkness = on;
    }

    static void toggleDarkness() {
        darkness = !darkness;
    }

    static boolean isSteadyFov() {
        return steadyFov;
    }

    static void setSteadyFov(boolean on) {
        steadyFov = on;
    }

    static void toggleSteadyFov() {
        steadyFov = !steadyFov;
    }

    static void reset() {
        enabled = false;
        holdFov(Minecraft.getInstance(), false);
    }
}
