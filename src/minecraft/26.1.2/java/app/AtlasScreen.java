package app;

import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.network.chat.Component;

/**
 * The World Atlas map: a dark map of this world with heat on it. Explored chunks are a faint
 * grey; travel heat goes from deep purple to yellow the longer you spent there; red spots are
 * where players came into view, bigger the more often. The lines through 0,0 are the axis
 * highways and the faint ones the diagonals. Drag to move, scroll to zoom, point at a chunk
 * for its numbers. Esc goes back to the menu.
 */
public final class AtlasScreen extends Screen {
    private static final int SIDEBAR = 158;
    private static final int BG = 0xF4060608;
    private static final int PANEL = 0xF00C0C0E;
    private static final int EDGE = 0x1CFFFFFF;
    private static final int TEXT = 0xFFEDEDF0;
    private static final int TEXT_OFF = 0xFF8E8E98;
    private static final int TEXT_DIM = 0xFF5A5A64;
    private static final int ACCENT = 0xFF913DE2;
    private static final int[] RAMP = {0xFF2A0C4A, 0xFF913DE2, 0xFFFF7A3D, 0xFFFFF1A0};
    private static boolean showExplored = true;
    private static boolean showTravel = true;
    private static boolean showPlayers = true;
    private static boolean showFinds = true;
    private static boolean showTrails = true;
    private static boolean showGrid;
    // Read once when the map opens: Base Finder spots, Chunk Trails, hunt grid coverage.
    private final java.util.List<int[]> finds;
    private final java.util.Set<Long>[] trails;
    private final Map<Long, Integer> grid = new java.util.HashMap<>();
    private double centerX;
    private double centerZ;
    private double scale = 3;
    private boolean dragging;
    private double lastX;
    private double lastY;
    private final long openedNs = System.nanoTime();
    private int[][] buttons = new int[0][];

    public AtlasScreen() {
        super(Component.literal("World Atlas"));
        Minecraft game = Minecraft.getInstance();
        finds = BaseFinder.spots(game);
        trails = ChunkTrails.forAtlas(game);
        // Hunt grid: 16 by 16 chunk squares, filled by how much of each you've loaded.
        for (long chunk : WorldAtlas.EXPLORED) {
            grid.merge(HuntFiles.chunkKey(Math.floorDiv(WorldAtlas.chunkX(chunk), 16),
                    Math.floorDiv(WorldAtlas.chunkZ(chunk), 16)), 1, Integer::sum);
        }
        LocalPlayer player = game.player;
        if (player != null) {
            centerX = player.getX() / 16;
            centerZ = player.getZ() / 16;
        }
    }

    @Override
    public boolean isPauseScreen() {
        return false;
    }

    private int mapRight() {
        return width - SIDEBAR;
    }

    private double screenX(double chunkX) {
        return mapRight() / 2.0 + (chunkX - centerX) * scale;
    }

    private double screenY(double chunkZ) {
        return height / 2.0 + (chunkZ - centerZ) * scale;
    }

    @Override
    public void extractRenderState(GuiGraphicsExtractor graphics, int mouseX, int mouseY, float partialTick) {
        Minecraft minecraft = Minecraft.getInstance();
        long now = System.nanoTime();
        int right = mapRight();
        graphics.fill(0, 0, width, height, BG);
        graphics.enableScissor(0, 0, right, height);
        drawGrid(graphics, right);
        if (showExplored) {
            drawExplored(graphics, right);
        }
        long hottest = 0;
        int maxSeconds = 1;
        for (Map.Entry<Long, WorldAtlas.Cell> entry : WorldAtlas.CELLS.entrySet()) {
            if (entry.getValue().seconds > maxSeconds) {
                maxSeconds = entry.getValue().seconds;
                hottest = entry.getKey();
            }
        }
        if (showTravel) {
            drawTravel(graphics, right, maxSeconds);
        }
        if (showGrid) {
            drawGridCoverage(graphics, right);
        }
        if (showTrails) {
            drawTrails(graphics, right);
        }
        if (showPlayers) {
            drawPlayers(graphics, right, now);
        }
        if (showFinds) {
            drawFinds(graphics, right, now);
        }
        drawMarkers(graphics, minecraft, now);
        // A slow scan line sweeping down the map, like an old radar screen.
        double sweep = ((now - openedNs) / 1e9 % 6) / 6;
        int sy = (int) (sweep * height);
        for (int i = 0; i < 24; i++) {
            graphics.fill(0, sy - i, right, sy - i + 1, ((int) (0x14 * (1 - i / 24.0)) << 24) | 0x913DE2);
        }
        graphics.disableScissor();
        drawHover(graphics, mouseX, mouseY, right);
        drawButtons(graphics, mouseX, mouseY);
        drawSidebar(graphics, minecraft, right, maxSeconds, hottest, now);
        super.extractRenderState(graphics, mouseX, mouseY, partialTick);
    }

