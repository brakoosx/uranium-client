package app;

import java.util.Map;
import java.util.Properties;
import java.util.concurrent.ConcurrentHashMap;
import net.minecraft.client.Minecraft;
import org.lwjgl.glfw.GLFW;

/**
 * A key for every module: press it (with no menu or chat open) and the module turns on or
 * off. Any keyboard key or any mouse button but left click works, the side buttons too (Mouse 4 to 8).
 * Set in the module's settings ("Key"), or middle-click the module in the menu. Esc while
 * waiting cancels, Backspace or Delete removes the key. Saved for every server.
 */
final class ModuleBinds {
    /** A module's key: a keyboard key code, or a mouse button (0 is left), or -1. */
    record Bind(int key, int mouse) {}

    private static final Map<String, Bind> BINDS = new ConcurrentHashMap<>();
    private static final Map<String, Boolean> WAS_DOWN = new ConcurrentHashMap<>();
    private static volatile String awaiting;

    private ModuleBinds() {}

    /** From the input loop: a press of a bound key or button flips its module. */
    static void update(Minecraft minecraft) {
        if (BINDS.isEmpty()) {
            return;
        }
        boolean free = Mc.screen(minecraft) == null && minecraft.player != null;
        long window = minecraft.getWindow().handle();
        String pressed = null;
        for (Map.Entry<String, Bind> entry : BINDS.entrySet()) {
            Bind bind = entry.getValue();
            boolean down = free && (bind.mouse() >= 0
                    ? GLFW.glfwGetMouseButton(window, bind.mouse()) == GLFW.GLFW_PRESS
                    : bind.key() >= 0 && Mc.isKeyDown(minecraft, bind.key()));
            Boolean before = WAS_DOWN.put(entry.getKey(), down);
            if (down && before != null && !before) {
                pressed = entry.getKey();
                flip(minecraft, pressed);
            }
        }
    }

    private static void flip(Minecraft minecraft, String name) {
        for (Modules.Category category : Modules.categories(minecraft)) {
            for (Modules.Module module : category.modules()) {
                if (module.name().equals(name)) {
                    module.flip().run();
                    boolean on = module.on().getAsBoolean();
                    SpearDash.setStatus(name + (on ? " on" : " off"));
                    Settings.save(minecraft);
                    return;
                }
            }
        }
    }

    static String label(String module) {
        if (module.equals(awaiting)) {
            return "Press a key or button...";
        }
        Bind bind = BINDS.get(module);
        return bind == null ? "None" : Modules.bindLabel(bind.key(), bind.mouse());
    }

    /** The short name shown on the module's row, or null with no key. */
    static String shortLabel(String module) {
        Bind bind = BINDS.get(module);
        if (bind == null) {
            return null;
        }
        String label = Modules.bindLabel(bind.key(), bind.mouse());
        return label.startsWith("Mouse ") ? "M" + label.substring(6) : label.equals("Middle click") ? "M3" : label;
    }

    static boolean isAwaiting() {
        return awaiting != null;
    }

    static boolean isAwaiting(String module) {
        return module.equals(awaiting);
    }

    static void await(String module) {
        awaiting = module;
    }

    static void cancel() {
        awaiting = null;
    }

    /** A key while waiting: Esc cancels, Backspace or Delete removes, anything else is the key. */
    static void pressKey(int key) {
        String module = awaiting;
        awaiting = null;
        if (module == null || key == GLFW.GLFW_KEY_ESCAPE) {
            return;
        }
        if (key == GLFW.GLFW_KEY_BACKSPACE || key == GLFW.GLFW_KEY_DELETE) {
            BINDS.remove(module);
            return;
        }
        BINDS.put(module, new Bind(key, -1));
        WAS_DOWN.put(module, true); // the press that bound it isn't a flip
    }

    static void pressMouse(int button) {
        String module = awaiting;
        awaiting = null;
        // Left click cancels: clicking away is how people back out, and a module that flips
        // on every attack is never what anyone wants.
        if (module == null || button == GLFW.GLFW_MOUSE_BUTTON_LEFT) {
            return;
        }
        BINDS.put(module, new Bind(-1, button));
        WAS_DOWN.put(module, true);
    }

    static void load(Properties file) {
        BINDS.clear();
        for (String name : file.stringPropertyNames()) {
            if (!name.startsWith("bind.")) {
                continue;
            }
            String[] parts = file.getProperty(name).split(":");
            try {
                int key = Integer.parseInt(parts[0].trim());
                int mouse = parts.length > 1 ? Integer.parseInt(parts[1].trim()) : -1;
                if (key >= 0 || mouse >= 0) {
                    BINDS.put(name.substring(5), new Bind(key, mouse));
                }
            } catch (NumberFormatException ignored) {
                // a hand-edited line: no key for that module
            }
        }
    }

    static void save(Properties file) {
        file.stringPropertyNames().stream().filter(name -> name.startsWith("bind.")).toList().forEach(file::remove);
        for (Map.Entry<String, Bind> entry : BINDS.entrySet()) {
            file.setProperty("bind." + entry.getKey(), entry.getValue().key() + ":" + entry.getValue().mouse());
        }
    }

    static void reset() {
        awaiting = null;
        WAS_DOWN.clear();
    }
}
