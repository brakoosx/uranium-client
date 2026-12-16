package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.util.Util;

/**
 * Custom HUD: your own HUD from a text file, config/uranium-hud.txt, written in Starscript.
 * Each [name] line starts a box and the lines under it are drawn one per line:
 *
 *   [coords] at=bottom-left x=4 y=4 scale=1 shadow=true background=false
 *   &7XYZ &f{round(player.x)} {round(player.y)} {round(player.z)}
 *
 * at= is the corner or edge it hangs from (top-left, top, top-right, left, center, right,
 * bottom-left, bottom, bottom-right); x and y are pixels in from there. Boxes on the right
 * line up their text on the right. Save the file and the HUD changes within a second.
 * "List variables" writes config/uranium-hud-variables.txt with every variable and what it
 * is right now.
 */
final class CustomHud {
    private record Box(String name, String at, int x, int y, float scale, boolean shadow, boolean background,
            List<String> lines) {}

    private static final String EXAMPLE = """
            # Uranium custom HUD. Save this file and the HUD changes within a second.
            # [name] starts a box; the lines under it are drawn one per line.
            # On the [name] line: at= top-left top top-right left center right bottom-left bottom bottom-right
            #   x= y= (pixels in from there)  scale=1  shadow=true  background=false
            # {...} is Starscript: {round(player.x)}, {player.health < 6 ? "&cLOW" : "&aok"}, {upper(world.biome)}
            # & then 0-9 a-f is a color, &l bold, &r back to normal. {{ writes a plain {.
            # Every variable is listed in uranium-hud-variables.txt (menu: Custom HUD > List variables).

            [coords] at=bottom-left x=4 y=14
            &7XYZ &f{round(player.x)} {round(player.y)} {round(player.z)}
            &7{world.dimension == "the_nether" ? "Overworld" : "Nether"} &f{round(world.dimension == "the_nether" ? player.overworld_x : player.nether_x)} {round(world.dimension == "the_nether" ? player.overworld_z : player.nether_z)}

            [info] at=top-right x=4 y=4
            &f{fps} &7fps  &f{server.ping} &7ms
            &7{time}  &8{world.biome}
            """;
    private static volatile boolean enabled;
    // Render thread only.
    private static List<Box> boxes = List.of();
    private static long checkedMs;
    private static long fileTime = -1;
    private static String error;

    private CustomHud() {}

    static Path file(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("config").resolve("uranium-hud.txt");
    }

    /** Called by the HUD every frame. */
    static void draw(GuiGraphicsExtractor graphics, Minecraft minecraft) {
        if (!enabled || minecraft.player == null) {
            return;
        }
        long now = System.currentTimeMillis();
        if (now - checkedMs > 1000) {
            checkedMs = now;
            reloadIfChanged(minecraft, false);
        }
        if (error != null) {
            graphics.text(minecraft.font, "§cCustom HUD: " + error, 4, 4, 0xFFFFFFFF, true);
        }
        for (Box box : boxes) {
            drawBox(graphics, minecraft, box);
        }
    }

    private static void drawBox(GuiGraphicsExtractor graphics, Minecraft minecraft, Box box) {
        List<String> lines = new ArrayList<>();
        int widest = 0;
        for (String line : box.lines()) {
            String text = Starscript.run(line);
            lines.add(text);
            widest = Math.max(widest, minecraft.font.width(text));
        }
        float scale = box.scale();
        int boxW = Math.round(widest * scale);
        int boxH = Math.round((lines.size() * 10 - 1) * scale);
        int screenW = graphics.guiWidth();
        int screenH = graphics.guiHeight();
        boolean right = box.at().endsWith("right");
        boolean left = box.at().endsWith("left");
        boolean top = box.at().startsWith("top");
        boolean bottom = box.at().startsWith("bottom");
        int x = left ? box.x() : right ? screenW - box.x() - boxW : (screenW - boxW) / 2 + box.x();
        int y = top ? box.y() : bottom ? screenH - box.y() - boxH : (screenH - boxH) / 2 + box.y();
        graphics.pose().pushMatrix();
        graphics.pose().translate(x, y);
        graphics.pose().scale(scale, scale);
        if (box.background()) {
            graphics.fill(-2, -2, widest + 2, lines.size() * 10, 0x90000000);
        }
        int ly = 0;
        for (String line : lines) {
            int lx = right ? widest - minecraft.font.width(line) : box.at().equals("top") || box.at().equals("bottom")
                    || box.at().equals("center") ? (widest - minecraft.font.width(line)) / 2 : 0;
            graphics.text(minecraft.font, line, lx, ly, 0xFFFFFFFF, box.shadow());
            ly += 10;
        }
        graphics.pose().popMatrix();
    }

