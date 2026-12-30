package com.whitemode.client;

import com.whitemode.server.Reaper;
import net.minecraft.client.Minecraft;
import net.minecraft.world.phys.Vec3;

/**
 * Soft lock: the view never moves, but when the boss is near the middle of the screen the red dot
 * leaves the middle, settles on her, and attacks go where the dot is.
 */
final class BossLock {
    /** shares of the screen height: how near the middle she must be to be caught, and how far before she is let go */
    private static final double CATCH = .25, RELEASE = .33;
    private static Reaper target;
    private static long seen;
    private static double x, y;

    /** The point the dot is on, or null when nothing is locked. */
    static Vec3 point() {
        if (target == null || !target.isAlive() || System.currentTimeMillis() - seen > 250) return null;
        return target.position().add(0, target.getBbHeight() * .55, 0);
    }

    /** Once per drawn frame. Returns the dot's offset from the middle of the screen. */
    static int[] frame(Minecraft mc, int width, int height) {
        long now = System.currentTimeMillis();
        double dt = Math.min(.1, (now - seen) / 1000.0);
        seen = now;
        Reaper best = null;
        float[] spot = null;
        double closest = Double.MAX_VALUE;
        if (mc.screen == null) for (var e : mc.level.entitiesForRendering()) {
            if (!(e instanceof Reaper her) || !her.isAlive()) continue;
            float[] s = WorldEffects.project(her.position().add(0, her.getBbHeight() * .55, 0), width, height);
            if (s == null) continue;
            double off = Math.hypot(s[0] - width / 2.0, s[1] - height / 2.0);
            if (off < height * (her == target ? RELEASE : CATCH) && off < closest) {
                closest = off;
                best = her;
                spot = s;
            }
        }
        target = best;
        double ease = 1 - Math.exp(-dt * 18); // glides there and back instead of jumping
        x += ((spot == null ? 0 : spot[0] - width / 2.0) - x) * ease;
        y += ((spot == null ? 0 : spot[1] - height / 2.0) - y) * ease;
        return new int[]{(int) Math.round(x), (int) Math.round(y)};
    }

    /** True while the dot is anywhere but the middle. */
    static boolean away() { return target != null || Math.abs(x) > 1 || Math.abs(y) > 1; }
}