    private void drawGrid(GuiGraphicsExtractor graphics, int right) {
        // Every 32 chunks (512 blocks) a faint line; 0 gets the accent (the axis highways).
        int step = scale < 1 ? 128 : 32;
        double minX = centerX - right / 2.0 / scale;
        double maxX = centerX + right / 2.0 / scale;
        double minZ = centerZ - height / 2.0 / scale;
        double maxZ = centerZ + height / 2.0 / scale;
        for (long cx = (long) Math.floor(minX / step) * step; cx <= maxX; cx += step) {
            int x = (int) screenX(cx);
            graphics.fill(x, 0, x + 1, height, cx == 0 ? 0x60913DE2 : 0x0CFFFFFF);
        }
        for (long cz = (long) Math.floor(minZ / step) * step; cz <= maxZ; cz += step) {
            int y = (int) screenY(cz);
            graphics.fill(0, y, right, y + 1, cz == 0 ? 0x60913DE2 : 0x0CFFFFFF);
        }
        // The diagonal highways, as dots.
        for (int x = 0; x < right; x += 3) {
            double chunkX = centerX + (x - right / 2.0) / scale;
            int y1 = (int) screenY(chunkX);
            int y2 = (int) screenY(-chunkX);
            if (y1 >= 0 && y1 < height) {
                graphics.fill(x, y1, x + 1, y1 + 1, 0x30913DE2);
            }
            if (y2 >= 0 && y2 < height) {
                graphics.fill(x, y2, x + 1, y2 + 1, 0x30913DE2);
            }
        }
    }

    private void drawExplored(GuiGraphicsExtractor graphics, int right) {
        Set<Long> drawn = scale < 1.5 ? new HashSet<>() : null;
        int size = Math.max(1, (int) Math.ceil(scale));
        for (long chunk : WorldAtlas.EXPLORED) {
            int x = (int) Math.floor(screenX(WorldAtlas.chunkX(chunk)));
            int y = (int) Math.floor(screenY(WorldAtlas.chunkZ(chunk)));
            if (x + size < 0 || x > right || y + size < 0 || y > height) {
                continue;
            }
            if (drawn != null && !drawn.add(((long) x << 32) | (y & 0xFFFFFFFFL))) {
                continue;
            }
            graphics.fill(x, y, x + size, y + size, 0x1EFFFFFF);
        }
    }

    private void drawTrails(GuiGraphicsExtractor graphics, int right) {
        int size = Math.max(1, (int) Math.ceil(scale));
        for (int layer = 1; layer >= 0; layer--) {
            int color = layer == 0 ? 0xB03DFF6E : 0x90FFC93D; // trails green, old version gold
            for (long chunk : trails[layer]) {
                int x = (int) Math.floor(screenX(HuntFiles.chunkX(chunk)));
                int y = (int) Math.floor(screenY(HuntFiles.chunkZ(chunk)));
                if (x + size >= 0 && x <= right && y + size >= 0 && y <= height) {
                    graphics.fill(x, y, x + size, y + size, color);
                }
            }
        }
    }

