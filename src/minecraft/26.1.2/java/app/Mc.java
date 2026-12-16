package app;

import com.mojang.blaze3d.platform.InputConstants;
import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.multiplayer.MultiPlayerGameMode;
import net.minecraft.core.component.DataComponentType;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.InteractionResult;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.component.PiercingWeapon;

/**
 * The few game calls that differ between the versions Uranium runs on (compiled against
 * 26.1.2; also 26.2 and 26.3), each looked up once when the game starts:
 * - the open screen and setScreen: on Minecraft in 26.1, on minecraft.gui from 26.2;
 * - the HUD hidden by F1 and the chat: on Options/Gui in 26.1, on gui.hud from 26.2;
 * - the arm swing, the client-side swing source, the spear jab, keyboard keys and the swing
 *   packet, which 26.3 changed.
 */
final class Mc {
    private static final MethodHandles.Lookup LOOKUP = MethodHandles.publicLookup();
    private static final MethodHandle SCREEN = screenGetter();
    private static final MethodHandle SET_SCREEN = screenSetter();
    private static final MethodHandle HUD_HIDDEN = hudHidden();
    private static final MethodHandle CHAT = chat();
    // 26.3: swing(hand, SwingAnimation, boolean) and piercingAttack(SwingAnimation, PiercingWeapon).
    private static final Method SWING_ANIMATED = find(LivingEntity.class, "swing", InteractionHand.class,
            type("net.minecraft.world.item.component.SwingAnimation"), boolean.class);
    private static final Method PIERCING_ANIMATED = find(MultiPlayerGameMode.class, "piercingAttack",
            type("net.minecraft.world.item.component.SwingAnimation"), PiercingWeapon.class);
    private static final Object DEFAULT_SWING = staticField("net.minecraft.world.item.component.SwingAnimation", "DEFAULT");
    private static final Object ATTACK_ANIMATION = staticField("net.minecraft.core.component.DataComponents", "ATTACK_ANIMATION");
    private static final Object INTERACT_ANIMATION = staticField("net.minecraft.core.component.DataComponents",
            "INTERACT_ANIMATION");
    // 26.3: InputConstants.isKeyDown(int) and the keyboard key type named KEYBOARD (KEYSYM before).
    private static final Method KEY_DOWN_NO_WINDOW = find(InputConstants.class, "isKeyDown", int.class);
    private static final InputConstants.Type KEYBOARD = keyboardType();
    private static final Class<?> SWING_PACKET = type("net.minecraft.network.protocol.game.ServerboundSwingPacket");

    private Mc() {}

