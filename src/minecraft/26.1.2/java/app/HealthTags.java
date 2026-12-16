package app;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;
import org.joml.Quaternionf;

/**
 * Health Tags: a health bar floating over other players' heads, drawn on your screen only.
 * The bar's color tells you who's ahead, the same call as the Target HUD's WINNING / LOSING
 * but without the words: green when you have more health than them, red when they have
 * more, grey when it's within a heart. Absorption shows as a gold piece after the health.
 * Who: everyone, or only who you're fighting (whoever last hit you or you last hit).
 * Drawn through Fabric API's level rendering, like Hit Wheels, and always faces you.
 */
final class HealthTags {
    private static final String[] WHO = {"Everyone", "Who you fight"};
    private static final double WIDTH = 0.8;
    private static final double HEIGHT = 0.09;
    private static final double BORDER = 0.02;
    private static final long FIGHT_MS = 10_000;
    private static final int BACK = 0xC0101010;
    private static final int WINNING = 0xFF69F0AE;
    private static final int LOSING = 0xFFFF5252;
    private static final int EVEN = 0xFFAAAAAA;
    private static final int GOLD = 0xFFFFD54F;
    private static volatile boolean enabled;
    private static volatile int who;
    // Once per injected version: Fabric API events cannot be taken back, so Unload only
    // switches this off.
    private static boolean registered;
    private static volatile boolean active;
    // The drawing failed to link on this game version; set once, for the session.
    private static volatile boolean broken;
    private static boolean drawFailed;
    // Render thread only.
    private static Player fighting;
    private static long fightingAtMs;

    private HealthTags() {}

    /** Called from the input loop: hooks the drawing once and keeps track of who you're fighting. */
    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(HealthTags::render);
                active = true;
            } catch (RuntimeException | LinkageError exception) {
                UraniumLog.log("health tags: could not hook world drawing (" + exception + ")");
            }
        }
        LocalPlayer player = minecraft.player;
        if (player == null || minecraft.level == null) {
            fighting = null;
            return;
        }
        long now = nowMs();
        Player attacker = player.getLastHurtByMob() instanceof Player p ? p : null;
        Player hit = player.getLastHurtMob() instanceof Player p
                && player.tickCount - player.getLastHurtMobTimestamp() < FIGHT_MS / 50 ? p : null;
        Player latest = attacker != null ? attacker : hit;
        if (latest != null && latest != player && latest.isAlive()) {
            fighting = latest;
            fightingAtMs = now;
        }
        if (fighting != null && (!fighting.isAlive() || fighting.isRemoved() || now - fightingAtMs > FIGHT_MS)) {
            fighting = null;
        }
    }

    private static void render(LevelRenderContext context) {
        if (HudFilter.isHideAll() || !active || !enabled || broken) {
            return;
        }
        try {
            draw(context);
        } catch (RuntimeException error) {
            // Skips this frame instead of crashing the game; logged once.
            if (!drawFailed) {
                drawFailed = true;
                UraniumLog.log("health tags: drawing failed, skipped this frame: " + error);
            }
        } catch (LinkageError error) {
            broken = true;
            SpearDash.setStatus("Health Tags doesn't work on this version");
            UraniumLog.log("health tags: switched off, this game version draws differently (" + error + ")");
        }
    }

    private static void draw(LevelRenderContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        LocalPlayer player = minecraft.player;
        if (minecraft.level == null || player == null) {
            return;
        }
        float partialTick = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(false);
        Vec3 camera = minecraft.gameRenderer.getMainCamera().position();
        float mine = player.getHealth() + player.getAbsorptionAmount();
        // Sit above a Hit Wheel when both are on, so they don't overlap.
        double lift = HitWheels.isEnabled() ? 0.75 : 0.35;
        PoseStack pose = context.poseStack();
        RenderType type = RenderTypes.debugQuads();
        VertexConsumer buffer = context.bufferSource().getBuffer(type);
        for (Player other : minecraft.level.players()) {
            if (other == player || other.isInvisible() || !other.isAlive() || who == 1 && other != fighting) {
                continue;
            }
            float health = Math.max(0, other.getHealth());
            float absorb = Math.max(0, other.getAbsorptionAmount());
            float max = Math.max(1, other.getMaxHealth() + absorb);
            float theirs = health + absorb;
            int color = Math.abs(mine - theirs) < 2 ? EVEN : mine > theirs ? WINNING : LOSING;
            Vec3 at = other.getPosition(partialTick).add(0, other.getBbHeight() + lift, 0).subtract(camera);
            pose.pushPose();
            pose.translate(at.x, at.y, at.z);
            // Turn the bar to face the camera (around the vertical axis only).
            pose.mulPose(new Quaternionf().rotateY((float) Math.atan2(-at.x, -at.z)));
            PoseStack.Pose last = pose.last();
            double half = WIDTH / 2;
            rect(last, buffer, -half - BORDER, -BORDER, half + BORDER, HEIGHT + BORDER, 0, BACK);
            double hw = WIDTH * health / max;
            double aw = WIDTH * absorb / max;
            rect(last, buffer, -half, 0, -half + hw, HEIGHT, 0.002, color);
            if (aw > 0) {
                rect(last, buffer, -half + hw, 0, -half + hw + aw, HEIGHT, 0.002, GOLD);
            }
            pose.popPose();
        }
        context.bufferSource().endBatch(type);
    }

    /** An upright rectangle from (x1, y1) to (x2, y2), both sides, pushed z towards the viewer. */
    private static void rect(PoseStack.Pose pose, VertexConsumer buffer, double x1, double y1, double x2, double y2,
            double z, int color) {
        float fz = (float) z;
        float ax = (float) x1, ay = (float) y1, bx = (float) x2, by = (float) y2;
        buffer.addVertex(pose, ax, ay, fz).setColor(color);
        buffer.addVertex(pose, bx, ay, fz).setColor(color);
        buffer.addVertex(pose, bx, by, fz).setColor(color);
        buffer.addVertex(pose, ax, by, fz).setColor(color);
        buffer.addVertex(pose, ax, by, -fz).setColor(color);
        buffer.addVertex(pose, bx, by, -fz).setColor(color);
        buffer.addVertex(pose, bx, ay, -fz).setColor(color);
        buffer.addVertex(pose, ax, ay, -fz).setColor(color);
    }

    private static long nowMs() {
        return System.nanoTime() / 1_000_000;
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

    static int who() {
        return who;
    }

    static String whoLabel() {
        return WHO[who];
    }

    static void setWho(int value) {
        who = Math.floorMod(value, WHO.length);
    }

    static void cycleWho() {
        who = (who + 1) % WHO.length;
    }

    /** Stops drawing when this injection is unloaded. */
    static void reset() {
        enabled = false;
        active = false;
        fighting = null;
    }
}
