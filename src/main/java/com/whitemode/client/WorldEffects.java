package com.whitemode.client;

import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.core.Direction;
import net.minecraft.core.BlockPos;
import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.whitemode.Net;
import com.whitemode.WhiteMode;
import net.minecraft.client.Minecraft;
import com.mojang.blaze3d.systems.RenderSystem;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.client.event.RenderLevelStageEvent;
import org.joml.Matrix4f;
import org.joml.Vector4f;

import java.util.*;
import net.minecraft.util.Mth;

/**
 * Every 3D effect. Drawn in two passes: "solid" (normal transparency, visible against a bright sky)
 * and "glow" (additive light).
 */
final class WorldEffects {
    private static final class Effect {
        final Net.Fx fx;
        int age;
        Effect(Net.Fx fx) { this.fx = fx; }

        int life() {
            return switch (fx.kind()) {
                case Net.FX_SLASH -> 40;
                case Net.FX_THRUST -> fx.size() > 1 ? 58 : 52;
                case Net.FX_LASER -> 6;
                case Net.FX_FLURRY -> 10;
                case Net.FX_FLASH -> 40;
                case Net.FX_DASH -> 18;
                case Net.FX_TURN -> 12;
                case Net.FX_DEATH -> 50;
                case Net.FX_PUNCH -> 20;
                case Net.FX_STAB -> 16;
                case Net.FX_RUSH -> 12;
                case Net.FX_NOVA -> 220;
                case Net.FX_FLOOR -> 60;
                case Net.FX_PARRY -> 14;
                case Net.FX_BLADE -> 18;
                case Net.FX_CHOP -> 10;
                case Net.FX_LUNGE -> 36;
                case Net.FX_IMPACT -> 12;
                case Net.FX_TRAIL -> 14;
                case Net.FX_DARK_SLASH -> 12;
                case Net.FX_DARK_WAVE -> 30;
                case Net.FX_DARK_BURST -> 22;
                case Net.FX_DARK_DASH -> 14;
                default -> 6;
            };
        }
    }

    /** A glass bead of light that stays where it was born. */
    private static final class Orb {
        Vec3 pos, velocity;
        final int life;
        final double size;
        int age;
        Orb(Vec3 pos, Vec3 velocity, int life, double size) { this.pos = pos; this.velocity = velocity; this.life = life; this.size = size; }
    }

    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(WhiteMode.ID, "textures/misc/white.png");
    private static final List<Effect> ACTIVE = new ArrayList<>();
    private static final List<Orb> ORBS = new ArrayList<>();
    private static final Random RANDOM = new Random();
    private static VertexConsumer out;
    private static Matrix4f matrix;
    private static boolean solid;

    // camera of the last frame, for drawing markers on the HUD
    private static final Matrix4f VIEW = new Matrix4f(), PROJECTION = new Matrix4f();
    private static Vec3 camera = Vec3.ZERO;
    /** the white blink of a blow, fading fast */
    static float flash;
    static int crackTicks = 0;

    static void clear() { ACTIVE.clear(); ORBS.clear(); crackTicks = 0; }

    static void aura(Vec3 around) {
        Vec3 pos = around.add((RANDOM.nextDouble() - .5) * 1.7, RANDOM.nextDouble() * 2.1, (RANDOM.nextDouble() - .5) * 1.7);
        ORBS.add(new Orb(pos, new Vec3(0, .006, 0), 30 + RANDOM.nextInt(20), .0133 + RANDOM.nextDouble() * .0253));
    }

    private static void burst(Vec3 at, int count, double speed) {
        for (int i = 0; i < count; i++) {
            Vec3 v = new Vec3(RANDOM.nextGaussian(), RANDOM.nextGaussian(), RANDOM.nextGaussian()).normalize()
                    .scale(speed * (.2 + RANDOM.nextDouble()));
            ORBS.add(new Orb(at, v, 50 + RANDOM.nextInt(60), .08 + RANDOM.nextDouble() * .2));
        }
    }

    static void add(Net.Fx fx, boolean mine) {
        ACTIVE.add(new Effect(fx));
        if (fx.kind() == Net.FX_DEATH) burst(fx.origin(), 700, .75);
        if (fx.kind() == Net.FX_NOVA) burst(fx.origin(), 500, 6);
        if (fx.kind() == Net.FX_FLOOR) burst(fx.origin(), fx.size() > .5f ? 900 : 150, fx.size() > .5f ? 2.5 : .9);
        if (fx.kind() == Net.FX_PARRY && fx.size() > 1.5f) burst(fx.origin(), 90, .6);
        if (fx.kind() == Net.FX_STAB && mine) crackTicks = 24;
        var player = Minecraft.getInstance().player;
        if (player == null) return;
        // a hit that lands blinks white
        if (mine && fx.kind() == Net.FX_IMPACT && fx.size() >= 1) flash = Math.max(flash, Math.min(.3f, .11f * fx.size()));
    }

    static void tick() {
        ACTIVE.removeIf(e -> ++e.age > e.life());
        ORBS.removeIf(o -> {
            o.pos = o.pos.add(o.velocity);
            o.velocity = o.velocity.scale(.93);
            return ++o.age > o.life;
        });
        flash *= .55f;
        if (flash < .02f) flash = 0;
        if (crackTicks > 0) crackTicks--;
    }