    private void drawGridCoverage(GuiGraphicsExtractor graphics, int right) {
        for (Map.Entry<Long, Integer> cell : grid.entrySet()) {
            double cx = HuntFiles.chunkX(cell.getKey()) * 16.0;
            double cz = HuntFiles.chunkZ(cell.getKey()) * 16.0;
            int x1 = (int) Math.floor(screenX(cx));
            int y1 = (int) Math.floor(screenY(cz));
            int x2 = (int) Math.floor(screenX(cx + 16));
            int y2 = (int) Math.floor(screenY(cz + 16));
            if (x2 < 0 || x1 > right || y2 < 0 || y1 > height) {
                continue;
            }
            double covered = Math.min(1, cell.getValue() / 256.0);
            graphics.fill(x1, y1, x2, y2, ((int) (0x10 + covered * 0x50) << 24) | 0x3D8BFF);
            outline(graphics, x1, y1, x2, y2, covered >= 0.9 ? 0x903DFF6E : 0x403D8BFF);
        }
    }

    private void drawFinds(GuiGraphicsExtractor graphics, int right, long now) {
        double pulse = 0.5 + 0.5 * Math.sin(now / 3e8);
        for (int[] find : finds) {
            int x = (int) screenX(find[0] / 16.0);
            int y = (int) screenY(find[1] / 16.0);
            if (x < -6 || x > right + 6 || y < -6 || y > height + 6) {
                continue;
            }
            int r = find[3] == 1 ? 4 : 2;
            int color = find[3] == 1 ? 0xFFFF3DDB : find[2] >= 80 ? 0xFFFF7A3D : 0xFFC77DFF;
            graphics.fill(x - r, y - r, x + r + 1, y + r + 1, color);
            if (find[3] == 1) {
                int ring = r + 2 + (int) (pulse * 3);
                outline(graphics, x - ring, y - ring, x + ring + 1, y + ring + 1, 0x90FF3DDB);
            }
        }
    }

    private void drawTravel(GuiGraphicsExtractor graphics, int right, int maxSeconds) {
        int size = Math.max(1, (int) Math.ceil(scale));
        double top = Math.log1p(maxSeconds);
        for (Map.Entry<Long, WorldAtlas.Cell> entry : WorldAtlas.CELLS.entrySet()) {
            int seconds = entry.getValue().seconds;
            if (seconds <= 0) {
                continue;
            }
            int x = (int) Math.floor(screenX(WorldAtlas.chunkX(entry.getKey())));
            int y = (int) Math.floor(screenY(WorldAtlas.chunkZ(entry.getKey())));
            if (x + size < 0 || x > right || y + size < 0 || y > height) {
                continue;
            }
            int color = ramp(Math.log1p(seconds) / top);
            graphics.fill(x, y, x + size, y + size, (0xD0 << 24) | (color & 0xFFFFFF));
        }
    }

    private void drawPlayers(GuiGraphicsExtractor graphics, int right, long now) {
        float pulse = (float) (0.6 + 0.4 * Math.sin(now / 3e8));
        for (Map.Entry<Long, WorldAtlas.Cell> entry : WorldAtlas.CELLS.entrySet()) {
            int count = entry.getValue().sightings;
            if (count <= 0) {
                continue;
            }
            int x = (int) screenX(WorldAtlas.chunkX(entry.getKey()) + 0.5);
            int y = (int) screenY(WorldAtlas.chunkZ(entry.getKey()) + 0.5);
            if (x < -20 || x > right + 20 || y < -20 || y > height + 20) {
                continue;
            }
            int glow = (int) Math.min(14, 3 + Math.sqrt(count) * 2 + scale * 0.5);
            graphics.fill(x - glow, y - glow, x + glow, y + glow, ((int) (0x22 * pulse) << 24) | 0xFF3355);
            int core = Math.max(1, glow / 3);
            graphics.fill(x - core, y - core, x + core + 1, y + core + 1, 0xFFFF4466);
        }
    }

