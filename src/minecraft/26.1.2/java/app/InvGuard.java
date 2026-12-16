package app;

/**
 * One at a time in your inventory: Cart Replenish, Pot Refill, Auto Buff, Auto Armor and
 * Inventory crossbow all open your inventory and move things in it. None of them starts
 * while another is at it, while a cart (High Tier or Low Tier) is going down, while a
 * crossbow is being loaded or switched, or for a short moment after one of them finished,
 * so they never fight over your inventory or your hotbar.
 */
final class InvGuard {
    private static final long SETTLE_MS = 400;
    // Render thread only.
    private static boolean wasBusy;
    private static long freeSinceMs;

    // Quiet restocks: the automatic restocks (Cart Replenish, Pot Refill, Auto Armor,
    // Inventory crossbow) only open your inventory once you've stopped playing for Wait:
    // no walking, jumping, turning, clicking or right-clicking.
    static final Num WAIT = Num.ms(1500, 1500, 5000);
    private static long lastInputMs;
    private static float lastYaw;
    private static float lastPitch;

    private InvGuard() {}

    /** Called every frame by the HUD: notes when you last did anything. */
    static void track(net.minecraft.client.Minecraft minecraft) {
        var player = minecraft.player;
        if (player == null || Mc.screen(minecraft) != null) {
            return;
        }
        var o = minecraft.options;
        boolean pressing = false;
        for (net.minecraft.client.KeyMapping key : new net.minecraft.client.KeyMapping[] {o.keyUp, o.keyDown,
            o.keyLeft, o.keyRight, o.keyJump, o.keyAttack, o.keyUse, o.keyShift}) {
            pressing |= WTap.physicallyDown(minecraft, key);
        }
        boolean turned = Math.abs(player.getYRot() - lastYaw) > 0.5F || Math.abs(player.getXRot() - lastPitch) > 0.5F;
        lastYaw = player.getYRot();
        lastPitch = player.getXRot();
        if (pressing || turned || player.hurtTime > 0) {
            lastInputMs = System.nanoTime() / 1_000_000;
        }
    }

    /** The modules that can wait until you're still, each with its own setting (off by default). */
    static final String[] QUIET_MODULES = {"potRefill", "autoArmor", "cartRefill", "invCrossbow"};
    private static final java.util.Map<String, Boolean> QUIET = new java.util.concurrent.ConcurrentHashMap<>();

    /** blocked(), and if this module waits until you're still: you've been playing in the last Wait. */
    static boolean restockBlocked(String module) {
        return blocked() || isQuiet(module) && System.nanoTime() / 1_000_000 - lastInputMs < WAIT.low();
    }

    static boolean isQuiet(String module) {
        return QUIET.getOrDefault(module, false);
    }

    static void setQuiet(String module, boolean on) {
        QUIET.put(module, on);
    }

    static void toggleQuiet(String module) {
        setQuiet(module, !isQuiet(module));
    }

    /** A menu switch for one module's "Only when I'm still". */
    static Modules.Toggle quietToggle(String label, String module) {
        return new Modules.Toggle(label, () -> isQuiet(module), () -> toggleQuiet(module));
    }

    private static boolean anyMoving() {
        return CartRefill.isBusy() || PotRefill.isBusy() || PotChain.isFetching() || AutoArmor.isBusy()
                || InvCrossbow.isBusy();
    }

    /**
     * True if the caller (one of the modules above, not busy itself) must wait. Also counts
     * Crossbow Cart, Bow Cart and the crossbow reload, which use your hotbar.
     */
    static boolean blocked() {
        long now = System.nanoTime() / 1_000_000;
        boolean busy = anyMoving();
        if (wasBusy && !busy) {
            freeSinceMs = now;
        }
        wasBusy = busy;
        return busy || now - freeSinceMs < SETTLE_MS || CrossbowCart.isBusy() || BowCart.isBusy()
                || CrossbowReload.isBusy();
    }
}
