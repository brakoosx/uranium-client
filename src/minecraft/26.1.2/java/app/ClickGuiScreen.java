package app;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.CharacterEvent;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.network.chat.Component;

/**
 * Uranium's menu, laid out like Meteor's and kept quiet like a ghost client: one small dark
 * window per category, side by side, each a plain list of its modules. Flat, no glow, one
 * purple accent.
 *
 * - Left-click a module: on or off. On ones have a purple bar on the left and white text.
 * - Middle-click a module (or "Key" in its settings): press any key or mouse button, side
 *   buttons too, and that key turns it on or off from then on. Backspace removes it.
 * - Right-click a module: its settings, in a window of their own (drag it by its title, x
 *   or Esc closes it). Point at a module for a moment to read what it does.
 * - Drag a category by its title to move it; click its title to fold it. The layout is saved.
 * - Type anywhere to search every module; Backspace edits, Esc clears.
 * - Bottom left: the server (click: combat on or off there; right-click: its own settings).
 *   Bottom right: Edit HUD and Unload.
 *
 * Settings rows: checkboxes, choices (click for a list), keys (click, then press a key or a
 * mouse button; Esc cancels), buttons, and sliders (drag; a range has two knobs; right-click
 * puts the default back). Every change is saved straight away (see Settings).
 */
public final class ClickGuiScreen extends Screen {
    private static final int COLUMN = 112;
    private static final int HEADER = 15;
    private static final int ROW = 13;
    private static final int GAP = 6;
    private static final int SETTINGS_W = 236;
    private static final int TITLE = 16;
    private static final int SETTING_ROW = 15;
    private static final int SEARCH_W = 170;
    // The slider's track starts this far into its row and stops this far before its end.
    private static final int SLIDER_LEFT = 104;
    private static final int SLIDER_VALUE = 46;
    private static final int PAD = 6;

    // Near-black panels, a hairline edge, grey text and one Meteor-purple accent.
    private static final int PANEL = 0xE60C0C0E;
    private static final int PANEL_SOLID = 0xF50E0E11;
    private static final int HEADER_BG = 0xF5141418;
    private static final int EDGE = 0x1CFFFFFF;
    private static final int HOVER = 0x12FFFFFF;
    private static final int TEXT = 0xFFEDEDF0;
    private static final int TEXT_OFF = 0xFF8E8E98;
    private static final int TEXT_DIM = 0xFF5A5A64;
    private static final int ACCENT = 0xFF913DE2;
    private static final int TRACK = 0xFF26262C;
    private static final int GREEN = 0xFF4ADE80;
    private static final int RED = 0xFFF8716C;
    private static final String VERSION = ClickGuiScreen.class.getPackageName().replace("app.", "");
    private static final String SETTINGS_WINDOW = "#settings";
    private static final String SEARCH_WINDOW = "#search";

    // The old single-window spot and tab, still saved so old settings files load the same.
    private static int windowX = -1;
    private static int windowY = -1;
    private static int category;
    // Each category window: x, y, folded (1) or not (0). Kept while the game runs and saved.
    private static final Map<String, int[]> WINDOWS = new LinkedHashMap<>();
    // Drawing order: the last one is on top.
    private static final List<String> ORDER = new ArrayList<>();
    // The module whose settings window is open, and where that window is.
    private static String open;
    private static int openX;
    private static int openY;

    private final Map<String, Float> fades = new HashMap<>();
    private float dt;
    private final List<Hit> hits = new ArrayList<>();
    private final List<SliderHit> sliders = new ArrayList<>();
    // Module rows this frame, for middle-click (set its key).
    private final List<RowHit> rowHits = new ArrayList<>();
    private final Map<String, Integer> scrolls = new HashMap<>();
    private final Map<String, Integer> maxScrolls = new HashMap<>();
    // Where each window is on screen this frame, for scrolling: name -> x1, y1, x2, y2.
    private final Map<String, int[]> boxes = new LinkedHashMap<>();
    private Num draggingNum;
    private boolean draggingHigh;
    private int dragTrackX1;
    private int dragTrackX2;
    private final List<Binder> binders = List.of(
            new Binder(SpearDash::isAwaitingBinding, SpearDash::bindKeyboard,
                    SpearDash::bindMouse, SpearDash::cancelBinding),
            new Binder(AutoStun::isAwaitingBinding, AutoStun::bindKeyboard, AutoStun::bindMouse,
                    AutoStun::cancelBinding),
            new Binder(AutoWeb::isAwaitingBinding, AutoWeb::bindKeyboard, AutoWeb::bindMouse, AutoWeb::cancelBinding),
            new Binder(QuickThrow::isAwaitingBinding, QuickThrow::bindKeyboard, QuickThrow::bindMouse,
                    QuickThrow::cancelBinding),
            new Binder(PotRefill::isAwaitingBinding, PotRefill::bindKeyboard, PotRefill::bindMouse,
                    PotRefill::cancelBinding),
            new Binder(PvpKeys::isAwaitingHeal, PvpKeys::bindHealKeyboard, PvpKeys::bindHealMouse, PvpKeys::cancelHeal),
            new Binder(PvpKeys::isAwaitingRod, PvpKeys::bindRodKeyboard, PvpKeys::bindRodMouse, PvpKeys::cancelRod),
            new Binder(AimAssist::isAwaitingBinding, AimAssist::bindKeyboard, AimAssist::bindMouse,
                    AimAssist::cancelBinding),
            new Binder(PearlCatch::isAwaitingBinding, PearlCatch::bindKeyboard, PearlCatch::bindMouse,
                    PearlCatch::cancelBinding),
            new Binder(ElytraSwap::isAwaitingBinding, ElytraSwap::bindKeyboard, ElytraSwap::bindMouse,
                    ElytraSwap::cancelBinding),
            new Binder(FreeCam::isAwaitingBinding, FreeCam::bindKeyboard, FreeCam::bindMouse, FreeCam::cancelBinding),
            new Binder(Utilities::isAwaitingZoomBinding, Utilities::bindZoomKeyboard, Utilities::bindZoomMouse,
                    Utilities::cancelZoomBinding),
            // Esc clears a HUD toggle key instead of cancelling (see UraniumHud).
            new Binder(() -> UraniumHud.awaitingToggle() >= 0, UraniumHud::bindToggleKeyboard,
                    UraniumHud::bindToggleMouse, null));
    private String query = "";
    // A key that just completed a binding also arrives as a typed character; it is not a search.
    private boolean swallowNextChar;
    // A window being dragged by its title, and whether it really moved (no move: a fold).
    private String dragTarget;
    private boolean dragMoved;
    private double dragOffsetX;
    private double dragOffsetY;
    private double pressX;
    private double pressY;
    private long lastFrameNs;
    private long openedNs;
    // Animations: when you last touched anything (idle after a few seconds), when each module
    // was last switched on (a quick sweep across its row), and what each was last frame.
    private long lastInputNs = System.nanoTime();
    private float idle;
    private final Map<String, Long> flashes = new HashMap<>();
    private final Map<String, Boolean> lastOn = new HashMap<>();
    private long settingsOpenedNs;
    private String settingsShown;
    // The module under the mouse, and since when, for its tooltip.
    private Modules.Module hovered;
    private Modules.Module lastHovered;
    private long hoverSinceNs;
    // The open dropdown (a Choice's list), if any.
    private Modules.Choice openChoice;
    private List<String> openOptions = List.of();
    private int openIndex;
    private int anchorRight;
    private int anchorY;
    private int anchorWidth;
    private int menuX1;
    private int menuY1;
    private int menuX2;
    private int menuY2;
    // Each choice's options in the order first seen, so its list keeps one order.
    private static final Map<String, List<String>> OPTIONS = new HashMap<>();
    private static final int MENU_ITEM = 13;
    private static final int MENU_PAD = 2;