    /** Screen position (GUI pixels) of a world point, or null when behind the camera. */
    static float[] project(Vec3 p, int width, int height) {
        Vec3 r = p.subtract(camera);
        Vector4f v = new Vector4f((float) r.x, (float) r.y, (float) r.z, 1);
        VIEW.transform(v);
        PROJECTION.transform(v);
        if (v.w <= .05f) return null;
        return new float[]{(v.x / v.w * .5f + .5f) * width, (.5f - v.y / v.w * .5f) * height};
    }

    static void render(RenderLevelStageEvent event) {
        if (event.getStage() != RenderLevelStageEvent.Stage.AFTER_PARTICLES) return;
        Minecraft mc = Minecraft.getInstance();
        float partial = event.getPartialTick().getGameTimeDeltaPartialTick(false);
        PoseStack pose = event.getPoseStack();
        Vec3 cam = event.getCamera().getPosition();
        camera = cam;
        VIEW.set(event.getModelViewMatrix());
        PROJECTION.set(event.getProjectionMatrix());
        pose.pushPose();
        pose.translate(-cam.x, -cam.y, -cam.z);
        matrix = pose.last().pose();
        var buffers = mc.renderBuffers().bufferSource();
        RenderType[] types = {RenderType.entityTranslucentEmissive(TEXTURE), RenderType.lightning()};
        // skill light is never swallowed by the distance fog, so it can be seen to its very tip
        float fogStart = RenderSystem.getShaderFogStart(), fogEnd = RenderSystem.getShaderFogEnd();
        RenderSystem.setShaderFogStart(Float.MAX_VALUE);
        RenderSystem.setShaderFogEnd(Float.MAX_VALUE);
        for (int pass = 0; pass < 2; pass++) {
            solid = pass == 0;
            out = buffers.getBuffer(types[pass]);
            for (Effect e : ACTIVE) draw(e, e.age + partial);
            for (Orb o : ORBS) orb(o, partial);
            trails(partial);
            streaks(partial);
            buffers.endBatch(types[pass]);
        }
        RenderSystem.setShaderFogStart(fogStart);
        RenderSystem.setShaderFogEnd(fogEnd);
        pose.popPose();
    }

    private static void orb(Orb o, float partial) {
        Vec3 at = o.pos.add(o.velocity.scale(partial));
        double fade = Math.min(1, (o.life - o.age) / 12.0);
        if (solid) {
            sphere(at, o.size, 5, 8, 225, 242, 255, (int) (105 * fade));
            sphere(at, o.size * .4, 4, 6, 255, 255, 255, (int) (245 * fade));
        } else {
            sphere(at, o.size * 1.5, 5, 8, 200, 230, 255, (int) (60 * fade));
        }
    }

    /** the flat side of a swing, found the same way the block cutter finds it */
    private static Vec3 cutPlane(List<Vec3> dirs) {
        if (dirs.size() < 2) return null;
        Vec3 plane = dirs.get(0).cross(dirs.get(dirs.size() - 1));
        return plane.lengthSqr() > 1e-3 ? plane.normalize() : null;
    }

    private static Vec3 cutNormal(Vec3 plane, Vec3 dir) {
        if (plane != null) return plane;
        Vec3 side = dir.cross(new Vec3(0, 1, 0));
        side = side.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : side.normalize();
        return side.cross(dir).normalize();
    }

    /** A thin straight bar with short pointed ends. */
    private static void rod(Vec3 from, Vec3 d, double length, double radius, int r, int g, int b, int a) {
        Vec3[] base = basis(d);
        double cap = Math.min(length * .25, radius * 8);
        Vec3 first = from.add(d.scale(cap)), last = from.add(d.scale(length - cap)), end = from.add(d.scale(length));
        segment(from, first, base, .01, radius, r, g, b, a);
        // pieces, so clipping far away does not hide the whole rod
        double body = length - cap * 2;
        for (double s = 0; s < body; s += 20)
            segment(first.add(d.scale(s)), first.add(d.scale(Math.min(body, s + 20))), base, radius, radius, r, g, b, a);
        segment(last, end, base, radius, .01, r, g, b, a);
    }

    private static double ease(double p) {
        p = Math.max(0, Math.min(1, p));
        return 1 - (1 - p) * (1 - p) * (1 - p);
    }

    /** A 3D shock ring: fast and dense at first, then slower and fainter. */
    private static void shock(Vec3 at, Vec3 axis, double maxRadius, double age, double life, int r, int g, int b) {
        if (age < 0 || age >= life) return;
        double p = age / life;
        double radius = .6 + maxRadius * ease(p);
        int alpha = (int) (255 * (1 - p) * (1 - p * .4));
        if (solid) torus(at, axis, radius, .25 + radius * .018, r, g, b, alpha);
        else {
            torus(at, axis, radius, .5 + radius * .04, r, g, b, alpha / 3);
            ring(at, axis, radius * .8, radius * .2, r, g, b, 0, alpha / 4);
        }
    }