    /** The open screen, or null in game. */
    static Screen screen(Minecraft minecraft) {
        try {
            return (Screen) SCREEN.invokeExact(minecraft);
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    static void setScreen(Minecraft minecraft, Screen screen) {
        try {
            SET_SCREEN.invokeExact(minecraft, screen);
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    /** True while F1 hides the HUD. */
    static boolean hudHidden(Minecraft minecraft) {
        try {
            return (boolean) HUD_HIDDEN.invokeExact(minecraft);
        } catch (Throwable error) {
            return false;
        }
    }

    static ChatComponent chat(Minecraft minecraft) {
        try {
            return (ChatComponent) CHAT.invokeExact(minecraft);
        } catch (Throwable error) {
            throw new IllegalStateException(error);
        }
    }

    /** Swings the arm as after using an item (26.3 picks the item's own use animation). */
    static void swing(LivingEntity entity, InteractionHand hand) {
        swing(entity, hand, false);
    }

    /** Swings the arm as after a hit (26.3 picks the item's own attack animation). */
    static void swingAttack(LivingEntity entity, InteractionHand hand) {
        swing(entity, hand, true);
    }

    private static void swing(LivingEntity entity, InteractionHand hand, boolean attack) {
        if (SWING_ANIMATED == null) {
            entity.swing(hand);
            return;
        }
        try {
            SWING_ANIMATED.invoke(entity, hand, animation(entity.getItemInHand(hand), attack), false);
        } catch (ReflectiveOperationException ignored) {
            // no swing animation; the action itself already happened
        }
    }

    /** The spear jab with the spear's piercing settings (26.3 also wants its attack animation). */
    static void piercingAttack(MultiPlayerGameMode gameMode, ItemStack spear, PiercingWeapon weapon) {
        if (PIERCING_ANIMATED == null) {
            gameMode.piercingAttack(weapon);
            return;
        }
        try {
            PIERCING_ANIMATED.invoke(gameMode, animation(spear, true), weapon);
        } catch (ReflectiveOperationException error) {
            throw new IllegalStateException(error);
        }
    }

    /** True if the game swings the arm on our side for this result (CLIENT, or PREDICTED in 26.3). */
    static boolean swingsOnClient(InteractionResult result) {
        if (!(result instanceof InteractionResult.Success success)) {
            return false;
        }
        String source = success.swingSource().name();
        return source.equals("CLIENT") || source.equals("PREDICTED");
    }

    static boolean isKeyDown(Minecraft minecraft, int key) {
        if (KEY_DOWN_NO_WINDOW == null) {
            return InputConstants.isKeyDown(minecraft.getWindow(), key);
        }
        try {
            return (boolean) KEY_DOWN_NO_WINDOW.invoke(null, key);
        } catch (ReflectiveOperationException error) {
            return false;
        }
    }

    /** The keyboard key type (KEYSYM, or KEYBOARD in 26.3). */
    static InputConstants.Type keyboard() {
        return KEYBOARD;
    }

    /** An arm swing packet (gone in 26.3, where the swing rides on the attack or use). */
    static boolean isSwingPacket(Object message) {
        return SWING_PACKET != null && SWING_PACKET.isInstance(message);
    }

    private static Object animation(ItemStack stack, boolean attack) {
        Object component = attack ? ATTACK_ANIMATION : INTERACT_ANIMATION;
        Object animation = component == null ? null : stack.get((DataComponentType<?>) component);
        return animation != null ? animation : DEFAULT_SWING;
    }

    private static MethodHandle screenGetter() {
        try {
            return LOOKUP.findGetter(Minecraft.class, "screen", Screen.class);
        } catch (ReflectiveOperationException old) {
            try {
                return MethodHandles.filterReturnValue(gui(),
                        LOOKUP.findVirtual(Gui.class, "screen", MethodType.methodType(Screen.class)));
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("No screen getter in this Minecraft version", error);
            }
        }
    }

    private static MethodHandle screenSetter() {
        try {
            return LOOKUP.findVirtual(Minecraft.class, "setScreen", MethodType.methodType(void.class, Screen.class));
        } catch (ReflectiveOperationException old) {
            try {
                MethodHandle set = LOOKUP.findVirtual(Gui.class, "setScreen",
                        MethodType.methodType(void.class, Screen.class));
                return MethodHandles.filterArguments(set, 0, gui());
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("No setScreen in this Minecraft version", error);
            }
        }
    }

    private static MethodHandle hudHidden() {
        try {
            MethodHandle options = LOOKUP.findGetter(Minecraft.class, "options", Options.class);
            return MethodHandles.filterReturnValue(options, LOOKUP.findGetter(Options.class, "hideGui", boolean.class));
        } catch (ReflectiveOperationException old) {
            try {
                Class<?> hud = Class.forName("net.minecraft.client.gui.Hud", false, Gui.class.getClassLoader());
                MethodHandle toHud = MethodHandles.filterReturnValue(gui(), LOOKUP.findGetter(Gui.class, "hud", hud));
                return MethodHandles.filterReturnValue(toHud,
                        LOOKUP.findVirtual(hud, "isHidden", MethodType.methodType(boolean.class)));
            } catch (ReflectiveOperationException error) {
                return MethodHandles.dropArguments(MethodHandles.constant(boolean.class, false), 0, Minecraft.class);
            }
        }
    }

    private static MethodHandle chat() {
        MethodType getChat = MethodType.methodType(ChatComponent.class);
        try {
            return MethodHandles.filterReturnValue(gui(), LOOKUP.findVirtual(Gui.class, "getChat", getChat));
        } catch (ReflectiveOperationException old) {
            try {
                Class<?> hud = Class.forName("net.minecraft.client.gui.Hud", false, Gui.class.getClassLoader());
                MethodHandle toHud = MethodHandles.filterReturnValue(gui(), LOOKUP.findGetter(Gui.class, "hud", hud));
                return MethodHandles.filterReturnValue(toHud, LOOKUP.findVirtual(hud, "getChat", getChat));
            } catch (ReflectiveOperationException error) {
                throw new IllegalStateException("No chat in this Minecraft version", error);
            }
        }
    }

    private static MethodHandle gui() throws ReflectiveOperationException {
        return LOOKUP.findGetter(Minecraft.class, "gui", Gui.class);
    }

    private static InputConstants.Type keyboardType() {
        for (InputConstants.Type type : InputConstants.Type.values()) {
            if (type.name().equals("KEYSYM") || type.name().equals("KEYBOARD")) {
                return type;
            }
        }
        throw new IllegalStateException("No keyboard key type in this Minecraft version");
    }

    private static Class<?> type(String name) {
        try {
            return Class.forName(name, false, Minecraft.class.getClassLoader());
        } catch (ClassNotFoundException missing) {
            return null;
        }
    }

    private static Method find(Class<?> owner, String name, Class<?>... parameters) {
        for (Class<?> parameter : parameters) {
            if (parameter == null) {
                return null; // a type this version does not have
            }
        }
        try {
            return owner.getMethod(name, parameters);
        } catch (NoSuchMethodException missing) {
            return null;
        }
    }

    private static Object staticField(String owner, String name) {
        Class<?> type = type(owner);
        if (type == null) {
            return null;
        }
        try {
            return type.getField(name).get(null);
        } catch (ReflectiveOperationException missing) {
            return null;
        }
    }

    private static java.lang.reflect.Method onButton;
    private static int mouseClicks;
    private static long clicksLoggedMs;

    /** Every 5 s: how many clicks went through the mouse handler, and what a CPS mod shows. */
    private static void logClicks(net.minecraft.client.Minecraft minecraft) {
        long now = System.nanoTime() / 1_000_000;
        if (now - clicksLoggedMs < 5000) {
            return;
        }
        String shown = "no CPS mod found";
        try {
            Class<?> tracker = Class.forName("dev.x1eqn.bettercps.hud.CpsTracker", true,
                    net.minecraft.client.MouseHandler.class.getClassLoader());
            shown = "Better CPS shows " + tracker.getMethod("leftCps").invoke(null) + " left CPS";
        } catch (ReflectiveOperationException | RuntimeException | LinkageError ignored) {
            // no CPS mod
        }
        UraniumLog.log("mouse click: " + mouseClicks + " clicks through the mouse handler in the last "
                + (clicksLoggedMs == 0 ? "while" : (now - clicksLoggedMs) / 1000 + " s") + "; " + shown);
        mouseClicks = 0;
        clicksLoggedMs = now;
    }

    /**
     * A real press and release of this bind's mouse button, through the game's own mouse
     * handler: everything that listens for mouse clicks (the game, CPS counters, other mods)
     * sees it like a click of your finger. A bind on a keyboard key gets the game's key
     * click instead. Render thread only.
     */
    static void pressMouseBind(net.minecraft.client.Minecraft minecraft, net.minecraft.client.KeyMapping mapping) {
        com.mojang.blaze3d.platform.InputConstants.Key key =
                com.mojang.blaze3d.platform.InputConstants.getKey(mapping.saveString());
        if (key.getType() == com.mojang.blaze3d.platform.InputConstants.Type.MOUSE) {
            try {
                if (onButton == null) {
                    onButton = net.minecraft.client.MouseHandler.class.getDeclaredMethod("onButton", long.class,
                            net.minecraft.client.input.MouseButtonInfo.class, int.class);
                    onButton.setAccessible(true);
                }
                long window = minecraft.getWindow().handle();
                net.minecraft.client.input.MouseButtonInfo info =
                        new net.minecraft.client.input.MouseButtonInfo(key.getValue(), 0);
                onButton.invoke(minecraft.mouseHandler, window, info, org.lwjgl.glfw.GLFW.GLFW_PRESS);
                onButton.invoke(minecraft.mouseHandler, window, info, org.lwjgl.glfw.GLFW.GLFW_RELEASE);
                mouseClicks++;
                logClicks(minecraft);
                return;
            } catch (ReflectiveOperationException | RuntimeException error) {
                UraniumLog.log("mouse click: the game's mouse handler refused (" + error + "), used a key click");
            }
        }
        net.minecraft.client.KeyMapping.click(key);
    }

    private static java.lang.reflect.Method keyPress;
    // Keyboard mode: movement keys the modules press go through the game's keyboard
    // handler as real key presses and releases, so everything that listens to your keyboard
    // (keystroke displays, other mods) sees them.
    private static volatile boolean keyboardMode;

    static boolean isKeyboardMode() {
        return keyboardMode;
    }

    static void setKeyboardMode(boolean on) {
        keyboardMode = on;
    }

    static void toggleKeyboardMode() {
        keyboardMode = !keyboardMode;
    }

    /**
     * Holds or lets go of a movement key for a module. Keyboard mode: a real key press or
     * release through the game's keyboard (or mouse) handler, only when the state changes.
     * Off: the key is just set down or up. Render thread only.
     */
    static void key(net.minecraft.client.Minecraft minecraft, net.minecraft.client.KeyMapping mapping, boolean down) {
        if (!keyboardMode) {
            mapping.setDown(down);
            return;
        }
        if (mapping.isDown() == down) {
            return;
        }
        com.mojang.blaze3d.platform.InputConstants.Key key =
                com.mojang.blaze3d.platform.InputConstants.getKey(mapping.saveString());
        int action = down ? org.lwjgl.glfw.GLFW.GLFW_PRESS : org.lwjgl.glfw.GLFW.GLFW_RELEASE;
        try {
            long window = minecraft.getWindow().handle();
            if (key.getType() == com.mojang.blaze3d.platform.InputConstants.Type.MOUSE) {
                if (onButton == null) {
                    onButton = net.minecraft.client.MouseHandler.class.getDeclaredMethod("onButton", long.class,
                            net.minecraft.client.input.MouseButtonInfo.class, int.class);
                    onButton.setAccessible(true);
                }
                onButton.invoke(minecraft.mouseHandler, window,
                        new net.minecraft.client.input.MouseButtonInfo(key.getValue(), 0), action);
                return;
            }
            if (key.getValue() >= 0) {
                if (keyPress == null) {
                    keyPress = net.minecraft.client.KeyboardHandler.class.getDeclaredMethod("keyPress", long.class,
                            int.class, net.minecraft.client.input.KeyEvent.class);
                    keyPress.setAccessible(true);
                }
                int scancode = org.lwjgl.glfw.GLFW.glfwGetKeyScancode(key.getValue());
                keyPress.invoke(minecraft.keyboardHandler, window, action,
                        new net.minecraft.client.input.KeyEvent(key.getValue(), scancode, 0));
                return;
            }
        } catch (ReflectiveOperationException | RuntimeException error) {
            UraniumLog.log("keyboard mode: the game's key handler refused (" + error + "), set the key directly");
        }
        mapping.setDown(down);
    }
}
