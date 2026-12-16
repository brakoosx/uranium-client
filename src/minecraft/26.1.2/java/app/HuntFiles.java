package app;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.List;
import net.minecraft.client.Minecraft;

/**
 * What the hunting modules share: which world you're in (server + dimension), where their
 * files go, saving them safely in the background, and which chunks are your own.
 */
final class HuntFiles {
    // A chunk you've spent this long in (from World Atlas) is yours: your base, your tunnels.
    private static final int OWN_SECONDS = 180;

    private HuntFiles() {}

    /** "server|dimension", or "" with no world. */
    static String key(Minecraft minecraft) {
        if (minecraft.level == null || minecraft.player == null) {
            return "";
        }
        return Settings.currentServer(minecraft) + "|" + minecraft.level.dimension().identifier().getPath();
    }

    /** The dimension part of a key: "overworld", "the_nether", "the_end"... */
    static String dimension(String key) {
        int bar = key.lastIndexOf('|');
        return bar < 0 ? "" : key.substring(bar + 1);
    }

    static String server(String key) {
        int bar = key.lastIndexOf('|');
        return bar < 0 ? key : key.substring(0, bar);
    }

    static Path file(Minecraft minecraft, String folder, String name) {
        String safe = name.replaceAll("[^A-Za-z0-9._-]", "_");
        return minecraft.gameDirectory.toPath().resolve("config").resolve(folder).resolve(safe + ".txt");
    }

    /**
     * Writes the text beside the old file and swaps it in, so a crash mid-write keeps the old
     * one. In the background unless {@code now} (on unload, so nothing is lost).
     */
    static void write(Path path, String text, boolean now) {
        Runnable write = () -> {
            synchronized (HuntFiles.class) {
                try {
                    Files.createDirectories(path.getParent());
                    Path temp = path.resolveSibling(path.getFileName() + ".tmp");
                    Files.writeString(temp, text);
                    Files.move(temp, path, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
                } catch (IOException | RuntimeException failure) {
                    UraniumLog.log("couldn't save " + path.getFileName() + " (" + failure.getMessage() + ")");
                }
            }
        };
        if (now) {
            write.run();
        } else {
            java.util.concurrent.CompletableFuture.runAsync(write);
        }
    }

    /** The file's lines, or none; waits for a background save of it to finish. */
    static List<String> read(Path path) {
        synchronized (HuntFiles.class) {
            try {
                return Files.exists(path) ? Files.readAllLines(path) : List.of();
            } catch (IOException | RuntimeException failure) {
                UraniumLog.log("couldn't read " + path.getFileName() + " (" + failure.getMessage() + ")");
                return List.of();
            }
        }
    }

    /** A chunk you've spent minutes in (your base, your own tunnels); false with Atlas off. */
    static boolean ownChunk(Minecraft minecraft, int chunkX, int chunkZ) {
        if (!WorldAtlas.isEnabled() || !key(minecraft).equals(WorldAtlas.key())) {
            return false;
        }
        WorldAtlas.Cell cell = WorldAtlas.CELLS.get(WorldAtlas.chunkKey(chunkX, chunkZ));
        return cell != null && cell.seconds >= OWN_SECONDS;
    }

    /** Moving or turning you for you gets you banned on Hypixel: those parts stay off there. */
    static boolean onHypixel(Minecraft minecraft) {
        return Settings.currentServer(minecraft).toLowerCase(java.util.Locale.ROOT).contains("hypixel");
    }

    static long chunkKey(int x, int z) {
        return ((long) x << 32) | (z & 0xFFFFFFFFL);
    }

    static int chunkX(long key) {
        return (int) (key >> 32);
    }

    static int chunkZ(long key) {
        return (int) key;
    }

    /** Puts a line in your chat, only on your screen. */
    static void tell(Minecraft minecraft, String text) {
        if (minecraft.gui != null) {
            minecraft.gui.getChat().addClientSystemMessage(net.minecraft.network.chat.Component.literal("§5[Uranium]§r " + text));
        }
    }

    static void ping(Minecraft minecraft, float pitch) {
        minecraft.getSoundManager().play(net.minecraft.client.resources.sounds.SimpleSoundInstance.forUI(
                net.minecraft.sounds.SoundEvents.NOTE_BLOCK_PLING.value(), pitch, 0.7F));
    }
}