    /** A crescent of light on a long blade, from the leading angle head back to tail, in the plane of a and b. */
    private static void crescent(Vec3 c, Vec3 a, Vec3 b, double head, double tail, double reach, double fade) {
        Vec3 up = a.cross(b).normalize().scale(1.25);
        int steps = 28;
        for (int i = 0; i < steps; i++) {
            double k0 = (double) i / steps, k1 = (double) (i + 1) / steps;
            double a0 = head + (tail - head) * k0, a1 = head + (tail - head) * k1;
            Vec3 u = a.scale(Math.cos(a0)).add(b.scale(Math.sin(a0)));
            Vec3 w = a.scale(Math.cos(a1)).add(b.scale(Math.sin(a1)));
            Vec3 p = c.add(u.scale(reach)), q = c.add(w.scale(reach));
            int alpha = (int) (245 * fade * (1 - .75 * k0));
            quad(c.add(u.scale(reach * (.2 + .75 * k0))), c.add(w.scale(reach * (.2 + .75 * k1))), q, p,
                    255, 255, 255, 0, alpha);
            if (!solid) {
                quad(p.subtract(up), q.subtract(up), q, p, 200, 230, 255, 0, alpha / 2);
                quad(p, q, q.add(up), p.add(up), 200, 230, 255, alpha / 2, 0);
            }
        }
        // the blade itself, stretched long from the hand
        Vec3 lead = a.scale(Math.cos(head)).add(b.scale(Math.sin(head)));
        int alpha = (int) (255 * fade);
        if (solid) spindle(c.add(lead), lead, reach - 1, .22, .02, 255, 255, 255, alpha);
        else spindle(c.add(lead), lead, reach - 1, .55, .04, 225, 240, 255, alpha / 2);
    }

    /**
     * The boss's black light. Black only shows on the see-through layer (adding black light does nothing),
     * and the pink of the second form is laid over it as glow.
     */
    private static void dark(Effect e, float t) {
        Vec3 o = e.fx.origin();
        List<Vec3> dirs = e.fx.dirs();
        boolean pink = e.fx.size() < 0;
        double size = Math.abs(e.fx.size());
        double fade = Math.max(0, 1 - t / e.life());
        switch (e.fx.kind()) {
            case Net.FX_DARK_SLASH -> {
                Vec3 a = dirs.get(0), b = dirs.get(1);
                boolean round = dirs.size() > 2;
                double from = round ? 0 : Math.toRadians(-110), sweep = Math.toRadians(round ? 360 : 220);
                double head = from + sweep * Math.min(1, (t + 1) / 5);
                double tail = Math.max(from, head - Math.toRadians(round ? 280 : 190));
                Vec3 up = a.cross(b).normalize().scale(1.25);
                for (int i = 0; i < 30; i++) {
                    double k0 = i / 30.0, k1 = (i + 1) / 30.0;
                    double a0 = head + (tail - head) * k0, a1 = head + (tail - head) * k1;
                    Vec3 u = a.scale(Math.cos(a0)).add(b.scale(Math.sin(a0)));
                    Vec3 w = a.scale(Math.cos(a1)).add(b.scale(Math.sin(a1)));
                    Vec3 p = o.add(u.scale(size)), q = o.add(w.scale(size));
                    int alpha = (int) (250 * fade * (1 - .6 * k0));
                    Vec3 inner0 = o.add(u.scale(size * (.25 + .65 * k0))), inner1 = o.add(w.scale(size * (.25 + .65 * k1)));
                    if (solid) {
                        quad(inner0, inner1, q, p, 0, 0, 0, 0, alpha);
                        quad(p.subtract(up), q.subtract(up), q, p, 0, 0, 0, 0, alpha);
                        quad(p, q, q.add(up), p.add(up), 0, 0, 0, alpha, 0);
                    }
                    if (pink) quad(o.add(u.scale(size * .94)), o.add(w.scale(size * .94)), q, p, 255, 50, 160, 0, alpha);
                }
            }
            case Net.FX_DARK_WAVE -> {
                Vec3 d = dirs.get(0);
                double length = dirs.get(1).x;
                double tip = length * Math.min(1, (t + 1) / 6);
                if (t < 12 && solid) rod(o.add(d.scale(1)), d, Math.max(2, tip - 1), size * .12, 0, 0, 0, (int) (255 * (1 - t / 12)));
                if (t < 12 && pink) rod(o.add(d.scale(1)), d, Math.max(2, tip - 1), size * .16, 255, 50, 160, (int) (110 * (1 - t / 12)));
                for (int k = 0; k < 7; k++) {
                    Vec3 at = o.add(d.scale(length * (.03 + k * .16)));
                    shock(at, d, size - .6, t - k * 1.1, 18, 0, 0, 0);
                    if (pink) shock(at, d, size * .6, t - k * 1.1 - 2, 14, 255, 50, 160);
                }
                if (solid && t < 20) { // black wind twisting along it
                    Vec3[] base = basis(d);
                    int a = (int) (220 * (1 - t / 20));
                    double step = Math.max(4, length / 50);
                    for (int strand = 0; strand < 3; strand++)
                        for (double s = 2; s < tip - step; s += step) {
                            double a0 = s * .16 + strand * 2.1 + t * .5, a1 = a0 + .64;
                            Vec3 p = around(o.add(d.scale(s)), base, a0, size), q = around(o.add(d.scale(s + step)), base, a1, size);
                            quad(p, q, q.add(d.scale(size * .15)), p.add(d.scale(size * .15)), 0, 0, 0, a, a / 3);
                        }
                }
            }
            case Net.FX_DARK_BURST -> {
                shock(o, new Vec3(0, 1, 0), size, t, 18, 0, 0, 0);
                shock(o, new Vec3(1, .3, 0).normalize(), size * .7, t - 2, 14, 0, 0, 0);
                if (pink) shock(o, new Vec3(0, 1, 0), size * .65, t - 3, 14, 255, 50, 160);
                Random r = new Random(Double.doubleToLongBits(o.x * 31 + o.y * 7 + o.z));
                double grow = ease(t / 5);
                for (int k = 0; k < 22; k++) {
                    Vec3 way = new Vec3(r.nextGaussian(), Math.abs(r.nextGaussian()) * .8, r.nextGaussian()).normalize();
                    double length = size * (.4 + r.nextDouble() * .6) * grow;
                    boolean rosy = pink && k % 3 == 0;
                    if (length > .3 && (solid || rosy))
                        spindle(o.add(way.scale(length * .3 * grow)), way, length * .7, size * .045 * fade, .01,
                                rosy ? 255 : 0, rosy ? 50 : 0, rosy ? 160 : 0, (int) (255 * fade));
                }
            }
            case Net.FX_DARK_DASH -> {
                Vec3 d = dirs.get(0);
                for (int k = 0; k < 3; k++) shock(o.add(d.scale(k * size * 1.4)), d, size * (2 - k * .4), t - k, 11, 0, 0, 0);
                if (pink) shock(o, d, size * 1.4, t - 1, 10, 255, 50, 160);
                Vec3[] base = basis(d);
                Random r = new Random(Double.doubleToLongBits(o.x + o.z * 13));
                for (int k = 0; k < 14; k++) {
                    Vec3 at = around(o, base, r.nextDouble() * Math.PI * 2, size * (.3 + r.nextDouble() * .8));
                    boolean rosy = pink && k % 3 == 0;
                    if (solid || rosy) spindle(at, d, size * (2 + r.nextDouble() * 4) * ease((t + 1) / 4), .12 * fade + .02, .01,
                            rosy ? 255 : 0, rosy ? 50 : 0, rosy ? 160 : 0, (int) (255 * fade));
                }
            }
            default -> { }
        }
    }