    private void drawMarkers(GuiGraphicsExtractor graphics, Minecraft minecraft, long now) {
        int sx = (int) screenX(0);
        int sy = (int) screenY(0);
        graphics.fill(sx - 3, sy, sx + 4, sy + 1, TEXT);
        graphics.fill(sx, sy - 3, sx + 1, sy + 4, TEXT);
        graphics.text(font, "0,0", sx + 4, sy + 3, TEXT_DIM, false);
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        int px = (int) screenX(player.getX() / 16);
        int py = (int) screenY(player.getZ() / 16);
        double yaw = Math.toRadians(player.getYRot());
        int ring = (int) (4 + 3 * ((now / 1e9) % 1.2) / 1.2);
        int alpha = (int) (0x90 * (1 - ((now / 1e9) % 1.2) / 1.2));
        outline(graphics, px - ring, py - ring, px + ring + 1, py + ring + 1, (alpha << 24) | 0xFFFFFF);
        graphics.fill(px - 1, py - 1, px + 2, py + 2, 0xFFFFFFFF);
        for (int i = 2; i < 9; i++) {
            int lx = px + (int) Math.round(-Math.sin(yaw) * i);
            int ly = py + (int) Math.round(Math.cos(yaw) * i);
            graphics.fill(lx, ly, lx + 1, ly + 1, 0xFFFFFFFF);
        }
    }

    private void drawHover(GuiGraphicsExtractor graphics, int mouseX, int mouseY, int right) {
        if (mouseX >= right || dragging) {
            return;
        }
        int cx = (int) Math.floor(centerX + (mouseX - right / 2.0) / scale);
        int cz = (int) Math.floor(centerZ + (mouseY - height / 2.0) / scale);
        long key = WorldAtlas.chunkKey(cx, cz);
        WorldAtlas.Cell cell = WorldAtlas.CELLS.get(key);
        boolean explored = WorldAtlas.EXPLORED.contains(key);
        StringBuilder lines = new StringBuilder();
        lines.append("Chunk ").append(cx).append(", ").append(cz).append("  (").append(cx * 16).append(", ")
                .append(cz * 16).append(")");
        if (cell != null && cell.seconds > 0) {
            lines.append("\n§7You spent §f").append(SkyBlock.clock(cell.seconds * 1000L)).append(" §7here");
        }
        if (cell != null && cell.sightings > 0) {
            lines.append("\n§c").append(cell.sightings).append(" sighting").append(cell.sightings == 1 ? "" : "s")
                    .append(": §f").append(String.join(", ", cell.names));
        }
        if (cell == null && !explored) {
            lines.append("\n§8Never loaded");
        }
        String[] split = lines.toString().split("\n");
        int w = 0;
        for (String line : split) {
            w = Math.max(w, font.width(line));
        }
        int x = Math.min(mouseX + 10, right - w - 10);
        int y = Math.min(mouseY + 10, height - split.length * 10 - 8);
        graphics.fill(x - 1, y - 1, x + w + 9, y + split.length * 10 + 5, EDGE);
        graphics.fill(x, y, x + w + 8, y + split.length * 10 + 4, PANEL);
        graphics.fill(x, y, x + 1, y + split.length * 10 + 4, ACCENT);
        for (int i = 0; i < split.length; i++) {
            graphics.text(font, split[i], x + 5, y + 3 + i * 10, TEXT, false);
        }
        int bx = (int) Math.floor(screenX(cx));
        int by = (int) Math.floor(screenY(cz));
        int size = Math.max(2, (int) Math.ceil(scale));
        outline(graphics, bx - 1, by - 1, bx + size + 1, by + size + 1, 0xC0FFFFFF);
    }

    private void drawButtons(GuiGraphicsExtractor graphics, int mouseX, int mouseY) {
        String[] labels = {"Explored", "Travel", "Players", "Finds", "Trails", "Hunt grid", "Center on me"};
        boolean[] on = {showExplored, showTravel, showPlayers, showFinds, showTrails, showGrid, false};
        buttons = new int[labels.length][];
        int x = 6;
        for (int i = 0; i < labels.length; i++) {
            int w = font.width(labels[i]) + 12;
            boolean over = mouseX >= x && mouseX < x + w && mouseY >= 6 && mouseY < 20;
            graphics.fill(x, 6, x + w, 20, over ? 0xF0202026 : PANEL);
            if (on[i]) {
                graphics.fill(x, 19, x + w, 20, ACCENT);
            }
            graphics.text(font, labels[i], x + 6, 9, on[i] || over ? TEXT : TEXT_OFF, false);
            buttons[i] = new int[] {x, 6, x + w, 20};
            x += w + 4;
        }
    }

