package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.util.Util;
import org.lwjgl.glfw.GLFW;

/**
 * Macros from config/uranium-macros.txt: each one is a key and a list of steps done in order.
 * Steps are movement (hold forward / back / left / right / jump / sneak / sprint for a while,
 * look somewhere, turn), waits, and chat lines or commands (with Starscript in them).
 * Press a macro's key to start it, and again to stop it. Opening any menu or chat stops it.
 *
 * Movement and look steps are skipped on Hypixel (moving for you there gets you banned);
 * chat and command steps still run.
 */
final class Macros {
    private record Step(String kind, List<KeyMapping> keys, String text, long ms, float a, float b) {}

    private record Macro(String name, int key, int mouse, int repeat, List<Step> steps) {}

    private static final String EXAMPLE = """
            # Uranium macros. Save this file and they're ready within a second.
            # [name] key=G starts a macro; each line under it is one step, done in order.
            #   key= a letter, a digit, F1-F12, NUMPAD0-NUMPAD9, MOUSE4 or MOUSE5
            #   repeat=3 runs it 3 times; repeat=0 runs it until you press the key again
            # Movement: forward 2s | back 1s | left 500ms | right 10t | jump | sneak 1s | sprint 3s
            #   Join them with +: forward+left 1s, forward+sprint+jump 2s  (s = seconds, ms, t = ticks)
            # Look: look 90 0 (face yaw 90, pitch 0)   turn 45 (45 degrees right; -45 is left)
            # Wait: wait 1s
            # Chat: say hello   say /home   (a line starting with / is a command; {Starscript} works)
            # Press the key again to stop. Movement and look steps don't run on Hypixel.

            [Home] key=H
            say /home

            [Square walk] key=J
            forward 1s
            turn 90
            forward 1s
            turn 90
            forward 1s
            turn 90
            forward 1s
            turn 90

            [Where am I] key=K
            say I'm at {round(player.x)} {round(player.y)} {round(player.z)} in the {world.dimension}
            """;
    private static volatile boolean enabled;
    // Render thread only.
    private static List<Macro> macros = List.of();
    private static boolean[] wasDown = new boolean[0];
    private static long checkedMs;
    private static long fileTime = -1;
    private static String error;
    private static Macro running;
    private static int stepIndex;
    private static int loopsDone;
    private static long stepStartMs;
    private static boolean stepStarted;
    private static final List<KeyMapping> HELD = new ArrayList<>();
    private static boolean warnedHypixel;

    private Macros() {}

    static Path file(Minecraft minecraft) {
        return minecraft.gameDirectory.toPath().resolve("config").resolve("uranium-macros.txt");
    }

    static void update(Minecraft minecraft) {
        long now = System.currentTimeMillis();
        if (!enabled || minecraft.player == null) {
            stop(minecraft);
            return;
        }
        if (now - checkedMs > 1000) {
            checkedMs = now;
            reloadIfChanged(minecraft, false);
        }
        boolean screen = Mc.screen(minecraft) != null;
        if (screen && running != null) {
            stop(minecraft);
            say("Macro stopped (a menu opened)");
        }
        for (int i = 0; i < macros.size(); i++) {
            Macro macro = macros.get(i);
            boolean down = !screen && (macro.mouse() >= 0
                    ? GLFW.glfwGetMouseButton(minecraft.getWindow().handle(), macro.mouse()) == GLFW.GLFW_PRESS
                    : macro.key() >= 0 && Mc.isKeyDown(minecraft, macro.key()));
            if (down && !wasDown[i]) {
                if (running == macro) {
                    stop(minecraft);
                    say("Macro stopped: " + macro.name());
                } else {
                    stop(minecraft);
                    start(macro, now);
                }
            }
            wasDown[i] = down;
        }
        if (running != null) {
            step(minecraft, now);
        }
    }

    private static void start(Macro macro, long now) {
        running = macro;
        stepIndex = 0;
        loopsDone = 0;
        stepStartMs = now;
        stepStarted = false;
        warnedHypixel = false;
        say("Macro: " + macro.name());
    }