    /** A crescent of pure light with no blade in it: thick in the middle, pointed at both ends. */
    private static void wave(Vec3 c, Vec3 a, Vec3 b, Vec3 n, double from, double to, double reach, double fade) {
        int steps = 20;
        Vec3 up = n.scale(1.25);
        for (int i = 0; i < steps; i++) {
            double k0 = (double) i / steps, k1 = (double) (i + 1) / steps;
            double a0 = from + (to - from) * k0, a1 = from + (to - from) * k1;
            double w0 = Math.sin(Math.PI * k0), w1 = Math.sin(Math.PI * k1);
            Vec3 u = a.scale(Math.cos(a0)).add(b.scale(Math.sin(a0)));
            Vec3 v = a.scale(Math.cos(a1)).add(b.scale(Math.sin(a1)));
            Vec3 p = c.add(u.scale(reach)), q = c.add(v.scale(reach));
            int alpha = (int) (240 * fade);
            quad(c.add(u.scale(reach * (1 - .4 * w0))), c.add(v.scale(reach * (1 - .4 * w1))), q, p, 255, 255, 255, 0, alpha);
            if (!solid) {
                quad(p.subtract(up.scale(w0)), q.subtract(up.scale(w1)), q, p, 200, 230, 255, 0, alpha / 2);
                quad(p, q, q.add(up.scale(w1)), p.add(up.scale(w0)), 200, 230, 255, alpha / 2, 0);
            }
        }
    }