    private void drawSidebar(GuiGraphicsExtractor graphics, Minecraft minecraft, int right, int maxSeconds,
            long hottest, long now) {
        graphics.fill(right, 0, width, height, PANEL);
        graphics.fill(right, 0, right + 1, height, EDGE);
        int x = right + 8;
        int y = 8;
        graphics.text(font, "World Atlas", x, y, TEXT, false);
        graphics.fill(x, y + 11, x + 50, y + 12, ACCENT);
        y += 18;
        String where = WorldAtlas.key().isEmpty() ? "turn it on to record" : Settings.currentServer(minecraft);
        graphics.text(font, font.plainSubstrByWidth(where, SIDEBAR - 16), x, y, TEXT_OFF, false);
        y += 10;
        graphics.text(font, WorldAtlas.dimension(), x, y, TEXT_DIM, false);
        y += 16;
        long totalSeconds = 0;
        for (WorldAtlas.Cell cell : WorldAtlas.CELLS.values()) {
            totalSeconds += cell.seconds;
        }
        int explored = WorldAtlas.EXPLORED.size();
        y = stat(graphics, x, y, "Explored", explored + " chunks");
        y = stat(graphics, x, y, "Area", String.format(java.util.Locale.ROOT, "%.2f km²", explored * 256 / 1e6));
        y = stat(graphics, x, y, "Recorded", SkyBlock.clock(totalSeconds * 1000));
        if (hottest != 0 || WorldAtlas.CELLS.containsKey(0L)) {
            y = stat(graphics, x, y, "Hottest", WorldAtlas.chunkX(hottest) * 16 + ", " + WorldAtlas.chunkZ(hottest) * 16);
        }
        y = stat(graphics, x, y, "Players seen", String.valueOf(WorldAtlas.playersSeenHere()));
        // The heat key.
        y += 4;
        for (int i = 0; i < SIDEBAR - 16; i++) {
            graphics.fill(x + i, y, x + i + 1, y + 4, ramp(i / (double) (SIDEBAR - 17)));
        }
        graphics.text(font, "brief", x, y + 6, TEXT_DIM, false);
        graphics.text(font, SkyBlock.clock(maxSeconds * 1000L), x + SIDEBAR - 16 - font.width(SkyBlock.clock(maxSeconds * 1000L)),
                y + 6, TEXT_DIM, false);
        y += 22;
        List<Map.Entry<String, Integer>> top = WorldAtlas.topPlayers(5);
        if (!top.isEmpty()) {
            graphics.text(font, "Seen most", x, y, TEXT_OFF, false);
            y += 11;
            for (Map.Entry<String, Integer> entry : top) {
                graphics.text(font, font.plainSubstrByWidth(entry.getKey(), SIDEBAR - 40), x, y, TEXT, false);
                String count = entry.getValue() + "x";
                graphics.text(font, count, x + SIDEBAR - 16 - font.width(count), y, 0xFFFF4466, false);
                y += 10;
            }
            y += 6;
        }
        if (!WorldAtlas.RECENT.isEmpty()) {
            graphics.text(font, "Recent sightings", x, y, TEXT_OFF, false);
            y += 11;
            long nowMs = System.currentTimeMillis();
            for (WorldAtlas.Sighting s : WorldAtlas.RECENT) {
                if (y > height - 14) {
                    break;
                }
                graphics.text(font, font.plainSubstrByWidth(s.name(), 70), x, y, TEXT, false);
                String ago = ago(nowMs - s.atMs());
                graphics.text(font, ago, x + SIDEBAR - 16 - font.width(ago), y, TEXT_DIM, false);
                y += 9;
                graphics.text(font, s.x() + ", " + s.z(), x + 4, y, TEXT_DIM, false);
                y += 11;
            }
        }
        graphics.text(font, "drag · scroll · esc", x, height - 12, TEXT_DIM, false);
    }