    private static void step(Minecraft minecraft, long now) {
        LocalPlayer player = minecraft.player;
        if (stepIndex >= running.steps().size()) {
            loopsDone++;
            if (running.repeat() == 0 || loopsDone < running.repeat()) {
                stepIndex = 0;
            } else {
                String name = running.name();
                stop(minecraft);
                say("Macro done: " + name);
                return;
            }
        }
        Step step = running.steps().get(stepIndex);
        boolean moves = step.kind().equals("move") || step.kind().equals("look") || step.kind().equals("turn");
        if (moves && onHypixel(minecraft)) {
            if (!warnedHypixel) {
                warnedHypixel = true;
                say("Macro: movement steps don't run on Hypixel");
            }
            next(minecraft, now);
            return;
        }
        if (!stepStarted) {
            stepStarted = true;
            stepStartMs = now;
            switch (step.kind()) {
                case "move" -> {
                    for (KeyMapping key : step.keys()) {
                        Mc.key(minecraft, key, true);
                        HELD.add(key);
                    }
                }
                case "look" -> {
                    player.setYRot(step.a());
                    player.setXRot(Math.max(-90, Math.min(90, step.b())));
                }
                case "turn" -> player.setYRot(player.getYRot() + step.a());
                case "say" -> {
                    String text = Starscript.run(step.text());
                    if (minecraft.getConnection() != null && !text.isBlank()) {
                        if (text.startsWith("/")) {
                            minecraft.getConnection().sendCommand(text.substring(1));
                        } else {
                            minecraft.getConnection().sendChat(text);
                        }
                    }
                }
                default -> {
                    // wait: nothing to start
                }
            }
        }
        if (now - stepStartMs >= step.ms()) {
            next(minecraft, now);
        }
    }

    private static void next(Minecraft minecraft, long now) {
        release(minecraft);
        stepIndex++;
        stepStarted = false;
        stepStartMs = now;
    }

    private static void release(Minecraft minecraft) {
        for (KeyMapping key : HELD) {
            Mc.key(minecraft, key, false);
        }
        HELD.clear();
    }

    static void stop(Minecraft minecraft) {
        if (running != null || !HELD.isEmpty()) {
            release(minecraft);
            running = null;
        }
    }

    private static boolean onHypixel(Minecraft minecraft) {
        return Settings.currentServer(minecraft).toLowerCase(Locale.ROOT).contains("hypixel");
    }

    private static void say(String text) {
        SpearDash.setStatus(text);
        UraniumLog.log("macros: " + text);
    }