    private static void draw(Effect e, float t) {
        Vec3 o = e.fx.origin();
        List<Vec3> dirs = e.fx.dirs();
        Vec3 d = dirs.isEmpty() ? new Vec3(0, 1, 0) : dirs.get(0);
        double fade = Math.max(0, 1 - t / e.life());
        float size = e.fx.size();
        if (e.fx.kind() >= Net.FX_DARK_SLASH) {
            dark(e, t);
            return;
        }
        switch (e.fx.kind()) {
            case Net.FX_SLASH -> {
                double front = 140 * Math.min(1, t / 8);
                double back = Math.max(1.5, front - 60);
                int a = (int) (235 * fade);
                Vec3 plane = cutPlane(dirs);
                for (int i = 0; i + 1 < dirs.size(); i++) {
                    Vec3 x = dirs.get(i), y = dirs.get(i + 1);
                    Vec3 p = o.add(x.scale(front)), q = o.add(y.scale(front));
                    // exactly as thick as the cut it leaves in the blocks
                    Vec3 up = cutNormal(plane, x).scale(size);
                    quad(p.subtract(up), q.subtract(up), q, p, 255, 255, 255, 0, a);
                    quad(p, q, q.add(up), p.add(up), 255, 255, 255, a, 0);
                    if (!solid) {
                        quad(o.add(x.scale(back)), o.add(y.scale(back)), q, p, 200, 230, 255, 0, a / 2);
                        for (int k = 1; k <= 2; k++) { // after-images
                            double f = front * (1 - k * .16);
                            quad(o.add(x.scale(f - 2)), o.add(y.scale(f - 2)), o.add(y.scale(f)), o.add(x.scale(f)), 180, 220, 255, 0, a / (k + 1));
                        }
                    }
                }
            }
            case Net.FX_THRUST -> {
                double range = 200 * size, duration = size > 1 ? 16 : 10;
                double width = size > 1 ? 24 : 12; // the radius it destroys: nothing drawn around the rod goes past it
                if (t <= duration + 3) { // the bullet: a small, long rod, very fast
                    double length = size > 1 ? 320 : 200;
                    double tip = range * Math.min(1, t / duration);
                    double tail = t <= duration ? Math.max(1, tip - length) : Math.max(1, range - length + range * (t - duration) / 3);
                    tail = Math.min(tail, tip - 1);
                    Vec3 from = o.add(d.scale(tail));
                    double thick = size > 1 ? .3 : .16;
                    if (solid) rod(from, d, tip - tail, thick, 255, 255, 255, 255);
                    else {
                        rod(from, d, tip - tail, thick * 1.5, 255, 255, 255, 255);
                        rod(from, d, tip - tail, thick * 2.8, 225, 240, 255, 110);
                    }
                }
                double[] at = {.015, .1, .2, .32, .45, .6, .75, .9, 1};
                for (int k = 0; k < at.length; k++) {
                    double passed = duration * at[k];
                    Vec3 centre = o.add(d.scale(at[k] * range));
                    shock(centre, d, width - .6, t - passed, 40, 240, 248, 255);
                    shock(centre, d, width * .6, t - passed - 3, 30, 210, 232, 255);
                }
                if (!solid && t < 24) { // wind twisting around the path
                    Vec3[] base = basis(d);
                    double reach = range * Math.min(1, t / duration);
                    int a = (int) (170 * (1 - t / 24));
                    for (int strand = 0; strand < 3; strand++)
                        for (double s = 2; s < reach - 4; s += 4) {
                            double a0 = s * .16 + strand * 2.1 + t * .5, a1 = a0 + .64;
                            Vec3 p = around(o.add(d.scale(s)), base, a0, width), q = around(o.add(d.scale(s + 4)), base, a1, width);
                            quad(p, q, q.add(d.scale(width * .15)), p.add(d.scale(width * .15)), 255, 255, 255, a, a / 3);
                        }
                }
            }
            case Net.FX_LASER -> {
                Vec3 from = o.add(d.scale(1.2)).subtract(0, .12, 0);
                if (solid) beam(from, d, size, .22, 255, 0, 20, 255);
                else beam(from, d, size, .45, 255, 20, 30, 200);
            }
            case Net.FX_FLURRY -> { // the dash slash: the sweeping cut at close range
                double front = 10 * Math.min(1, t / 3);
                int a = (int) (235 * fade);
                for (int i = 0; i + 1 < dirs.size(); i++) {
                    Vec3 x = dirs.get(i), y = dirs.get(i + 1);
                    Vec3 p = o.add(x.scale(front)), q = o.add(y.scale(front));
                    Vec3 up = cutNormal(cutPlane(dirs), x).scale(2);
                    quad(p.subtract(up), q.subtract(up), q, p, 255, 255, 255, 0, a);
                    quad(p, q, q.add(up), p.add(up), 255, 255, 255, a, 0);
                    if (!solid) quad(o.add(x.scale(front * .5)), o.add(y.scale(front * .5)), q, p, 200, 230, 255, 0, a / 2);
                }
            }
            case Net.FX_FLASH -> {
                for (int k = 0; k < 3; k++) shock(o, d, 22 * size * (1 - k * .2), t - k * 3, 34, 255, 20, 35);
                if (t < 12) {
                    double r = .3 + t * .12;
                    sphere(o, r, 8, 12, 255, 30, 40, (int) (220 * (1 - t / 12)));
                }
            }
            case Net.FX_DASH -> {
                for (int k = 0; k < 5; k++) shock(o.add(d.scale(k * 3)), d, 26 - k * 3, t - k, 18, 235, 245, 255);
                if (size > 1) shock(o.subtract(0, .9, 0), new Vec3(0, 1, 0), 20, t, 18, 255, 255, 255);
                if (t < 10) sphere(o, 1 + 7 * ease(t / 10), 10, 18, 255, 255, 255, (int) (170 * (1 - t / 10)));
            }
            case Net.FX_TURN -> shock(o, d, 10, t, 12, 255, 255, 255);
            case Net.FX_DEATH -> {
                for (int k = 0; k < 3; k++) shock(o, new Vec3(k == 1 ? 1 : 0, k == 0 ? 1 : 0, k == 2 ? 1 : 0), 22, t - k * 3, 34, 255, 255, 255);
                if (!solid && t < 30) cylinder(o.subtract(0, 1, 0), new Vec3(0, 1, 0), 80, .9 * (1 - t / 30), 255, 255, 255, 220);
                if (t < 20) sphere(o, .5 + 6 * ease(t / 20), 10, 16, 255, 255, 255, (int) (160 * (1 - t / 20)));
            }
            case Net.FX_PUNCH -> {
                sphere(o, 1 + 9 * ease(t / 10), 10, 18, 255, 255, 255, (int) (190 * fade * fade));
                for (int k = 0; k < 4; k++) shock(o.add(d.scale(k * 9)), d, 11, t - k * 1.5, 16, 240, 248, 255);
            }
            case Net.FX_STAB -> {
                // the blade driven right through the target
                if (solid) spindle(o.subtract(d.scale(2.2)), d, 4.6, .16, .02, 255, 255, 255, 250);
                else spindle(o.subtract(d.scale(2.4)), d, 5.2, .3, .03, 225, 240, 255, 170);
                shock(o, d, 14, t, 12, 255, 40, 50);
                sphere(o, .4 + t * .25, 8, 12, 255, 40, 40, (int) (200 * fade));
            }
            case Net.FX_NOVA -> {
                if (t < 6) // a heart sized red blast rushing out to 30 blocks and fading as it grows
                    sphere(o, .4 + 29.6 * ease(t / 6), 20, 36, 255, 12, 30, (int) (250 * (1 - t / 6.5)));
                float w = t - 6; // the white blast follows right after
                if (w >= 0) {
                double p = Math.min(1, w / 160.0);
                double radius = 1 + size * ease(p);
                double out2 = Math.min(1, (e.life() - t) / 60.0);
                int a = (int) ((245 * Math.pow(1 - p, 1.6) + 45) * out2);
                if (solid) sphere(o, radius, 22, 44, 255, 255, 255, a);
                else sphere(o, radius * 1.03, 18, 36, 225, 240, 255, a / 3);
                shock(o, new Vec3(0, 1, 0), size * 1.15, w, 190, 255, 255, 255);
                shock(o, new Vec3(.45, 1, 0).normalize(), size * 1.05, w - 5, 180, 235, 245, 255);
                shock(o, new Vec3(0, 1, .45).normalize(), size * 1.05, w - 10, 180, 235, 245, 255);
                }
            }
            case Net.FX_FLOOR -> {
                if (size < .5f) { // a hit that only cracks the glass
                    shock(o, new Vec3(0, 1, 0), 18, t, 20, 150, 170, 200);
                    break;
                }
                for (int k = 0; k < 4; k++) shock(o, new Vec3(0, 1, 0), 110 - k * 18, t - k * 4, 45, 190, 205, 230);
                if (t < 25) sphere(o, 1 + 40 * ease(t / 25), 16, 30, 255, 255, 255, (int) (220 * (1 - t / 25)));
            }
            case Net.FX_PARRY -> {
                if (size > 1.5f) { // a successful parry rings out
                    shock(o, d, 7, t, 14, 255, 255, 255);
                    shock(o, d, 4, t - 2, 10, 190, 225, 255);
                    if (t < 6) sphere(o, .3 + t * .35, 10, 16, 255, 255, 255, (int) (200 * (1 - t / 6)));
                } else shock(o, d, 1.2, t, 8, 220, 240, 255);
            }
            case Net.FX_BLADE -> {
                Vec3 n = dirs.get(1).normalize(); // the top of the body: the sweep lies square to it
                Vec3 look = dirs.get(2);
                Vec3 front = look.subtract(n.scale(look.dot(n)));
                front = front.lengthSqr() < 1e-4 ? basis(n)[0] : front.normalize();
                Vec3 side = d.subtract(front.scale(d.dot(front))).subtract(n.scale(d.dot(n)));
                side = side.lengthSqr() < 1e-4 ? front.cross(n).normalize() : side.normalize();
                double start = Math.toRadians(-110), span = Math.toRadians(220);
                if (t < 12) { // the great stroke, carried along with the body
                    var level = Minecraft.getInstance().level;
                    var player = level == null ? null : level.getPlayerByUUID(e.fx.who());
                    Vec3 centre = player == null ? o : player.getPosition(Mth.clamp(t - e.age, 0, 1)).add(0, 1, 0);
                    double head = start + span * ease(t / 7);
                    double tail = start + (head - start) * Math.max(0, Math.min(1, (t - 4) / 8));
                    double glow = t < 8 ? 1 : (12 - t) / 4;
                    if (head - tail > .05) {
                        crescent(centre, front, side, head, tail, size, glow);
                        crescent(centre, front, side, head - .25, Math.min(head - .25, tail), size * .72, glow * .6);
                    }
                }
                // after-images of the stroke: left where they were made, fading
                for (int k = 1; k <= 3; k++) {
                    double born = k * 2, age = t - born;
                    if (age < 0 || age >= 9) continue;
                    Vec3 centre = o.add(d.scale(7.5 * born));
                    double head = start + span * ease(born / 7);
                    wave(centre, front, side, n, Math.max(start, head - 1.8), head, size, Math.pow(1 - age / 9, 1.3) * .7);
                }
            }
            case Net.FX_CHOP -> { // the return blow: a swing through the enemy, toward where it will fly
                Vec3 b = dirs.get(1).subtract(d.scale(dirs.get(1).dot(d)));
                if (b.lengthSqr() < 1e-3) b = basis(d)[0];
                b = b.normalize();
                double head = Math.toRadians(-110 + 220 * Math.min(1, (t + 1) / 4));
                double tail = Math.max(Math.toRadians(-110), head - 2.6);
                crescent(o, d, b, head, tail, size, t < 4 ? 1 : Math.max(0, 1 - (t - 4) / 6));
            }
            case Net.FX_LUNGE -> { // the thrust's look, sized to the 4 blocks it tears open
                if (t < 8) {
                    double tip = 75 * Math.min(1, (t + 1) / 6), tail = Math.max(1, tip - 45);
                    Vec3 from = o.add(d.scale(tail));
                    if (solid) rod(from, d, tip - tail + .5, .16, 255, 255, 255, 255);
                    else rod(from, d, tip - tail + .5, .45, 225, 240, 255, 150);
                }
                for (int k = 0; k < 6; k++) shock(o.add(d.scale(4 + k * 14)), d, size - .6, t - k * 1.2, 24, 240, 248, 255);
                if (!solid && t < 20) {
                    Vec3[] base = basis(d);
                    double reach = 75 * Math.min(1, (t + 1) / 6);
                    int a = (int) (170 * (1 - t / 20));
                    for (int strand = 0; strand < 3; strand++)
                        for (double s = 2; s < reach - 4; s += 4) {
                            double a0 = s * .16 + strand * 2.1 + t * .5, a1 = a0 + .64;
                            Vec3 p = around(o.add(d.scale(s)), base, a0, size), q = around(o.add(d.scale(s + 4)), base, a1, size);
                            quad(p, q, q.add(d.scale(.8)), p.add(d.scale(.8)), 255, 255, 255, a, a / 3);
                        }
                }
            }
            case Net.FX_TRAIL -> {
                double length = dirs.get(1).x, tip = length * Math.min(1, (t + 1) / 2);
                double tail = length * Math.max(0, Math.min(1, (t - 2) / 6));
                if (tip - tail > 1) {
                    if (solid) rod(o.add(d.scale(tail)), d, tip - tail, .14 * fade + .03, 255, 255, 255, 255);
                    else rod(o.add(d.scale(tail)), d, tip - tail, .5 * fade + .1, 200, 230, 255, (int) (150 * fade));
                }
                for (int k = 0; k < 5; k++) shock(o.add(d.scale(length * k / 4.0)), d, size, t - k * .4, 9, 235, 245, 255);
            }
            case Net.FX_IMPACT -> {
                if (size < 1) { // the trail of a creature flying away
                    shock(o, d, 5, t, 12, 235, 245, 255);
                    break;
                }
                shock(o, d, 6 * size, t, 9, 255, 255, 255);
                shock(o, d, 3.5 * size, t - 2, 9, 200, 230, 255);
                // splinters of light bursting out, mostly forward along the blow
                Random r = new Random(Double.doubleToLongBits(o.x * 31 + o.y * 7 + o.z));
                double grow = ease(t / 4);
                for (int k = 0; k < 16; k++) {
                    Vec3 way = new Vec3(r.nextGaussian(), r.nextGaussian(), r.nextGaussian()).normalize()
                            .add(d.scale(.7)).normalize();
                    double length = size * (2.5 + r.nextDouble() * 4.5) * grow;
                    int a = (int) (255 * Math.max(0, 1 - t / 12));
                    if (length > .3) spindle(o.add(way.scale(length * .35 * grow)), way, length, .11 * size * (1 - t / 14), .01,
                            255, 255, 255, solid ? a : a / 2);
                }
            }
            case Net.FX_RUSH -> {
                if (!solid) spindle(o, d, Math.max(2, size), 1.6, .2, 230, 245, 255, (int) (180 * fade));
                for (int k = 0; k < 4; k++) shock(o.add(d.scale(size * k / 4.0)), d, 7, t - k, 10, 255, 255, 255);
            }
            default -> {
                shock(o, d, 2, t, 6, 220, 240, 255);
                if (!solid) ring(o, d, 0, .4 + t * .1, 220, 240, 255, (int) (90 * fade), 0);
            }
        }
    }

