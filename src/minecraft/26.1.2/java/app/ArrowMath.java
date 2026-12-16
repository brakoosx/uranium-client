package app;

/**
 * Where to point a bow so the arrow meets a spot that may be moving. No game code in here, so
 * it can be tested on its own.
 *
 * Each tick the game moves the arrow by its speed, slows it to 0.99, then pulls it down by
 * gravity. So after n ticks it is at: start + A(n) * launch + G(n), with A and G fixed
 * numbers. For every n that gives the one launch that would be on the spot at that moment;
 * the shot exists where that launch is exactly as fast as the bow shoots.
 */
final class ArrowMath {
    static final double DRAG = 0.99;
    static final double GRAVITY = 0.05;
    static final int MAX_TICKS = 120;

    /** Where the target is this many ticks after the shot: {x, y, z}. */
    interface Spot {
        double[] at(double ticks);
    }

    /** The view to shoot with (degrees, the game's way round) and the ticks to get there. */
    record Shot(double yaw, double pitch, double ticks) {}

    private ArrowMath() {}

    /**
     * The flat shot at the spot, or the lobbed one ({@code high}); null if it can't be reached.
     * carry is movement the game adds to the arrow on top of the bow's (a vehicle's).
     */
    static Shot solve(double[] from, Spot target, double speed, double gravity, double[] carry, boolean high) {
        if (speed < 0.05) {
            return null;
        }
        boolean was = false;
        for (int n = 1; n <= MAX_TICKS; n++) {
            boolean reaches = speedNeeded(from, target, gravity, carry, n) <= speed;
            if (reaches != was && reaches != high) {
                // The change is somewhere in this tick: halve in on it.
                double low = n - 1;
                double top = n;
                for (int i = 0; i < 30; i++) {
                    double middle = (low + top) / 2;
                    if (speedNeeded(from, target, gravity, carry, middle) <= speed == reaches) {
                        top = middle;
                    } else {
                        low = middle;
                    }
                }
                return shot(from, target, gravity, carry, Math.max(top, 1e-6));
            }
            was = reaches;
        }
        return null;
    }

    /** How fast the bow would have to shoot for the arrow to be on the spot at this time. */
    private static double speedNeeded(double[] from, Spot target, double gravity, double[] carry, double ticks) {
        double[] launch = launch(from, target, gravity, carry, Math.max(ticks, 1e-6));
        return Math.sqrt(launch[0] * launch[0] + launch[1] * launch[1] + launch[2] * launch[2]);
    }

    private static double[] launch(double[] from, Spot target, double gravity, double[] carry, double ticks) {
        double[] sums = sums(ticks, gravity);
        double[] to = target.at(ticks);
        return new double[] {
                (to[0] - from[0]) / sums[0] - carry[0],
                (to[1] - from[1] - sums[1]) / sums[0] - carry[1],
                (to[2] - from[2]) / sums[0] - carry[2]};
    }

    private static Shot shot(double[] from, Spot target, double gravity, double[] carry, double ticks) {
        double[] d = launch(from, target, gravity, carry, ticks);
        double yaw = Math.toDegrees(Math.atan2(-d[0], d[2]));
        double pitch = -Math.toDegrees(Math.atan2(d[1], Math.sqrt(d[0] * d[0] + d[2] * d[2])));
        return new Shot(yaw, pitch, ticks);
    }

    /** {A, G} at this time; part way through a tick the arrow is on a straight line. */
    private static double[] sums(double ticks, double gravity) {
        int whole = (int) ticks;
        double a = 0;
        double g = 0;
        double step = 1;
        double fall = 0;
        for (int i = 0; i < whole; i++) {
            a += step;
            g += fall;
            step *= DRAG;
            fall = fall * DRAG - gravity;
        }
        double part = ticks - whole;
        return new double[] {a + step * part, g + fall * part};
    }

    /** The way this view points, as the game works it out. */
    static double[] direction(double yaw, double pitch) {
        double y = Math.toRadians(yaw);
        double p = Math.toRadians(pitch);
        return new double[] {-Math.sin(y) * Math.cos(p), -Math.sin(p), Math.cos(y) * Math.cos(p)};
    }

    /**
     * How far off your aim may be for Auto Bow to fix it, in degrees. Sensitivity 0: any
     * direction at all. 50: about 32. 100: only a near miss, half a block past their body.
     */
    static double reach(int sensitivity, double distance) {
        double share = 1 - Math.max(0, Math.min(100, sensitivity)) / 100.0;
        double nearMiss = Math.toDegrees(Math.atan2(0.8, Math.max(1, distance)));
        return Math.max(nearMiss, 180 * Math.pow(share, 2.5));
    }

    /** How hard a bow drawn this many ticks shoots, 0 to 1. */
    static double power(int ticks) {
        double t = ticks / 20.0;
        return Math.min(1, (t * t + t * 2) / 3);
    }
}
