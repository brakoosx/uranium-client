package app;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderContext;
import net.fabricmc.fabric.api.client.rendering.v1.level.LevelRenderEvents;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

/**
 * Entity Search: type the mobs you want ("warden, creeper") and every one your game knows
 * about gets a box around it, seen through walls, with its name and how far it is.
 *
 * Names match like Block Search: the exact one, or every mob with that in its name.
 * Only mobs the server has sent you can show, which is about your render distance.
 */
final class EntitySearch {
    static final Num FILL = Num.value(20, 100, 5, "%");
    static final Num EDGE = Num.value(4, 10, 1, "");
    private static volatile boolean enabled;
    private static volatile String query = "warden";
    private static volatile int colorIndex;
    private static volatile boolean pulse;
    private static volatile boolean labels = true;
    private static boolean registered;
    private static boolean broken;
    private static boolean drawFailed;
    // Render thread only.
    private static Set<EntityType<?>> wanted = Set.of();
    private static String parsedQuery;
    private static int found;

    private EntitySearch() {}

    static void update(Minecraft minecraft) {
        if (!registered) {
            registered = true;
            try {
                LevelRenderEvents.AFTER_TRANSLUCENT_FEATURES.register(EntitySearch::render);
            } catch (RuntimeException | LinkageError error) {
                broken = true;
                UraniumLog.log("entity search: could not hook world drawing (" + error + ")");
            }
        }
        if (!query.equals(parsedQuery)) {
            parsedQuery = query;
            wanted = parse(query);
        }
    }

    /** "warden, creeper" into mob types. */
    static Set<EntityType<?>> parse(String text) {
        Set<EntityType<?>> out = new HashSet<>();
        for (String raw : text.split(",")) {
            String name = raw.trim().toLowerCase(Locale.ROOT).replace(' ', '_');
            if (name.startsWith("minecraft:")) {
                name = name.substring("minecraft:".length());
            }
            if (name.isEmpty()) {
                continue;
            }
            Identifier exact = Identifier.tryParse("minecraft:" + name);
            if (exact != null && BuiltInRegistries.ENTITY_TYPE.containsKey(exact)) {
                out.add(BuiltInRegistries.ENTITY_TYPE.getValue(exact));
                continue;
            }
            for (Identifier id : BuiltInRegistries.ENTITY_TYPE.keySet()) {
                if (id.getPath().contains(name)) {
                    out.add(BuiltInRegistries.ENTITY_TYPE.getValue(id));
                }
            }
        }
        return out;
    }

    private static void render(LevelRenderContext context) {
        if (!enabled || broken || wanted.isEmpty() || HudFilter.isHideAll()) {
            return;
        }
        try {
            draw(context);
        } catch (RuntimeException error) {
            if (!drawFailed) {
                drawFailed = true;
                UraniumLog.log("entity search: drawing failed, skipped this frame: " + error);
            }
        } catch (LinkageError error) {
            broken = true;
            UraniumLog.log("entity search: switched off, this game version draws differently (" + error + ")");
        }
    }

    private static void draw(LevelRenderContext context) {
        Minecraft minecraft = Minecraft.getInstance();
        ClientLevel level = minecraft.level;
        if (level == null || minecraft.player == null) {
            return;
        }
        float partial = minecraft.getDeltaTracker().getGameTimeDeltaPartialTick(true);
        Vec3 camera = minecraft.gameRenderer.getMainCamera().position();
        PoseStack pose = context.poseStack();
        RenderType type = RenderTypes.textBackgroundSeeThrough();
        VertexConsumer buffer = context.bufferSource().getBuffer(type);
        int rgb = color();
        int count = 0;
        java.util.List<Entity> shown = new java.util.ArrayList<>();
        for (Entity entity : level.entitiesForRendering()) {
            if (entity == minecraft.player || !wanted.contains(entity.getType()) || entity.isRemoved()) {
                continue;
            }
            Vec3 at = entity.getPosition(partial);
            AABB box = entity.getBoundingBox().move(at.subtract(entity.position())).move(camera.reverse());
            BlockSearch.sizedBox(pose.last(), buffer, (float) box.minX, (float) box.minY, (float) box.minZ,
                    (float) box.maxX, (float) box.maxY, (float) box.maxZ, rgb, FILL.low(), pulse, EDGE.low());
            shown.add(entity);
            count++;
        }
        context.bufferSource().endBatch(type);
        found = count;
        if (labels) {
            for (Entity entity : shown) {
                Vec3 at = entity.getPosition(partial);
                int meters = (int) Math.round(minecraft.player.position().distanceTo(at));
                String text = entity.getName().getString() + " " + meters + "m";
                label(minecraft, pose, context, at.add(0, entity.getBbHeight() + 0.5, 0).subtract(camera), text,
                        0xFF000000 | rgb);
            }
            context.bufferSource().endBatch();
        }
    }

    /** A name tag that shows through walls, and gets bigger with distance so it stays readable. */
    private static void label(Minecraft minecraft, PoseStack pose, LevelRenderContext context, Vec3 at, String text,
            int color) {
        float scale = (float) Math.max(0.025, at.length() * 0.0025);
        pose.pushPose();
        pose.translate(at.x, at.y, at.z);
        pose.mulPose(minecraft.gameRenderer.getMainCamera().rotation());
        pose.scale(scale, -scale, scale);
        Font font = minecraft.font;
        font.drawInBatch(text, -font.width(text) / 2.0F, 0, color, true, pose.last().pose(), context.bufferSource(),
                Font.DisplayMode.SEE_THROUGH, 0x60000000, LightCoordsUtil.FULL_BRIGHT);
        pose.popPose();
    }

    private static int color() {
        int chosen = BlockSearch.COLOR_VALUES[colorIndex];
        if (chosen == -2) {
            float hue = (System.currentTimeMillis() % 4000) / 4000F;
            return java.awt.Color.HSBtoRGB(hue, 1F, 1F) & 0xFFFFFF;
        }
        return chosen == -1 ? 0xFF0000 : chosen;
    }

    static String label() {
        String shown = query.isBlank() ? "nothing" : query;
        if (shown.length() > 28) {
            shown = shown.substring(0, 27) + "...";
        }
        return "Mobs: " + shown + (enabled ? "  (" + found + " near)" : "");
    }

    static String colorLabel() {
        return BlockSearch.COLOR_NAMES[colorIndex];
    }

    static void cycleColor() {
        do {
            colorIndex = (colorIndex + 1) % BlockSearch.COLOR_NAMES.length;
        } while (BlockSearch.COLOR_VALUES[colorIndex] == -1); // "Ore colors" means nothing for mobs
    }

    static void setColor(String name) {
        for (int i = 0; i < BlockSearch.COLOR_NAMES.length; i++) {
            if (BlockSearch.COLOR_NAMES[i].equalsIgnoreCase(name) && BlockSearch.COLOR_VALUES[i] != -1) {
                colorIndex = i;
            }
        }
    }

    static String query() {
        return query;
    }

    static void setQuery(String text) {
        query = text == null ? "" : text.trim();
    }

    static boolean isPulse() {
        return pulse;
    }

    static void setPulse(boolean on) {
        pulse = on;
    }

    static void togglePulse() {
        pulse = !pulse;
    }

    static boolean isLabels() {
        return labels;
    }

    static void setLabels(boolean on) {
        labels = on;
    }

    static void toggleLabels() {
        labels = !labels;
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
        found = 0;
        parsedQuery = null;
    }
}