    /** Speed lines rushing past anyone who is dashing. */
    private static void streaks(float partial) {
        var level = Minecraft.getInstance().level;
        if (solid) return;
        for (var player : level.players()) {
            if (!ClientState.get(player.getUUID()).dashing) continue;
            Vec3 moved = player.position().subtract(player.xo, player.yo, player.zo);
            if (moved.lengthSqr() < 1) continue;
            Vec3 d = moved.normalize(), at = player.getPosition(partial).add(0, 1, 0);
            Vec3[] base = basis(d);
            Random r = new Random(level.getGameTime());
            for (int k = 0; k < 47; k++) {
                Vec3 p = around(at.add(d.scale(r.nextDouble() * 30 - 14)), base, r.nextDouble() * Math.PI * 2, 2 + r.nextDouble() * 7);
                Vec3 q = p.subtract(d.scale(4 + r.nextDouble() * 9)), w = base[r.nextInt(2)].scale(.07);
                quad(p, p.add(w), q.add(w), q, 235, 245, 255, 190, 0);
            }
            for (int k = 0; k < 1; k++) ring(at.add(d.scale(2.5 - k * 1.2)), d, 1.6 + k * 1.1, .5, 225, 240, 255, 150 - k * 50, 0);
        }
    }

    private static void trails(float partial) {
        var level = Minecraft.getInstance().level;
        for (var entry : ClientState.all()) {
            var player = level.getPlayerByUUID(entry.getKey());
            if (player == null || entry.getValue().trail.size() < 2) continue;
            Vec3 eye = player.getEyePosition(partial);
            Vec3 prev = null;
            int i = 0, n = entry.getValue().trail.size();
            for (Vec3 dir : entry.getValue().trail) {
                if (prev != null) {
                    int a = 150 * i / n;
                    quad(eye.add(prev.scale(1.2)), eye.add(dir.scale(1.2)), eye.add(dir.scale(3.4)), eye.add(prev.scale(3.4)),
                            225, 240, 255, 0, a);
                }
                prev = dir;
                i++;
            }
        }
    }