    /** Reads the file again if it changed (or always, with force); writes the example if there's none. */
    static void reloadIfChanged(Minecraft minecraft, boolean force) {
        Path path = file(minecraft);
        try {
            if (!Files.exists(path)) {
                Files.createDirectories(path.getParent());
                Files.writeString(path, EXAMPLE);
            }
            long time = Files.getLastModifiedTime(path).toMillis();
            if (!force && time == fileTime) {
                return;
            }
            fileTime = time;
            boxes = parse(Files.readAllLines(path));
            error = null;
        } catch (IOException | RuntimeException failure) {
            error = "couldn't read the file (" + failure.getMessage() + ")";
        }
    }

    private static List<Box> parse(List<String> raw) {
        List<Box> out = new ArrayList<>();
        String name = null;
        String at = "top-left";
        int x = 4;
        int y = 4;
        float scale = 1;
        boolean shadow = true;
        boolean background = false;
        List<String> lines = new ArrayList<>();
        for (String line : raw) {
            String trimmed = line.strip();
            if (trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("[") && trimmed.contains("]")) {
                if (name != null && !lines.isEmpty()) {
                    out.add(new Box(name, at, x, y, scale, shadow, background, List.copyOf(lines)));
                }
                name = trimmed.substring(1, trimmed.indexOf(']'));
                at = "top-left";
                x = 4;
                y = 4;
                scale = 1;
                shadow = true;
                background = false;
                lines.clear();
                for (String option : trimmed.substring(trimmed.indexOf(']') + 1).trim().split("\\s+")) {
                    int eq = option.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String key = option.substring(0, eq).toLowerCase(Locale.ROOT);
                    String value = option.substring(eq + 1).toLowerCase(Locale.ROOT);
                    try {
                        switch (key) {
                            case "at" -> at = value;
                            case "x" -> x = Integer.parseInt(value);
                            case "y" -> y = Integer.parseInt(value);
                            case "scale" -> scale = Math.max(0.25F, Math.min(4, Float.parseFloat(value)));
                            case "shadow" -> shadow = Boolean.parseBoolean(value);
                            case "background" -> background = Boolean.parseBoolean(value);
                            default -> {
                            }
                        }
                    } catch (NumberFormatException ignored) {
                        // a bad number keeps the default
                    }
                }
            } else if (name != null && !trimmed.isEmpty()) {
                lines.add(line);
            }
        }
        if (name != null && !lines.isEmpty()) {
            out.add(new Box(name, at, x, y, scale, shadow, background, List.copyOf(lines)));
        }
        return out;
    }

    static void openFile(Minecraft minecraft) {
        reloadIfChanged(minecraft, true);
        Util.getPlatform().openPath(file(minecraft));
    }

    /** Writes every variable and what it is right now, then opens that file. */
    static void listVariables(Minecraft minecraft) {
        Path path = minecraft.gameDirectory.toPath().resolve("config").resolve("uranium-hud-variables.txt");
        StringBuilder out = new StringBuilder("# Every Starscript variable and what it was when you clicked List variables.\n"
                + "# Functions: round(x) round(x, 1) floor ceil abs sqrt min max upper lower len pad(x, 5)\n\n");
        for (Map.Entry<String, String> entry : Starscript.variables().entrySet()) {
            out.append(String.format(Locale.ROOT, "%-28s %s%n", entry.getKey(), entry.getValue()));
        }
        try {
            Files.writeString(path, out.toString());
            Util.getPlatform().openPath(path);
        } catch (IOException failure) {
            error = "couldn't write the variable list (" + failure.getMessage() + ")";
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
}
