package app;

import java.util.ArrayList;
import java.util.List;

/**
 * SkyBlock Mode: one switch for every SkyBlock helper. Turning it on turns them all on (not
 * Chat Cleaner, which hides chat lines), in one panel on the left of your screen, plus the
 * market tools in menus (price box, chest profit, price chart). Each one can still be
 * turned off in its settings. Turning it off turns them all off.
 */
final class SkyBlockMode {
    private static volatile boolean enabled;
    /** How big the panel's text is, and how wide it may get (longer lines are cut off). */
    static final Num PANEL_SIZE = Num.value(60, 100, 5, "%");
    static final Num PANEL_WIDTH = Num.value(170, 400, 10, " px");

    // Where the panel sits (its top-left corner), and whether it's folded to its title.
    private static volatile int panelX = 4;
    private static volatile int panelY = 20;
    private static volatile boolean folded;
    // Render thread only: dragging the panel with chat open.
    private static boolean dragging;
    private static boolean moved;
    private static double grabX;
    private static double grabY;
    private static double pressX;
    private static double pressY;

    private SkyBlockMode() {}

    static int panelX() {
        return panelX;
    }

    static int panelY() {
        return panelY;
    }

    static void setPanel(int x, int y) {
        panelX = x;
        panelY = y;
    }

    static boolean isFolded() {
        return folded;
    }

    static void setFolded(boolean on) {
        folded = on;
    }

    /** Chat is open: draw the panel to move, and follow the mouse while it's dragged. */
    static void drawInChat(net.minecraft.client.gui.GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        net.minecraft.client.Minecraft minecraft = net.minecraft.client.Minecraft.getInstance();
        if (!enabled || !SkyBlock.onSkyBlock()) {
            dragging = false;
            return;
        }
        if (dragging) {
            boolean held = org.lwjgl.glfw.GLFW.glfwGetMouseButton(minecraft.getWindow().handle(),
                    org.lwjgl.glfw.GLFW.GLFW_MOUSE_BUTTON_LEFT) == org.lwjgl.glfw.GLFW.GLFW_PRESS;
            if (Math.abs(mouseX - pressX) > 2 || Math.abs(mouseY - pressY) > 2) {
                moved = true;
            }
            if (held) {
                if (moved) {
                    panelX = (int) Math.round(mouseX - grabX);
                    panelY = (int) Math.round(mouseY - grabY);
                }
            } else {
                dragging = false;
                if (!moved) {
                    folded = !folded;
                }
                Settings.save(minecraft);
            }
        }
        SkyBlock.drawPanel(graphics, minecraft, true);
    }

    /** A click with chat open: true if it grabbed the panel's title (the chat doesn't get it). */
    static boolean grab(double mouseX, double mouseY, int button) {
        int[] box = SkyBlock.titleBox;
        if (!enabled || !SkyBlock.onSkyBlock() || button != 0 || mouseX < box[0] || mouseX > box[0] + box[2]
                || mouseY < box[1] || mouseY > box[1] + box[3]) {
            return false;
        }
        dragging = true;
        moved = false;
        pressX = mouseX;
        pressY = mouseY;
        grabX = mouseX - panelX;
        grabY = mouseY - panelY;
        return true;
    }

    static boolean isEnabled() {
        return enabled;
    }

    /** From saved settings: only the switch, the helpers keep their own saved state. */
    static void setEnabled(boolean on) {
        enabled = on;
    }

    static void toggleEnabled() {
        enabled = !enabled;
        for (SkyBlock.Feature feature : SkyBlock.features()) {
            if (!feature.id().equals("chatCleaner")) {
                feature.setEnabled(enabled);
            }
        }
    }

    /** Its settings: the market tools, then every helper with its own sliders and rows. */
    static List<Modules.Row> rows() {
        List<Modules.Row> rows = new ArrayList<>();
        rows.add(new Modules.Slider("Panel size", PANEL_SIZE));
        rows.add(new Modules.Slider("Panel width", PANEL_WIDTH));
        rows.add(new Modules.Toggle("Price box (hover an item)", SkyMarket::isPriceBox, SkyMarket::togglePriceBox));
        rows.add(new Modules.Toggle("Chest profit", SkyMarket::isChestProfit, SkyMarket::toggleChestProfit));
        rows.add(new Modules.Toggle("Price chart (shift + right-click)", SkyMarket::isChart, SkyMarket::toggleChart));
        for (int i = 0; i < SkyMarket.TOOLS.length; i++) {
            int index = i;
            rows.add(new Modules.Toggle(SkyMarket.TOOLS[i][1], () -> SkyMarket.TOOL_ON[index],
                    () -> SkyMarket.TOOL_ON[index] = !SkyMarket.TOOL_ON[index]));
        }
        for (SkyBlock.Feature feature : SkyBlock.features()) {
            rows.add(new Modules.Toggle(feature.name(), feature::isEnabled, feature::toggle));
            for (var num : feature.nums().entrySet()) {
                rows.add(new Modules.Shown(feature::isEnabled, new Modules.Slider("  " + num.getKey(), num.getValue())));
            }
            for (Modules.Row row : feature.rows()) {
                rows.add(new Modules.Shown(feature::isEnabled, row));
            }
        }
        return rows;
    }

    static void reset() {
        enabled = false;
        SkyMarket.uninstall();
    }
}