    // ---- shapes ----
    private static Vec3[] basis(Vec3 d) {
        Vec3 u = d.cross(new Vec3(0, 1, 0));
        u = u.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : u.normalize();
        return new Vec3[]{u, u.cross(d).normalize()};
    }

    /** Fine near the viewer's own camera, coarse far away (judged per piece, so whoever stands at the tip sees it in full). */
    private static int detail(double distance, int full) {
        return distance < 64 ? full : distance < 160 ? full * 2 / 3 : full / 2;
    }

    private static Vec3 around(Vec3 c, Vec3[] b, double angle, double r) {
        return c.add(b[0].scale(Math.cos(angle) * r)).add(b[1].scale(Math.sin(angle) * r));
    }

    private static void sphere(Vec3 c, double r, int lat, int lon, int red, int g, int b, int a) {
        if (a <= 0) return;
        for (int i = 0; i < lat; i++) {
            double p0 = Math.PI * i / lat - Math.PI / 2, p1 = Math.PI * (i + 1) / lat - Math.PI / 2;
            for (int j = 0; j < lon; j++) {
                double y0 = 2 * Math.PI * j / lon, y1 = 2 * Math.PI * (j + 1) / lon;
                quad(point(c, r, p0, y0), point(c, r, p0, y1), point(c, r, p1, y1), point(c, r, p1, y0), red, g, b, a, a);
            }
        }
    }