    /** Somewhere clickable this frame, and what a left or right click there does. */
    private record Hit(int x1, int y1, int x2, int y2, Runnable left, Runnable right) {
        boolean contains(double x, double y) {
            return x >= x1 && x < x2 && y >= y1 && y < y2;
        }
    }

    /** A slider's row this frame, and its track. */
    private record SliderHit(int x1, int y1, int x2, int y2, int trackX1, int trackX2, Num num) {
        boolean contains(double x, double y) {
            return x >= x1 && x < x2 && y >= y1 && y < y2;
        }
    }

    /** A module's row this frame. */
    private record RowHit(int x1, int y1, int x2, int y2, String module) {}

    /** A module setting that is waiting for a key or mouse button. */
    private record Binder(BooleanSupplier awaiting, IntConsumer key, IntConsumer mouse, Runnable cancel) {}

    public ClickGuiScreen() {
        super(Component.literal("Uranium"));
    }

    @Override
    protected void init() {
        Minecraft minecraft = Minecraft.getInstance();
        InputLoop.install(minecraft);
        UraniumHud.install();
        SkyMarket.install();
        openedNs = System.nanoTime();
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        if (!HandProfile.isAsked()) {
            // The very first time: the mouse test, so the aim moves like your hand.
            HandProfile.markAsked();
            Mc.setScreen(Minecraft.getInstance(), new MouseTestScreen());
            return;
        }
        long now = System.nanoTime();
        dt = lastFrameNs == 0 ? 0 : Math.min(0.1F, (now - lastFrameNs) / 1.0E9F);
        lastFrameNs = now;
        hits.clear();
        sliders.clear();
        rowHits.clear();
        boxes.clear();
        hovered = null;
        Minecraft minecraft = Minecraft.getInstance();
        List<Modules.Category> categories = Modules.categories(minecraft);
        placeWindows(categories);

        // Idle: after 6 s without touching anything, dust drifts up behind the windows and
        // light runs along their purple lines. Any input and it fades away.
        idle = ease("idle", now - lastInputNs > 6_000_000_000L ? 1 : 0, 1.5F);
        if (idle > 0) {
            drawDust(graphics, now);
        }
        graphics.pose().pushMatrix();
        for (String name : ORDER) {
            for (int i = 0; i < categories.size(); i++) {
                Modules.Category entry = categories.get(i);
                if (entry.name().equals(name)) {
                    // Opening: each window drops in a moment after the one to its left, and its
                    // list unrolls.
                    float t = Math.max(0, Math.min(1, ((now - openedNs) / 1.0E6F - i * 35) / 180F));
                    float eased = 1 - (1 - t) * (1 - t) * (1 - t);
                    if (t <= 0) {
                        continue;
                    }
                    graphics.pose().pushMatrix();
                    graphics.pose().translate(0, -10 * (1 - eased));
                    drawCategory(graphics, entry, mouseX, mouseY, eased, now);
                    graphics.pose().popMatrix();
                }
            }
        }
        if (!query.isEmpty()) {
            drawSearch(graphics, categories, mouseX, mouseY);
        }
        drawSettingsWindow(graphics, categories, mouseX, mouseY);
        drawBottomBar(graphics, minecraft, mouseX, mouseY);
        drawTooltip(graphics, mouseX, mouseY, now);
        drawDropdown(graphics, mouseX, mouseY);
        graphics.pose().popMatrix();
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    /** New categories get a spot in a row along the top (a second row when the screen is narrow). */
    private void placeWindows(List<Modules.Category> categories) {
        int perRow = Math.max(1, (width - GAP) / (COLUMN + GAP));
        for (int i = 0; i < categories.size(); i++) {
            String name = categories.get(i).name();
            if (!WINDOWS.containsKey(name)) {
                int x = GAP + (i % perRow) * (COLUMN + GAP);
                int y = GAP + (i / perRow) * Math.max(HEADER * 2, height / 2);
                WINDOWS.put(name, new int[] {x, y, 0});
            }
            if (!ORDER.contains(name)) {
                ORDER.add(0, name);
            }
        }
        for (int[] spot : WINDOWS.values()) {
            spot[0] = clamp(spot[0], 0, width - COLUMN);
            spot[1] = clamp(spot[1], 0, height - HEADER - 14);
        }
    }

    private boolean hidden(Modules.Module module) {
        return module.name().equals("Debug") && !query.toLowerCase(Locale.ROOT).contains("deb");
    }

    /** One category: its title bar, then its modules (scrolls when taller than the screen). */
    private void drawCategory(GuiGraphicsExtractor graphics, Modules.Category entry, int mouseX, int mouseY,
            float unroll, long now) {
        String name = entry.name();
        int[] spot = WINDOWS.get(name);
        int x = spot[0];
        int y = spot[1];
        boolean folded = spot[2] == 1;
        List<Modules.Module> modules = new ArrayList<>();
        int on = 0;
        for (Modules.Module module : entry.modules()) {
            if (!hidden(module)) {
                modules.add(module);
                on += module.on().getAsBoolean() ? 1 : 0;
            }
        }
        int bodyTop = y + HEADER;
        int total = folded ? 0 : modules.size() * ROW;
        int bodyHeight = Math.min(Math.round(total * unroll), Math.max(0, height - 16 - bodyTop));
        int bottom = bodyTop + bodyHeight;
        boxes.put(name, new int[] {x, y, x + COLUMN, bottom});
        // Clicks on the window's empty parts stop here instead of falling through.
        hit(x, y, x + COLUMN, bottom, () -> raise(name), () -> raise(name));

        // Title bar: name in the middle, how many are on at the right, a purple line under it.
        boolean overTitle = inside(mouseX, mouseY, x, y, x + COLUMN, y + HEADER);
        graphics.fill(x, y, x + COLUMN, y + HEADER, overTitle ? blend(HEADER_BG, 0xFF26262C, 0.5F) : HEADER_BG);
        graphics.fill(x, bodyTop - 1, x + COLUMN, bodyTop, folded ? EDGE : ACCENT);
        shimmer(graphics, x, bodyTop - 1, COLUMN, now, name.hashCode());
        graphics.centeredText(font, name, x + COLUMN / 2, y + 4, TEXT);
        if (on > 0) {
            String count = String.valueOf(on);
            graphics.text(font, count, x + COLUMN - 5 - font.width(count), y + 4, ACCENT, false);
        }
        if (folded) {
            graphics.text(font, "+", x + 5, y + 4, TEXT_DIM, false);
        }
        hit(x, y, x + COLUMN, y + HEADER, () -> startDrag(name), () -> fold(name));
        if (folded || bodyHeight <= 0) {
            return;
        }

        graphics.fill(x, bodyTop, x + COLUMN, bottom, PANEL);
        int max = Math.max(0, total - bodyHeight);
        int scroll = clamp(scrolls.getOrDefault(name, 0), 0, max);
        scrolls.put(name, scroll);
        maxScrolls.put(name, max);
        graphics.enableScissor(x, bodyTop, x + COLUMN, bottom);
        int rowY = bodyTop - scroll;
        for (Modules.Module module : modules) {
            if (rowY + ROW > bodyTop && rowY < bottom) {
                drawModuleRow(graphics, module, x, rowY, x + COLUMN, bodyTop, bottom, mouseX, mouseY);
            }
            rowY += ROW;
        }
        graphics.disableScissor();
        if (max > 0) {
            int thumb = Math.max(10, bodyHeight * bodyHeight / total);
            int thumbY = bodyTop + (bodyHeight - thumb) * scroll / max;
            graphics.fill(x + COLUMN - 2, thumbY, x + COLUMN - 1, thumbY + thumb, 0x50FFFFFF);
        }
        graphics.fill(x, bottom, x + COLUMN, bottom + 1, EDGE);
    }

    /** A module in a list: purple bar and white text when on, grey when off. */
    private void drawModuleRow(GuiGraphicsExtractor graphics, Modules.Module module, int x1, int y, int x2,
            int viewTop, int viewBottom, int mouseX, int mouseY) {
        boolean on = module.on().getAsBoolean();
        boolean over = inside(mouseX, mouseY, x1, y, x2, y + ROW) && mouseY >= viewTop && mouseY < viewBottom;
        Boolean before = lastOn.put(module.name(), on);
        if (before != null && on && !before) {
            flashes.put(module.name(), System.nanoTime());
        }
        float lit = ease("on." + module.name(), on ? 1 : 0, 16);
        if (lit > 0) {
            graphics.fill(x1, y, x2, y + ROW, alpha(ACCENT, 0.16F * lit));
            graphics.fill(x1, y, x1 + 2, y + ROW, alpha(ACCENT, lit));
        }
        Long flashedAt = flashes.get(module.name());
        if (flashedAt != null) {
            // Switched on: a bright band sweeps across the row in a quarter second.
            float t = (System.nanoTime() - flashedAt) / 250.0E6F;
            if (t >= 1) {
                flashes.remove(module.name());
            } else {
                int bandX = x1 + Math.round((x2 - x1 + 30) * t) - 30;
                for (int i = 0; i < 30; i++) {
                    float a = (1 - Math.abs(i - 15) / 15F) * (1 - t);
                    graphics.fill(bandX + i, y, bandX + i + 1, y + ROW, alpha(0xFFC9A6F5, 0.45F * a));
                }
            }
        }
        if (over) {
            graphics.fill(x1, y, x2, y + ROW, HOVER);
            hovered = module;
        }
        boolean settingsOpen = module.name().equals(open);
        int textColor = on ? TEXT : over ? 0xFFC4C4CC : TEXT_OFF;
        // Its key, small and dim on the right (or a blinking "..." while you're setting one).
        String key = ModuleBinds.isAwaiting(module.name())
                ? ((System.nanoTime() / 400_000_000L) % 2 == 0 ? "..." : "") : ModuleBinds.shortLabel(module.name());
        int keyWidth = key == null ? 0 : font.width(key);
        graphics.text(font, font.plainSubstrByWidth(module.name(), x2 - x1 - PAD - 12 - keyWidth), x1 + PAD, y + 3,
                textColor, false);
        if (key != null) {
            graphics.text(font, key, x2 - 10 - keyWidth, y + 3, ModuleBinds.isAwaiting(module.name()) ? ACCENT
                    : TEXT_DIM, false);
        }
        if (!module.settings().isEmpty() || settingsOpen) {
            chevron(graphics, x2 - 6, y + ROW / 2, settingsOpen, settingsOpen ? ACCENT : over ? TEXT_OFF : TEXT_DIM);
        }
        int top = Math.max(y, viewTop);
        int bottom = Math.min(y + ROW, viewBottom);
        int rowY = y;
        if (bottom > top) {
            rowHits.add(new RowHit(x1, top, x2, bottom, module.name()));
        }
        hit(x1, top, x2, bottom, module.flip(), () -> openSettings(module, x2, rowY));
    }

    /** While you type: a window at the top with every module that matches, from any category. */
    private void drawSearch(GuiGraphicsExtractor graphics, List<Modules.Category> categories, int mouseX, int mouseY) {
        String needle = query.toLowerCase(Locale.ROOT);
        List<Modules.Module> found = new ArrayList<>();
        List<String> owners = new ArrayList<>();
        for (Modules.Category entry : categories) {
            for (Modules.Module module : entry.modules()) {
                if (!hidden(module) && (module.name().toLowerCase(Locale.ROOT).contains(needle)
                        || module.about().toLowerCase(Locale.ROOT).contains(needle))) {
                    found.add(module);
                    owners.add(entry.name());
                }
            }
        }
        int x = (width - SEARCH_W) / 2;
        int y = height / 5;
        int total = Math.max(ROW, found.size() * ROW);
        int bodyTop = y + HEADER;
        int bodyHeight = Math.min(total, Math.max(ROW, height - 16 - bodyTop));
        int bottom = bodyTop + bodyHeight;
        boxes.put(SEARCH_WINDOW, new int[] {x, y, x + SEARCH_W, bottom});
        hit(x, y, x + SEARCH_W, bottom, null, null);
        graphics.fill(x, y, x + SEARCH_W, y + HEADER, HEADER_BG);
        graphics.fill(x, bodyTop - 1, x + SEARCH_W, bodyTop, ACCENT);
        String caret = (System.nanoTime() / 500_000_000L) % 2 == 0 ? "_" : "";
        String shown = font.plainSubstrByWidth(query, SEARCH_W - 50, true);
        graphics.text(font, shown + caret, x + PAD, y + 4, TEXT, false);
        String count = found.size() + "";
        graphics.text(font, count, x + SEARCH_W - PAD - font.width(count), y + 4, TEXT_DIM, false);
        graphics.fill(x, bodyTop, x + SEARCH_W, bottom, PANEL_SOLID);
        if (found.isEmpty()) {
            graphics.text(font, "Nothing matches", x + PAD, bodyTop + 3, TEXT_DIM, false);
        }
        int max = Math.max(0, total - bodyHeight);
        int scroll = clamp(scrolls.getOrDefault(SEARCH_WINDOW, 0), 0, max);
        scrolls.put(SEARCH_WINDOW, scroll);
        maxScrolls.put(SEARCH_WINDOW, max);
        graphics.enableScissor(x, bodyTop, x + SEARCH_W, bottom);
        int rowY = bodyTop - scroll;
        for (int i = 0; i < found.size(); i++) {
            if (rowY + ROW > bodyTop && rowY < bottom) {
                drawModuleRow(graphics, found.get(i), x, rowY, x + SEARCH_W, bodyTop, bottom, mouseX, mouseY);
                String tag = owners.get(i);
                graphics.text(font, tag, x + SEARCH_W - 14 - font.width(tag), rowY + 3, TEXT_DIM, false);
            }
            rowY += ROW;
        }
        graphics.disableScissor();
        graphics.fill(x, bottom, x + SEARCH_W, bottom + 1, EDGE);
    }

    private void openSettings(Modules.Module module, int besideX, int rowY) {
        if (module.name().equals(open)) {
            open = null;
            return;
        }
        open = module.name();
        scrolls.put(SETTINGS_WINDOW, 0);
        // Beside the list it was opened from: on the right if it fits, else on the left.
        openX = besideX + 4 + SETTINGS_W <= width ? besideX + 4 : besideX - COLUMN - 4 - SETTINGS_W;
        openY = rowY - 2;
    }

    private Modules.Module find(List<Modules.Category> categories, String name) {
        for (Modules.Category entry : categories) {
            for (Modules.Module module : entry.modules()) {
                if (module.name().equals(name)) {
                    return module;
                }
            }
        }
        return null;
    }

    /** The open module's settings, Meteor style: a window with its name, what it does, and its rows. */
    private void drawSettingsWindow(GuiGraphicsExtractor graphics, List<Modules.Category> categories, int mouseX,
            int mouseY) {
        Modules.Module module = open == null ? null : find(categories, open);
        if (module == null) {
            open = null;
            return;
        }
        List<String> about = wrap(module.about(), SETTINGS_W - 2 * PAD, 3);
        List<Modules.Row> rows = new ArrayList<>();
        rows.add(new Modules.Toggle("Enabled", module.on(), module.flip()));
        String moduleName = module.name();
        rows.add(new Modules.Bind("Key", () -> ModuleBinds.label(moduleName), () -> ModuleBinds.isAwaiting(moduleName),
                () -> ModuleBinds.await(moduleName)));
        rows.addAll(Modules.visible(module.settings()));
        int aboutHeight = about.size() * 10 + 6;
        int total = rows.size() * SETTING_ROW;
        int wanted = TITLE + aboutHeight + total + 2;
        int h = Math.min(wanted, height - 20);
        openX = clamp(openX, 0, width - SETTINGS_W);
        openY = clamp(openY, 0, height - h - 14);
        if (!module.name().equals(settingsShown)) {
            settingsShown = module.name();
            settingsOpenedNs = System.nanoTime();
        }
        // Opening: it slides in from the side and grows to its height.
        float t = Math.min(1, (System.nanoTime() - settingsOpenedNs) / 160.0E6F);
        float eased = 1 - (1 - t) * (1 - t) * (1 - t);
        int x = openX - Math.round(8 * (1 - eased));
        int y = openY;
        int x2 = x + SETTINGS_W;
        int y2 = y + Math.max(TITLE, Math.round(h * eased));
        boxes.put(SETTINGS_WINDOW, new int[] {x, y, x2, y2});
        hit(x - 1, y - 1, x2 + 1, y2 + 1, null, null);
        // A hairline around it, the title bar, and the body.
        graphics.fill(x - 1, y - 1, x2 + 1, y2 + 1, EDGE);
        graphics.fill(x, y, x2, y + TITLE, HEADER_BG);
        graphics.fill(x, y + TITLE - 1, x2, y + TITLE, ACCENT);
        shimmer(graphics, x, y + TITLE - 1, SETTINGS_W, System.nanoTime(), 7);
        graphics.fill(x, y + TITLE, x2, y2, PANEL_SOLID);
        graphics.text(font, font.plainSubstrByWidth(module.name(), SETTINGS_W - 40), x + PAD, y + 4, TEXT, false);
        hit(x, y, x2 - 16, y + TITLE, () -> startDrag(SETTINGS_WINDOW), null);
        boolean overClose = inside(mouseX, mouseY, x2 - 16, y, x2, y + TITLE);
        cross(graphics, x2 - 8, y + TITLE / 2, overClose ? RED : TEXT_OFF);
        Runnable close = () -> open = null;
        hit(x2 - 16, y, x2, y + TITLE, close, close);
        int ay = y + TITLE + 4;
        for (String line : about) {
            graphics.text(font, line, x + PAD, ay, TEXT_DIM, false);
            ay += 10;
        }
        int top = y + TITLE + aboutHeight;
        graphics.fill(x + PAD, top - 2, x2 - PAD, top - 1, EDGE);
        int max = Math.max(0, total - (y2 - top));
        int scroll = clamp(scrolls.getOrDefault(SETTINGS_WINDOW, 0), 0, max);
        scrolls.put(SETTINGS_WINDOW, scroll);
        maxScrolls.put(SETTINGS_WINDOW, max);
        graphics.enableScissor(x, top, x2, y2);
        int rowY = top - scroll;
        for (int i = 0; i < rows.size(); i++) {
            if (rowY + SETTING_ROW > top && rowY < y2) {
                drawSettingRow(graphics, module, rows.get(i), i, x, rowY, x2, mouseX, mouseY, top, y2);
            }
            rowY += SETTING_ROW;
        }
        graphics.disableScissor();
        if (max > 0) {
            int view = y2 - top;
            int thumb = Math.max(10, view * view / total);
            int thumbY = top + (view - thumb) * scroll / max;
            graphics.fill(x2 - 2, thumbY, x2 - 1, thumbY + thumb, 0x50FFFFFF);
        }
        if (inside(mouseX, mouseY, x, y, x2, y2)) {
            hovered = null; // no module tooltip through this window
        }
    }

    private void drawSettingRow(GuiGraphicsExtractor graphics, Modules.Module module, Modules.Row row, int index,
            int x1, int y, int x2, int mouseX, int mouseY, int viewTop, int viewBottom) {
        boolean over = inside(mouseX, mouseY, x1, y, x2, y + SETTING_ROW) && mouseY >= viewTop && mouseY < viewBottom;
        boolean dragged = row instanceof Modules.Slider held && held.num() == draggingNum;
        if (over || dragged) {
            graphics.fill(x1, y, x2, y + SETTING_ROW, HOVER);
        }
        int top = Math.max(y, viewTop);
        int bottom = Math.min(y + SETTING_ROW, viewBottom);
        int textY = y + 4;
        int labelX = x1 + PAD;
        int right = x2 - PAD;
        switch (row) {
            case Modules.Toggle toggle -> {
                boolean on = toggle.on().getAsBoolean();
                graphics.text(font, font.plainSubstrByWidth(toggle.label(), right - 14 - labelX), labelX, textY,
                        on ? TEXT : TEXT_OFF, false);
                if (toggle.more() != null) {
                    boolean shown = toggle.open() != null && toggle.open().getAsBoolean();
                    int labelEnd = labelX + Math.min(font.width(toggle.label()), right - 14 - labelX);
                    chevron(graphics, labelEnd + 6, y + SETTING_ROW / 2, shown, over ? TEXT_OFF : TEXT_DIM);
                    if (over && !shown) {
                        graphics.text(font, "right-click", right - 14 - font.width("right-click"), textY, TEXT_DIM,
                                false);
                    }
                }
                checkbox(graphics, right - 8, y + 3, on, over);
                hit(x1, top, x2, bottom, toggle.flip(), toggle.more());
            }
            case Modules.Choice choice -> {
                String value = choice.value().get();
                int valueX = right - font.width(value) - 8;
                graphics.text(font, font.plainSubstrByWidth(choice.label(), Math.max(0, valueX - labelX - 6)),
                        labelX, textY, TEXT_OFF, false);
                boolean shown = choice == openChoice;
                graphics.text(font, value, valueX, textY, shown || over ? TEXT : 0xFFB98AF0, false);
                chevron(graphics, right - 2, y + SETTING_ROW / 2, true, over ? TEXT_OFF : TEXT_DIM);
                int rowY = y;
                int width = right - valueX + 6;
                hit(x1, top, x2, bottom, () -> openDropdown(choice, right + 2, rowY, width), null);
            }
            case Modules.Shown shown -> {
                // Unwrapped by Modules.visible before drawing.
            }
            case Modules.Bind bind -> {
                boolean waiting = bind.awaiting().getAsBoolean();
                String value = waiting && !bind.value().get().startsWith("Press") ? "Press a key..." : bind.value().get();
                String boxed = "[" + value + "]";
                int valueX = right - font.width(boxed);
                graphics.text(font, font.plainSubstrByWidth(bind.label(), Math.max(0, valueX - labelX - 6)), labelX,
                        textY, TEXT_OFF, false);
                boolean blink = waiting && (System.nanoTime() / 400_000_000L) % 2 == 0;
                graphics.text(font, boxed, valueX, textY, waiting ? (blink ? ACCENT : TEXT) : over ? TEXT : TEXT_OFF,
                        false);
                hit(x1, top, x2, bottom, bind.await(), null);
            }
            case Modules.Action action -> {
                int color = over ? 0xFFC9A6F5 : 0xFFB98AF0;
                graphics.text(font, font.plainSubstrByWidth(action.label().get(), right - labelX - 8), labelX, textY,
                        color, false);
                chevron(graphics, right - 2, y + SETTING_ROW / 2, false, color);
                hit(x1, top, x2, bottom, action.run(), null);
            }
            case Modules.Slider slider -> {
                Num num = slider.num();
                boolean active = num == draggingNum;
                graphics.text(font, font.plainSubstrByWidth(slider.label(), SLIDER_LEFT - PAD - 6), labelX, textY,
                        TEXT_OFF, false);
                String value = num.label();
                graphics.text(font, value, right - font.width(value), textY, over || active ? TEXT : TEXT_OFF, false);
                int trackX1 = x1 + SLIDER_LEFT;
                int trackX2 = right - SLIDER_VALUE;
                if (trackX2 - trackX1 >= 20) {
                    int trackY = y + SETTING_ROW / 2;
                    int lowX = trackX1 + (trackX2 - trackX1) * num.low() / num.limit;
                    int highX = trackX1 + (trackX2 - trackX1) * num.high() / num.limit;
                    graphics.fill(trackX1, trackY - 1, trackX2, trackY + 1, TRACK);
                    graphics.fill(num.range ? lowX : trackX1, trackY - 1, highX, trackY + 1, ACCENT);
                    if (num.range) {
                        knob(graphics, lowX, trackY, active && !draggingHigh || over);
                    }
                    knob(graphics, highX, trackY, active && (draggingHigh || !num.range) || over);
                    if (bottom > top) {
                        sliders.add(new SliderHit(x1, top, x2, bottom, trackX1, trackX2, num));
                    }
                }
            }
        }
    }

    /** Bottom left: the build and the server; bottom right: Edit HUD and Unload. */
    private void drawBottomBar(GuiGraphicsExtractor graphics, Minecraft minecraft, int mouseX, int mouseY) {
        int y = height - 11;
        int x = GAP;
        graphics.text(font, "Uranium", x, y, ACCENT, false);
        x += font.width("Uranium") + 4;
        graphics.text(font, VERSION, x, y, TEXT_DIM, false);
        x += font.width(VERSION) + 10;
        boolean combat = Settings.combatAllowed(minecraft);
        String server = font.plainSubstrByWidth(Settings.currentServer(minecraft), 140);
        int serverEnd = x + 8 + font.width(server);
        boolean overServer = inside(mouseX, mouseY, x - 2, y - 2, serverEnd + 2, y + 10);
        graphics.fill(x, y + 2, x + 4, y + 6, combat ? GREEN : RED);
        graphics.text(font, server, x + 8, y, overServer ? TEXT : TEXT_OFF, false);
        hit(x - 2, y - 2, serverEnd + 2, y + 10, () -> Settings.toggleCombatHere(minecraft),
                () -> Settings.toggleOwnSettingsHere(minecraft));
        x = serverEnd + 10;
        int right = width - GAP;
        right = textButton(graphics, "Unload", right, y, RED, mouseX, mouseY, () -> {
            InputLoop.requestUnload();
            onClose();
        });
        right = textButton(graphics, "Edit HUD", right - 10, y, TEXT_OFF, mouseX, mouseY,
                () -> Mc.setScreen(minecraft, new HudEditorScreen()));
        String status = SpearDash.status().isBlank()
                ? "type to search  ·  right-click a module for its settings" : SpearDash.status();
        status = font.plainSubstrByWidth(status, Math.max(0, right - x - 12));
        graphics.text(font, status, x, y, TEXT_DIM, false);
    }

    /** A plain text button ending at right, underlined when pointed at; returns its left edge. */
    private int textButton(GuiGraphicsExtractor graphics, String label, int right, int y, int color, int mouseX,
            int mouseY, Runnable action) {
        int left = right - font.width(label);
        boolean over = inside(mouseX, mouseY, left - 2, y - 2, right + 2, y + 10);
        graphics.text(font, label, left, y, over ? (color == RED ? RED : TEXT) : color == RED ? 0xFFB05A57 : color,
                false);
        if (over) {
            graphics.fill(left, y + 9, right, y + 10, color == RED ? RED : TEXT_OFF);
        }
        hit(left - 2, y - 2, right + 2, y + 10, action, null);
        return left;
    }

    /** What the module under the mouse does, after a moment. */
    private void drawTooltip(GuiGraphicsExtractor graphics, int mouseX, int mouseY, long now) {
        if (hovered != lastHovered) {
            lastHovered = hovered;
            hoverSinceNs = now;
        }
        if (hovered == null || openChoice != null || dragTarget != null || now - hoverSinceNs < 450_000_000L
                || hovered.about().isBlank()) {
            return;
        }
        List<String> lines = wrap(hovered.about(), 180, 4);
        int w = 0;
        for (String line : lines) {
            w = Math.max(w, font.width(line));
        }
        int h = lines.size() * 10 + 6;
        int x = mouseX + 10;
        int y = mouseY + 10;
        if (x + w + 8 > width) {
            x = mouseX - w - 14;
        }
        if (y + h > height) {
            y = mouseY - h - 4;
        }
        graphics.fill(x - 1, y - 1, x + w + 9, y + h + 1, EDGE);
        graphics.fill(x, y, x + w + 8, y + h, PANEL_SOLID);
        graphics.fill(x, y, x + 1, y + h, ACCENT);
        int ly = y + 4;
        for (String line : lines) {
            graphics.text(font, line, x + 5, ly, TEXT_OFF, false);
            ly += 10;
        }
    }

    /** Splits text into lines that fit, at most this many (the last one cut short). */
    private List<String> wrap(String text, int width, int maxLines) {
        List<String> lines = new ArrayList<>();
        String rest = text;
        while (!rest.isEmpty() && lines.size() < maxLines) {
            String line = font.plainSubstrByWidth(rest, width);
            if (line.isEmpty()) {
                break;
            }
            if (line.length() < rest.length() && lines.size() < maxLines - 1) {
                int space = line.lastIndexOf(' ');
                if (space > 0) {
                    line = line.substring(0, space);
                }
            }
            lines.add(line);
            rest = rest.substring(line.length()).stripLeading();
        }
        return lines;
    }

    /** Idle: a bright stretch of light running along a purple line. */
    private void shimmer(GuiGraphicsExtractor graphics, int x, int y, int width, long now, int seed) {
        if (idle <= 0) {
            return;
        }
        float t = (float) ((now / 1.0E9 * 0.35 + (seed & 0xFF) / 255.0) % 1.6);
        if (t > 1) {
            return; // a pause between runs
        }
        int center = x + Math.round((width + 40) * t) - 20;
        for (int i = -20; i <= 20; i++) {
            int px = center + i;
            if (px >= x && px < x + width) {
                float a = (1 - Math.abs(i) / 20F) * idle;
                graphics.fill(px, y, px + 1, y + 1, alpha(0xFFE9D8FF, a));
            }
        }
    }

    /** Idle: specks of purple dust drifting slowly up the screen. */
    private void drawDust(GuiGraphicsExtractor graphics, long now) {
        double seconds = now / 1.0E9;
        for (int i = 0; i < 48; i++) {
            long h = i * 2654435761L;
            double speed = 6 + (h >>> 8 & 0xFF) / 255.0 * 14;
            double drift = ((h >>> 16 & 0xFF) / 255.0 - 0.5) * 12;
            int x = (int) ((h & 0xFFFF) / 65535.0 * width + Math.sin(seconds * 0.4 + i) * drift);
            int y = height - (int) ((seconds * speed + (h >>> 24 & 0xFFFF)) % (height + 20));
            float a = idle * (0.25F + 0.35F * (float) ((h >>> 40 & 0xFF) / 255.0));
            int size = (h >>> 48 & 3) == 0 ? 2 : 1;
            graphics.fill(x, y, x + size, y + size, alpha(i % 3 == 0 ? 0xFFE9D8FF : ACCENT, a));
        }
    }

    @Override
    public void mouseMoved(double mouseX, double mouseY) {
        lastInputNs = System.nanoTime();
        super.mouseMoved(mouseX, mouseY);
    }

    /** A small square: filled purple with a dark center tick when on, an outline when off. */
    private static void checkbox(GuiGraphicsExtractor graphics, int x, int y, boolean on, boolean over) {
        int size = 9;
        if (on) {
            graphics.fill(x, y, x + size, y + size, ACCENT);
            graphics.fill(x + 3, y + 3, x + size - 3, y + size - 3, 0xFFEDE2FA);
        } else {
            int edge = over ? TEXT_OFF : TEXT_DIM;
            graphics.fill(x, y, x + size, y + 1, edge);
            graphics.fill(x, y + size - 1, x + size, y + size, edge);
            graphics.fill(x, y, x + 1, y + size, edge);
            graphics.fill(x + size - 1, y, x + size, y + size, edge);
        }
    }

    /** A slider knob: a thin white bar, a little taller when pointed at or dragged. */
    private static void knob(GuiGraphicsExtractor graphics, int x, int y, boolean lit) {
        int half = lit ? 4 : 3;
        graphics.fill(x - 1, y - half, x + 1, y + half, lit ? 0xFFFFFFFF : 0xFFD8D8DE);
    }

    /** A small x, 5 by 5 pixels, centered on x, y. */
    private static void cross(GuiGraphicsExtractor graphics, int x, int y, int color) {
        for (int i = -2; i <= 2; i++) {
            graphics.fill(x + i, y + i, x + i + 1, y + i + 1, color);
            graphics.fill(x + i, y - i, x + i + 1, y - i + 1, color);
        }
    }

    /** A small chevron pointing right, or down when open. */
    private static void chevron(GuiGraphicsExtractor graphics, int x, int y, boolean down, int color) {
        for (int i = 0; i < 3; i++) {
            if (down) {
                graphics.fill(x - 3 + i, y - 1 + i, x - 2 + i, y + i, color);
                graphics.fill(x + 1 - i, y - 1 + i, x + 2 - i, y + i, color);
            } else {
                graphics.fill(x - 1 + i, y - 3 + i, x + i, y - 2 + i, color);
                graphics.fill(x - 1 + i, y + 1 - i, x + i, y + 2 - i, color);
            }
        }
    }

    /** Eases a named value toward a target (about speed per second); for fades. */
    private float ease(String key, float target, float speed) {
        float value = fades.getOrDefault(key, target);
        value += (target - value) * Math.min(1, dt * speed);
        if (Math.abs(target - value) < 0.01F) {
            value = target;
        }
        fades.put(key, value);
        return value;
    }

    /** The color with its opacity scaled by amount. */
    private static int alpha(int color, float amount) {
        int a = Math.round(((color >>> 24) & 0xFF) * Math.max(0, Math.min(1, amount)));
        return (a << 24) | (color & 0xFFFFFF);
    }

    /** The slider value under the mouse, snapped by the setting itself. */
    private static int sliderValue(Num num, double mouseX, int trackX1, int trackX2) {
        double along = Math.max(0, Math.min(1, (mouseX - trackX1) / (double) (trackX2 - trackX1)));
        return (int) Math.round(along * num.limit);
    }

    private void dragSlider(double mouseX) {
        int value = sliderValue(draggingNum, mouseX, dragTrackX1, dragTrackX2);
        if (draggingHigh) {
            draggingNum.setHigh(value);
        } else {
            draggingNum.setLow(value);
        }
    }

    /**
     * Opens a choice's list. Its options are found by stepping it all the way round (back to
     * where it was), the first time, and kept in that order after.
     */
    private void openDropdown(Modules.Choice choice, int right, int rowY, int width) {
        String key = choice.label() + "@" + System.identityHashCode(choice.next().getClass());
        String current = choice.value().get();
        List<String> options = OPTIONS.get(key);
        if (options == null || !options.contains(current)) {
            options = new ArrayList<>();
            options.add(current);
            for (int i = 0; i < 16; i++) {
                choice.next().run();
                String value = choice.value().get();
                if (value.equals(current) || options.contains(value)) {
                    break;
                }
                options.add(value);
            }
            for (int guard = 0; guard < 32 && !choice.value().get().equals(current); guard++) {
                choice.next().run();
            }
            OPTIONS.put(key, options);
        }
        if (options.size() < 2) {
            choice.next().run(); // nothing to pick between: just steps
            changed();
            return;
        }
        openChoice = choice;
        openOptions = options;
        openIndex = options.indexOf(current);
        anchorRight = right;
        anchorY = rowY;
        anchorWidth = width;
    }

    private void closeDropdown() {
        openChoice = null;
    }

    /** The open list: just under the row, the current one in purple, the one under the mouse lit. */
    private void drawDropdown(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        if (openChoice == null) {
            return;
        }
        int widest = 0;
        for (String option : openOptions) {
            widest = Math.max(widest, font.width(option));
        }
        int w = Math.max(anchorWidth, widest + 14);
        int h = openOptions.size() * MENU_ITEM + 2 * MENU_PAD;
        int x2 = Math.min(width - 2, anchorRight);
        int x1 = Math.max(2, x2 - w);
        int y1 = anchorY + SETTING_ROW;
        if (y1 + h > height - 2) {
            y1 = Math.max(2, anchorY - h);
        }
        int y2 = y1 + h;
        menuX1 = x1;
        menuY1 = y1;
        menuX2 = x2;
        menuY2 = y2;
        graphics.fill(x1 - 1, y1 - 1, x2 + 1, y2 + 1, EDGE);
        graphics.fill(x1, y1, x2, y2, 0xFA121216);
        for (int i = 0; i < openOptions.size(); i++) {
            int iy = y1 + MENU_PAD + i * MENU_ITEM;
            boolean over = inside(mouseX, mouseY, x1, iy, x2, iy + MENU_ITEM);
            if (over) {
                graphics.fill(x1, iy, x2, iy + MENU_ITEM, alpha(ACCENT, 0.35F));
            }
            if (i == openIndex) {
                graphics.fill(x1, iy, x1 + 2, iy + MENU_ITEM, ACCENT);
            }
            graphics.text(font, openOptions.get(i), x1 + 7, iy + 3, i == openIndex || over ? TEXT : TEXT_OFF, false);
        }
    }

    /** A click while the list is open: picks the option under it, or just closes the list. */
    private void clickDropdown(double mouseX, double mouseY) {
        Modules.Choice choice = openChoice;
        closeDropdown();
        if (!inside(mouseX, mouseY, menuX1, menuY1, menuX2, menuY2)) {
            return;
        }
        int picked = (int) Math.floor((mouseY - menuY1 - MENU_PAD) / MENU_ITEM);
        if (picked < 0 || picked >= openOptions.size() || picked == openIndex) {
            return;
        }
        int steps = Math.floorMod(picked - openIndex, openOptions.size());
        for (int i = 0; i < steps; i++) {
            choice.next().run();
        }
        changed();
    }

    private void raise(String name) {
        if (ORDER.remove(name)) {
            ORDER.add(name);
        }
    }

    private void fold(String name) {
        int[] spot = WINDOWS.get(name);
        if (spot != null) {
            spot[2] = spot[2] == 1 ? 0 : 1;
            changed();
        }
    }

    private void startDrag(String name) {
        dragTarget = name;
        dragMoved = false;
        raise(name);
    }

    private int[] spotOf(String name) {
        return name.equals(SETTINGS_WINDOW) ? new int[] {openX, openY} : WINDOWS.get(name);
    }

    private void hit(int x1, int y1, int x2, int y2, Runnable left, Runnable right) {
        if (y2 > y1) {
            hits.add(new Hit(x1, y1, x2, y2, left, right));
        }
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        lastInputNs = System.nanoTime();
        if (ModuleBinds.isAwaiting()) {
            ModuleBinds.pressMouse(event.button()); // any button, the side ones too
            changed();
            return true;
        }
        for (Binder binder : binders) {
            if (binder.awaiting().getAsBoolean()) {
                binder.mouse().accept(event.button());
                changed();
                return true;
            }
        }
        if (openChoice != null) {
            if (event.button() == 0) {
                clickDropdown(event.x(), event.y());
            } else {
                closeDropdown();
            }
            return true;
        }
        if (event.button() == 2) {
            // Middle-click a module: set its key (like Meteor).
            for (int i = rowHits.size() - 1; i >= 0; i--) {
                RowHit row = rowHits.get(i);
                if (event.x() >= row.x1() && event.x() < row.x2() && event.y() >= row.y1() && event.y() < row.y2()) {
                    ModuleBinds.await(row.module());
                    return true;
                }
            }
        }
        for (SliderHit slider : sliders) {
            if (!slider.contains(event.x(), event.y())) {
                continue;
            }
            Num num = slider.num();
            if (event.button() == 1) {
                num.reset();
                changed();
            } else if (event.button() == 0) {
                // The knob nearer the click moves; past either end, that end's knob.
                int value = sliderValue(num, event.x(), slider.trackX1(), slider.trackX2());
                draggingHigh = num.range && (value > num.high()
                        || (value >= num.low() && value - num.low() > num.high() - value));
                draggingNum = num;
                dragTrackX1 = slider.trackX1();
                dragTrackX2 = slider.trackX2();
                dragSlider(event.x());
            }
            return true;
        }
        for (int i = hits.size() - 1; i >= 0; i--) {
            Hit area = hits.get(i);
            if (!area.contains(event.x(), event.y())) {
                continue;
            }
            Runnable action = event.button() == 1 ? area.right() : event.button() == 0 ? area.left() : null;
            if (action != null) {
                action.run();
                if (dragTarget != null) {
                    int[] spot = spotOf(dragTarget);
                    dragOffsetX = event.x() - spot[0];
                    dragOffsetY = event.y() - spot[1];
                    pressX = event.x();
                    pressY = event.y();
                } else {
                    changed();
                }
            }
            return true;
        }
        if (event.button() == 0 && open != null) {
            open = null; // a click on empty space closes the settings window
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (draggingNum != null) {
            dragSlider(event.x());
            return true;
        }
        if (dragTarget != null) {
            if (Math.abs(event.x() - pressX) > 2 || Math.abs(event.y() - pressY) > 2) {
                dragMoved = true;
            }
            if (dragMoved) {
                int x = (int) Math.round(event.x() - dragOffsetX);
                int y = (int) Math.round(event.y() - dragOffsetY);
                if (dragTarget.equals(SETTINGS_WINDOW)) {
                    openX = x;
                    openY = y;
                } else {
                    int[] spot = WINDOWS.get(dragTarget);
                    spot[0] = clamp(x, 0, width - COLUMN);
                    spot[1] = clamp(y, 0, height - HEADER - 14);
                }
            }
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        if (draggingNum != null) {
            draggingNum = null;
            changed();
            return true;
        }
        if (dragTarget != null) {
            String target = dragTarget;
            dragTarget = null;
            if (!dragMoved && !target.equals(SETTINGS_WINDOW)) {
                fold(target); // a click on a title without moving folds it
            } else {
                changed();
            }
            return true;
        }
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        lastInputNs = System.nanoTime();
        closeDropdown();
        // The topmost window under the mouse: settings, then search, then categories front to back.
        List<String> order = new ArrayList<>();
        order.add(SETTINGS_WINDOW);
        order.add(SEARCH_WINDOW);
        for (int i = ORDER.size() - 1; i >= 0; i--) {
            order.add(ORDER.get(i));
        }
        for (String name : order) {
            int[] box = boxes.get(name);
            if (box != null && inside(mouseX, mouseY, box[0], box[1], box[2], box[3])) {
                int max = maxScrolls.getOrDefault(name, 0);
                scrolls.put(name, clamp(scrolls.getOrDefault(name, 0) - (int) Math.round(scrollY * 14), 0, max));
                return true;
            }
        }
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        lastInputNs = System.nanoTime();
        if (ModuleBinds.isAwaiting()) {
            ModuleBinds.pressKey(event.key()); // Esc cancels, Backspace or Delete removes
            swallowNextChar = true;
            changed();
            return true;
        }
        for (Binder binder : binders) {
            if (binder.awaiting().getAsBoolean()) {
                if (event.key() == 256 && binder.cancel() != null) {
                    binder.cancel().run();
                } else {
                    binder.key().accept(event.key());
                }
                swallowNextChar = true;
                changed();
                return true;
            }
        }
        if (openChoice != null && event.key() == 256) { // Esc closes the list, not the screen
            closeDropdown();
            return true;
        }
        if (!query.isEmpty()) {
            if (event.key() == 259) { // Backspace
                query = query.substring(0, query.length() - 1);
                scrolls.put(SEARCH_WINDOW, 0);
                return true;
            }
            if (event.key() == 256) { // Esc clears the search first
                query = "";
                return true;
            }
        }
        if (event.key() == 256 && open != null) { // then closes the settings window
            open = null;
            return true;
        }
        return super.keyPressed(event);
    }

    /** Typing anywhere searches. */
    @Override
    public boolean charTyped(CharacterEvent event) {
        if (swallowNextChar) {
            swallowNextChar = false;
            return true;
        }
        if (System.nanoTime() - openedNs < 200_000_000L) {
            // The Numpad 8 that opened the menu also arrives as a typed 8; not a search.
            return true;
        }
        if (!event.isAllowedChatCharacter() || query.length() >= 24) {
            return false;
        }
        if (query.isEmpty() && event.codepointAsString().isBlank()) {
            return true;
        }
        query += event.codepointAsString();
        scrolls.put(SEARCH_WINDOW, 0);
        return true;
    }

    /** Saves the settings after any change. */
    private void changed() {
        Settings.save(Minecraft.getInstance());
    }

    private static int blend(int from, int to, float amount) {
        int a = (int) (((from >>> 24) & 0xFF) + (((to >>> 24) & 0xFF) - ((from >>> 24) & 0xFF)) * amount);
        int r = (int) (((from >> 16) & 0xFF) + (((to >> 16) & 0xFF) - ((from >> 16) & 0xFF)) * amount);
        int g = (int) (((from >> 8) & 0xFF) + (((to >> 8) & 0xFF) - ((from >> 8) & 0xFF)) * amount);
        int b = (int) ((from & 0xFF) + ((to & 0xFF) - (from & 0xFF)) * amount);
        return (a << 24) | (r << 16) | (g << 8) | b;
    }

    private static boolean inside(double x, double y, int x1, int y1, int x2, int y2) {
        return x >= x1 && x < x2 && y >= y1 && y < y2;
    }

    private static int clamp(int value, int minimum, int maximum) {
        return Math.max(minimum, Math.min(value, Math.max(minimum, maximum)));
    }

    /** The category windows for the settings file: "Name:x,y,folded;Name:...". */
    static String layout() {
        StringBuilder out = new StringBuilder();
        for (Map.Entry<String, int[]> entry : WINDOWS.entrySet()) {
            int[] spot = entry.getValue();
            if (!out.isEmpty()) {
                out.append(';');
            }
            out.append(entry.getKey()).append(':').append(spot[0]).append(',').append(spot[1]).append(',')
                    .append(spot[2]);
        }
        return out.toString();
    }

    static void setLayout(String text) {
        if (text == null || text.isBlank()) {
            return;
        }
        for (String part : text.split(";")) {
            int colon = part.lastIndexOf(':');
            if (colon <= 0) {
                continue;
            }
            String[] numbers = part.substring(colon + 1).split(",");
            if (numbers.length != 3) {
                continue;
            }
            try {
                WINDOWS.put(part.substring(0, colon), new int[] {Integer.parseInt(numbers[0].trim()),
                        Integer.parseInt(numbers[1].trim()), Integer.parseInt(numbers[2].trim()) == 1 ? 1 : 0});
            } catch (NumberFormatException ignored) {
                // a hand-edited line: that window just gets its default spot
            }
        }
    }

    static int panelX() {
        return windowX;
    }

    static int panelY() {
        return windowY;
    }

    static int tab() {
        return category;
    }

    static void setTab(int newTab) {
        category = Math.max(0, newTab);
    }

    static void setPosition(int x, int y) {
        windowX = x;
        windowY = y;
    }
}
