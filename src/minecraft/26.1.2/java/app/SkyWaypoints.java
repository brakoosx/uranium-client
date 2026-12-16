package app;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.player.LocalPlayer;
import org.joml.Matrix3x2fStack;

/**
 * Waypoints: for the "where do I even go" moments. Coordinates someone posts in chat
 * ("x: 12, y: 70, z: -30" or "12 70 -30") become a waypoint named after them, and "Mark
 * where I stand" saves your own spot on this island. The newest one gets an arrow around
 * your crosshair pointing at it, with its name and distance; walking onto a waypoint clears
 * it. Chat waypoints last 5 minutes; your marks stay on their island until you clear them.
 */
final class SkyWaypoints extends SkyBlock.Feature {
    private static final Pattern LABELLED = Pattern.compile(
            "(?i)x[:=]?\\s*(-?\\d{1,5})[,\\s]+y[:=]?\\s*(-?\\d{1,3})[,\\s]+z[:=]?\\s*(-?\\d{1,5})");
    private static final Pattern BARE = Pattern.compile("(?<![\\d.])(-?\\d{1,5})[,\\s]+(-?\\d{1,3})[,\\s]+(-?\\d{1,5})(?![\\d.])");
    private static final long CHAT_LIFE_MS = 5 * 60_000;
    private static final double REACHED = 3;
    private static final int RADIUS = 34;

    private record Point(String name, int x, int y, int z, String island, long madeMs, boolean mine) {}

    // Render thread only. Your marks outlive a lobby change; chat ones don't.
    private static final List<Point> MARKS = new ArrayList<>();
    private final List<Point> fromChat = new ArrayList<>();
    private static SkyWaypoints instance;

    SkyWaypoints() {
        super("waypoints", "Waypoints", "Coordinates from chat and your own marks, with an arrow pointing to them");
        instance = this;
    }

    private static String island() {
        String area = SkyBlock.value("Area:");
        return area.isEmpty() ? SkyBlock.value("Dungeon:") : area;
    }

    @Override
    List<Modules.Row> rows() {
        return List.of(
                new Modules.Action(() -> "Mark where I stand", () -> mark(Minecraft.getInstance())),
                new Modules.Action(() -> "Clear waypoints", () -> {
                    MARKS.clear();
                    fromChat.clear();
                }));
    }

    private static void mark(Minecraft minecraft) {
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        String island = island();
        MARKS.add(new Point("Mark " + (MARKS.size() + 1), player.getBlockX(), player.getBlockY(), player.getBlockZ(),
                island, SkyBlock.nowMs(), true));
        SkyBlock.banner(minecraft, "Marked " + player.getBlockX() + " " + player.getBlockY() + " "
                + player.getBlockZ(), 0x4ADE80);
    }

    @Override
    void onChat(Minecraft minecraft, String line, long now) {
        int colon = line.indexOf(':');
        if (colon < 0) {
            return; // only what players say (Name: message)
        }
        String sender = line.substring(0, colon).replaceAll("\\[[^]]*]", "").trim();
        int space = sender.lastIndexOf(' ');
        sender = space >= 0 ? sender.substring(space + 1) : sender;
        String message = line.substring(colon + 1);
        Matcher match = LABELLED.matcher(message);
        boolean trusted = line.startsWith("Party >") || line.startsWith("Guild >") || line.startsWith("Co-op >")
                || line.startsWith("From ");
        if (!match.find()) {
            if (!trusted) {
                return; // bare numbers only from party, guild, coop or messages: public chat is full of prices
            }
            match = BARE.matcher(message);
            if (!match.find()) {
                return;
            }
        }
        int x = Integer.parseInt(match.group(1));
        int y = Integer.parseInt(match.group(2));
        int z = Integer.parseInt(match.group(3));
        if (Math.abs(x) > 30_000 || Math.abs(z) > 30_000 || y < -64 || y > 320) {
            return;
        }
        fromChat.removeIf(point -> point.x() == x && point.y() == y && point.z() == z);
        fromChat.add(new Point(sender.isEmpty() ? "Chat" : sender, x, y, z, island(), now, false));
        while (fromChat.size() > 5) {
            fromChat.remove(0);
        }
    }

    @Override
    void tick(Minecraft minecraft, long now) {
        fromChat.removeIf(point -> now - point.madeMs() > CHAT_LIFE_MS);
        LocalPlayer player = minecraft.player;
        if (player == null) {
            return;
        }
        fromChat.removeIf(point -> distance(player, point) < REACHED);
        MARKS.removeIf(point -> point.island().equals(island()) && distance(player, point) < REACHED
                && now - point.madeMs() > 10_000);
    }

    private static double distance(LocalPlayer player, Point point) {
        return Math.sqrt(player.distanceToSqr(point.x() + 0.5, point.y(), point.z() + 0.5));
    }

    private List<Point> here() {
        List<Point> out = new ArrayList<>(fromChat);
        String island = island();
        for (Point point : MARKS) {
            if (point.island().equals(island)) {
                out.add(point);
            }
        }
        out.sort((a, b) -> Long.compare(b.madeMs(), a.madeMs()));
        return out;
    }

    @Override
    void lines(Minecraft minecraft, long now, List<String> out) {
        LocalPlayer player = minecraft.player;
        List<Point> points = here();
        if (player == null || points.isEmpty()) {
            return;
        }
        out.add("§aWaypoints");
        for (int i = 0; i < points.size() && i < 4; i++) {
            Point point = points.get(i);
            out.add((i == 0 ? "§f» " : "§7  ") + point.name() + " §7" + point.x() + " " + point.y() + " " + point.z()
                    + " §f" + Math.round(distance(player, point)) + "m");
        }
    }

    @Override
    void clear() {
        fromChat.clear();
    }

    /** The arrow around the crosshair toward the newest waypoint. From the SkyBlock panel. */
    static void drawArrow(GuiGraphicsExtractor graphics, Minecraft minecraft) {
        SkyWaypoints self = instance;
        LocalPlayer player = minecraft.player;
        if (self == null || !self.isEnabled() || player == null) {
            return;
        }
        List<Point> points = self.here();
        if (points.isEmpty()) {
            return;
        }
        Point target = points.get(0);
        double dx = target.x() + 0.5 - player.getX();
        double dz = target.z() + 0.5 - player.getZ();
        double targetYaw = Math.toDegrees(Math.atan2(-dx, dz));
        double relative = ((targetYaw - player.getYRot()) % 360 + 540) % 360 - 180;
        int centerX = minecraft.getWindow().getGuiScaledWidth() / 2;
        int centerY = minecraft.getWindow().getGuiScaledHeight() / 2;
        Matrix3x2fStack pose = graphics.pose();
        pose.pushMatrix();
        pose.translate(centerX, centerY);
        pose.rotate((float) Math.toRadians(relative));
        int tip = -RADIUS - 8;
        for (int row = 0; row < 8; row++) {
            graphics.fill(-row / 2 - 1, tip + row, row / 2 + 1, tip + row + 1, 0xFF4ADE80);
        }
        pose.popMatrix();
        double angle = Math.toRadians(relative);
        int labelX = centerX + (int) (Math.sin(angle) * (RADIUS + 18));
        int labelY = centerY - (int) (Math.cos(angle) * (RADIUS + 18)) - 4;
        double height = target.y() - player.getY();
        String label = target.name() + " " + Math.round(distance(player, target)) + "m"
                + (Math.abs(height) >= 4 ? (height > 0 ? " ↑" : " ↓") + Math.round(Math.abs(height)) : "");
        graphics.centeredText(minecraft.font, label, labelX, labelY, 0xFFFFFFFF);
    }
}