    private static Vec3 point(Vec3 c, double r, double pitch, double yaw) {
        return c.add(Math.cos(pitch) * Math.cos(yaw) * r, Math.sin(pitch) * r, Math.cos(pitch) * Math.sin(yaw) * r);
    }

    private static void torus(Vec3 c, Vec3 axis, double radius, double tube, int r, int g, int b, int a) {
        if (a <= 0) return;
        Vec3[] base = basis(axis);
        double distance = Math.max(0, camera.distanceTo(c) - radius);
        int major = detail(distance, radius > 20 ? 48 : 28), minor = distance < 64 ? 6 : distance < 160 ? 4 : 3;
        for (int i = 0; i < major; i++) {
            double x = 2 * Math.PI * i / major, y = 2 * Math.PI * (i + 1) / major;
            Vec3 r0 = base[0].scale(Math.cos(x)).add(base[1].scale(Math.sin(x)));
            Vec3 r1 = base[0].scale(Math.cos(y)).add(base[1].scale(Math.sin(y)));
            for (int j = 0; j < minor; j++) {
                double u = 2 * Math.PI * j / minor, v = 2 * Math.PI * (j + 1) / minor;
                quad(c.add(r0.scale(radius + Math.cos(u) * tube)).add(axis.scale(Math.sin(u) * tube)),
                        c.add(r1.scale(radius + Math.cos(u) * tube)).add(axis.scale(Math.sin(u) * tube)),
                        c.add(r1.scale(radius + Math.cos(v) * tube)).add(axis.scale(Math.sin(v) * tube)),
                        c.add(r0.scale(radius + Math.cos(v) * tube)).add(axis.scale(Math.sin(v) * tube)), r, g, b, a, a);
            }
        }
    }

    private static void ring(Vec3 c, Vec3 axis, double radius, double width, int r, int g, int b, int inner, int outer) {
        Vec3[] base = basis(axis);
        int sides = detail(Math.max(0, camera.distanceTo(c) - radius - width), 36);
        for (int i = 0; i < sides; i++) {
            double x = i * 2 * Math.PI / sides, y = (i + 1) * 2 * Math.PI / sides;
            quad(around(c, base, x, radius), around(c, base, y, radius),
                    around(c, base, y, radius + width), around(c, base, x, radius + width), r, g, b, inner, outer);
        }
    }

    private static void segment(Vec3 a, Vec3 b, Vec3[] base, double r0, double r1, int r, int g, int bl, int alpha) {
        Vec3 ab = b.subtract(a);
        double t = ab.lengthSqr() < 1e-6 ? 0 : Math.max(0, Math.min(1, camera.subtract(a).dot(ab) / ab.lengthSqr()));
        int sides = detail(camera.distanceTo(a.add(ab.scale(t))), 12);
        for (int i = 0; i < sides; i++) {
            double x = i * 2 * Math.PI / sides, y = (i + 1) * 2 * Math.PI / sides;
            quad(around(a, base, x, r0), around(a, base, y, r0), around(b, base, y, r1), around(b, base, x, r1), r, g, bl, alpha, alpha);
        }
    }

    /** Pointed at both ends, widest in the middle. */
    private static void spindle(Vec3 from, Vec3 d, double length, double max, double tip, int r, int g, int b, int a) {
        Vec3[] base = basis(d);
        int n = 14;
        for (int k = 0; k < n; k++) {
            double s0 = (double) k / n, s1 = (double) (k + 1) / n;
            segment(from.add(d.scale(length * s0)), from.add(d.scale(length * s1)), base,
                    tip + (max - tip) * Math.pow(Math.sin(Math.PI * s0), .7),
                    tip + (max - tip) * Math.pow(Math.sin(Math.PI * s1), .7), r, g, b, a);
        }
    }

    private static void cylinder(Vec3 from, Vec3 d, double length, double radius, int r, int g, int b, int a) {
        segment(from, from.add(d.scale(length)), basis(d), radius, radius, r, g, b, a);
    }

    private static void beam(Vec3 from, Vec3 d, double length, double radius, int r, int g, int b, int a) {
        // pieces, so clipping far away does not hide the whole beam
        for (double s = 0; s < length; s += 20) cylinder(from.add(d.scale(s)), d, Math.min(20, length - s), radius, r, g, b, a);
    }

    /** Vertices a,b get alpha1; c,d get alpha2. */
    private static void quad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int r, int g, int bl, int alpha1, int alpha2) {
        vertex(a, r, g, bl, alpha1); vertex(b, r, g, bl, alpha1); vertex(c, r, g, bl, alpha2); vertex(d, r, g, bl, alpha2);
        if (!solid) { // the glow layer culls back faces
            vertex(d, r, g, bl, alpha2); vertex(c, r, g, bl, alpha2); vertex(b, r, g, bl, alpha1); vertex(a, r, g, bl, alpha1);
        }
    }

    private static void vertex(Vec3 p, int r, int g, int b, int a) {
        // only the boss draws in pure black: close to the eye it is thinned, so she can still be seen through it
        if (r == 0 && g == 0 && b == 0) a = (int) (a * Math.max(.2, Math.min(1, p.distanceTo(camera) / 28)));
        var v = out.addVertex(matrix, (float) p.x, (float) p.y, (float) p.z).setColor(r, g, b, a);
        if (solid) v.setUv(.5f, .5f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(15728880).setNormal(0, 1, 0);
    }
}