    // ---- the file ----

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
            stop(minecraft);
            macros = parse(minecraft, Files.readAllLines(path));
            wasDown = new boolean[macros.size()];
            java.util.Arrays.fill(wasDown, true); // a key held while saving isn't a press
        } catch (IOException | RuntimeException failure) {
            error = "couldn't read the macro file (" + failure.getMessage() + ")";
            say(error);
        }
    }

    private static List<Macro> parse(Minecraft minecraft, List<String> raw) {
        List<Macro> out = new ArrayList<>();
        String name = null;
        int key = -1;
        int mouse = -1;
        int repeat = 1;
        List<Step> steps = new ArrayList<>();
        List<String> problems = new ArrayList<>();
        int lineNumber = 0;
        for (String line : raw) {
            lineNumber++;
            String trimmed = line.strip();
            if (trimmed.isEmpty() || trimmed.startsWith("#")) {
                continue;
            }
            if (trimmed.startsWith("[") && trimmed.contains("]")) {
                if (name != null) {
                    out.add(new Macro(name, key, mouse, repeat, List.copyOf(steps)));
                }
                name = trimmed.substring(1, trimmed.indexOf(']'));
                key = -1;
                mouse = -1;
                repeat = 1;
                steps.clear();
                for (String option : trimmed.substring(trimmed.indexOf(']') + 1).trim().split("\\s+")) {
                    int eq = option.indexOf('=');
                    if (eq <= 0) {
                        continue;
                    }
                    String k = option.substring(0, eq).toLowerCase(Locale.ROOT);
                    String v = option.substring(eq + 1).toUpperCase(Locale.ROOT);
                    if (k.equals("key")) {
                        if (v.startsWith("MOUSE")) {
                            mouse = Integer.parseInt(v.substring(5)) - 1;
                        } else {
                            key = keyCode(v);
                            if (key < 0) {
                                problems.add("line " + lineNumber + ": no key called " + v);
                            }
                        }
                    } else if (k.equals("repeat")) {
                        try {
                            repeat = Math.max(0, Integer.parseInt(v));
                        } catch (NumberFormatException bad) {
                            problems.add("line " + lineNumber + ": repeat needs a number");
                        }
                    }
                }
                continue;
            }
            if (name == null) {
                continue;
            }
            try {
                steps.add(step(minecraft, trimmed));
            } catch (IllegalArgumentException bad) {
                problems.add("line " + lineNumber + ": " + bad.getMessage());
            }
        }
        if (name != null) {
            out.add(new Macro(name, key, mouse, repeat, List.copyOf(steps)));
        }
        error = problems.isEmpty() ? null : String.join("; ", problems);
        say(out.size() + " macro" + (out.size() == 1 ? "" : "s") + " loaded"
                + (error == null ? "" : " (" + problems.size() + " problem" + (problems.size() == 1 ? "" : "s")
                        + ": " + problems.get(0) + ")"));
        return out;
    }

    private static Step step(Minecraft minecraft, String line) {
        String[] words = line.split("\\s+", 2);
        String verb = words[0].toLowerCase(Locale.ROOT);
        String rest = words.length > 1 ? words[1].trim() : "";
        switch (verb) {
            case "say":
                return new Step("say", List.of(), rest, 0, 0, 0);
            case "wait":
                return new Step("wait", List.of(), "", time(rest), 0, 0);
            case "look": {
                String[] parts = rest.split("\\s+");
                if (parts.length < 2) {
                    throw new IllegalArgumentException("look needs yaw and pitch (look 90 0)");
                }
                return new Step("look", List.of(), "", 50, Float.parseFloat(parts[0]), Float.parseFloat(parts[1]));
            }
            case "turn":
                return new Step("turn", List.of(), "", 50, Float.parseFloat(rest.isEmpty() ? "0" : rest), 0);
            default:
                break;
        }
        List<KeyMapping> keys = new ArrayList<>();
        for (String part : verb.split("\\+")) {
            keys.add(switch (part) {
                case "forward" -> minecraft.options.keyUp;
                case "back" -> minecraft.options.keyDown;
                case "left" -> minecraft.options.keyLeft;
                case "right" -> minecraft.options.keyRight;
                case "jump" -> minecraft.options.keyJump;
                case "sneak" -> minecraft.options.keyShift;
                case "sprint" -> minecraft.options.keySprint;
                default -> throw new IllegalArgumentException("don't know \"" + part + "\"");
            });
        }
        long ms = rest.isEmpty() ? 100 : time(rest);
        return new Step("move", List.copyOf(keys), "", ms, 0, 0);
    }

    /** "2s", "500ms", "10t" or a plain number of seconds. */
    private static long time(String text) {
        String t = text.toLowerCase(Locale.ROOT).trim();
        try {
            if (t.endsWith("ms")) {
                return Math.round(Double.parseDouble(t.substring(0, t.length() - 2)));
            }
            if (t.endsWith("t")) {
                return Math.round(Double.parseDouble(t.substring(0, t.length() - 1)) * 50);
            }
            if (t.endsWith("s")) {
                return Math.round(Double.parseDouble(t.substring(0, t.length() - 1)) * 1000);
            }
            return Math.round(Double.parseDouble(t) * 1000);
        } catch (NumberFormatException bad) {
            throw new IllegalArgumentException("\"" + text + "\" isn't a time (2s, 500ms, 10t)");
        }
    }

    private static int keyCode(String name) {
        if (name.length() == 1) {
            char c = name.charAt(0);
            if (c >= 'A' && c <= 'Z') {
                return GLFW.GLFW_KEY_A + (c - 'A');
            }
            if (c >= '0' && c <= '9') {
                return GLFW.GLFW_KEY_0 + (c - '0');
            }
        }
        if (name.matches("F([1-9]|1[0-2])")) {
            return GLFW.GLFW_KEY_F1 + Integer.parseInt(name.substring(1)) - 1;
        }
        if (name.matches("NUMPAD[0-9]")) {
            return GLFW.GLFW_KEY_KP_0 + (name.charAt(6) - '0');
        }
        return -1;
    }

    static void openFile(Minecraft minecraft) {
        reloadIfChanged(minecraft, true);
        Util.getPlatform().openPath(file(minecraft));
    }

    /** The running macro's name, or "" (for Starscript's macro.running). */
    static String running() {
        Macro now = running;
        return now == null ? "" : now.name();
    }

    static String label() {
        if (error != null) {
            return "Problem: " + (error.length() > 34 ? error.substring(0, 33) + "..." : error);
        }
        return macros.size() + " macro" + (macros.size() == 1 ? "" : "s") + (running == null ? "" : "  (running " + running.name() + ")");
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
        stop(Minecraft.getInstance());
    }
}