    private int stat(GuiGraphicsExtractor graphics, int x, int y, String label, String value) {
        graphics.text(font, label, x, y, TEXT_DIM, false);
        graphics.text(font, value, x + SIDEBAR - 16 - font.width(value), y, TEXT, false);
        return y + 11;
    }

    private static String ago(long ms) {
        long minutes = ms / 60_000;
        if (minutes < 1) {
            return "now";
        }
        if (minutes < 60) {
            return minutes + "m ago";
        }
        if (minutes < 48 * 60) {
            return minutes / 60 + "h ago";
        }
        return minutes / 1440 + "d ago";
    }

    /** 0 to 1 along deep purple, purple, orange and pale yellow. */
    private static int ramp(double t) {
        t = Math.max(0, Math.min(1, t)) * (RAMP.length - 1);
        int i = Math.min(RAMP.length - 2, (int) t);
        double f = t - i;
        int a = RAMP[i];
        int b = RAMP[i + 1];
        int r = (int) (((a >> 16) & 0xFF) + (((b >> 16) & 0xFF) - ((a >> 16) & 0xFF)) * f);
        int g = (int) (((a >> 8) & 0xFF) + (((b >> 8) & 0xFF) - ((a >> 8) & 0xFF)) * f);
        int bl = (int) ((a & 0xFF) + ((b & 0xFF) - (a & 0xFF)) * f);
        return 0xFF000000 | r << 16 | g << 8 | bl;
    }

    private static void outline(GuiGraphicsExtractor graphics, int x1, int y1, int x2, int y2, int color) {
        graphics.fill(x1, y1, x2, y1 + 1, color);
        graphics.fill(x1, y2 - 1, x2, y2, color);
        graphics.fill(x1, y1, x1 + 1, y2, color);
        graphics.fill(x2 - 1, y1, x2, y2, color);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        for (int i = 0; i < buttons.length; i++) {
            int[] b = buttons[i];
            if (b != null && event.x() >= b[0] && event.x() < b[2] && event.y() >= b[1] && event.y() < b[3]) {
                switch (i) {
                    case 0 -> showExplored = !showExplored;
                    case 1 -> showTravel = !showTravel;
                    case 2 -> showPlayers = !showPlayers;
                    case 3 -> showFinds = !showFinds;
                    case 4 -> showTrails = !showTrails;
                    case 5 -> showGrid = !showGrid;
                    default -> {
                        LocalPlayer player = Minecraft.getInstance().player;
                        if (player != null) {
                            centerX = player.getX() / 16;
                            centerZ = player.getZ() / 16;
                        }
                    }
                }
                return true;
            }
        }
        if (event.x() < mapRight() && event.button() == 0) {
            dragging = true;
            lastX = event.x();
            lastY = event.y();
            return true;
        }
        return super.mouseClicked(event, doubleClick);
    }

    @Override
    public boolean mouseDragged(MouseButtonEvent event, double deltaX, double deltaY) {
        if (dragging) {
            centerX -= (event.x() - lastX) / scale;
            centerZ -= (event.y() - lastY) / scale;
            lastX = event.x();
            lastY = event.y();
            return true;
        }
        return super.mouseDragged(event, deltaX, deltaY);
    }

    @Override
    public boolean mouseReleased(MouseButtonEvent event) {
        dragging = false;
        return super.mouseReleased(event);
    }

    @Override
    public boolean mouseScrolled(double mouseX, double mouseY, double scrollX, double scrollY) {
        if (mouseX >= mapRight()) {
            return true;
        }
        // Zoom around the mouse, so the spot under it stays put.
        double beforeX = centerX + (mouseX - mapRight() / 2.0) / scale;
        double beforeZ = centerZ + (mouseY - height / 2.0) / scale;
        scale = Math.max(0.25, Math.min(24, scale * (scrollY > 0 ? 1.25 : 0.8)));
        centerX = beforeX - (mouseX - mapRight() / 2.0) / scale;
        centerZ = beforeZ - (mouseY - height / 2.0) / scale;
        return true;
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (event.key() == 256) {
            onClose();
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public void onClose() {
        Mc.setScreen(Minecraft.getInstance(), new ClickGuiScreen());
    }
}
