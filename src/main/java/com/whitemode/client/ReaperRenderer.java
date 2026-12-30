package com.whitemode.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.whitemode.WhiteMode;
import com.whitemode.server.Reaper;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.client.renderer.culling.Frustum;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.EntityRendererProvider;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.phys.Vec3;

/**
 * Draws the World Ender from scratch: a featureless black woman with long hair, feathered wings and,
 * in the first form, claws longer than a person. Units are those of a player-sized body, then stretched.
 * Limbs are single straight pieces: no elbows, no knees.
 */
final class ReaperRenderer extends EntityRenderer<Reaper> {
    private static final ResourceLocation TEXTURE = ResourceLocation.fromNamespaceAndPath(WhiteMode.ID, "textures/misc/white.png");

    private VertexConsumer out;
    private PoseStack.Pose pose;
    /** false: the black body; true: the pink light of the second form */
    private boolean glow;
    private float windup, blow;
    private int blows;
    private boolean drawingBack;

    ReaperRenderer(EntityRendererProvider.Context context) { super(context); }

    @Override
    public ResourceLocation getTextureLocation(Reaper entity) { return TEXTURE; }

    @Override
    public boolean shouldRender(Reaper entity, Frustum frustum, double x, double y, double z) { return true; }

    @Override
    public void render(Reaper her, float yaw, float partial, PoseStack stack, MultiBufferSource buffers, int light) {
        boolean second = her.form() == 2;
        int action = her.action();
        float t = her.actionTime(partial), age = her.tickCount + partial, flap = her.flapTime(partial);
        boolean attack = action >= Reaper.CLAW && action <= Reaper.CHAIN;
        // 0..1 while she draws back before an attack
        windup = attack && t < Reaper.WINDUP ? Math.max(0, t / Reaper.WINDUP) : 0;
        boolean drawing = attack && t < Reaper.WINDUP;
        if (action == Reaper.RECOVER) windup = -Math.min(1, t / 4); // wings sag
        if (attack) t = Math.max(0, t - Reaper.WINDUP);
        blows = her.blows();
        blow = blows > 0 ? her.blowTime(partial) : 1000;
        drawingBack = drawing;
        stack.pushPose();
        stack.translate(0, Math.sin(age * .09) * .15, 0);
        stack.mulPose(Axis.YP.rotationDegrees(-her.getViewYRot(partial)));
        if (second) stack.scale(4f, 5.29f, 4f);
        else stack.scale(2f, 2.3f, 2f);

        // the whole body leans, turns or spins around its middle
        float lean = 0, turn = 0;
        if (flap < 10) lean = 40;
        if (action == Reaper.RECOVER) lean = 32 * Math.min(1, t / 4); // doubled over, spent
        if (action == Reaper.DIVE && t >= 16) lean = blows > 0 ? 20 : -35;
        if (action == Reaper.SLAM && t >= 16) lean = 30;
        if (action == Reaper.ROUNDHOUSE && blow < 8) turn = 360 * blow / 8;
        if (action == Reaper.CLAW && blow < 4) turn = (blows % 2 == 0 ? 1 : -1) * 28 * (float) Math.sin(blow / 4 * Math.PI);
        if (drawingBack) { // the whole body rocks back and twists as the blow is loaded
            lean = -24 * windup;
            turn = action == Reaper.LUNGE || action == Reaper.CANNON || action == Reaper.ROUNDHOUSE ? -40 * windup : 0;
        }
        stack.translate(0, .9, 0);
        stack.mulPose(Axis.YP.rotationDegrees(turn));
        stack.mulPose(Axis.XP.rotationDegrees(lean));
        stack.translate(0, -.9, 0);

        pose = stack.last();
        glow = false;
        out = buffers.getBuffer(RenderType.entityCutoutNoCull(TEXTURE));
        figure(action, t, age, flap, second);
        if (second) {
            glow = true;
            out = buffers.getBuffer(RenderType.entityTranslucentEmissive(TEXTURE));
            figure(action, t, age, flap, true);
        }
        stack.popPose();
    }

    private void figure(int action, float t, float age, float flap, boolean second) {
        if (!glow) {
            // hips, waist, chest and shoulders
            tube(v(0, .84, 0), v(0, .96, 0), .11, .17, .62);
            tube(v(0, .96, 0), v(0, 1.1, -.01), .17, .085, .65);
            tube(v(0, 1.1, -.01), v(0, 1.34, 0), .085, .17, .66);
            tube(v(0, 1.34, 0), v(0, 1.45, 0), .17, .2, .5);
            tube(v(0, 1.45, 0), v(0, 1.47, 0), .2, .04, .5);
            tube(v(0, 1.45, 0), v(0, 1.58, .01), .048, .042, 1);
            // a smooth head with nothing on it
            double[] r = {.02, .09, .125, .135, .125, .09, .02};
            for (int i = 0; i + 1 < r.length; i++)
                tube(v(0, 1.54 + i * .05, .012), v(0, 1.54 + (i + 1) * .05, .012), r[i], r[i + 1], 1);
            // long hair streaming behind
            double trail = flap < 12 ? .7 : .12;
            for (int k = 0; k < 15; k++) {
                double x = (k - 7) * .024, wave = Math.sin(age * .12 + k * .8) * .05;
                Vec3 top = v(x * .8, 1.8, -.07), mid = v(x * 1.5 + wave, 1.42, -.17 - trail * .25);
                Vec3 end = v(x * 2.4 + wave * 2.5, .85 + Math.abs(k - 7) * .03 + trail * .3, -.2 - trail * .7);
                tube(top, mid, .035, .024, 1);
                tube(mid, end, .024, .002, 1);
            }
        }
        for (int s = -1; s <= 1; s += 2) {
            arm(s, action, t, age, flap, second);
            leg(s, action, t, age, flap);
        }
        if (second) {
            wing(age, flap, .55 + windup * .45, 1.15, .1);
            wing(age, flap, 0 + windup * .45, 1.0, 0);
            wing(age, flap, -.6 + windup * .45, .8, -.12);
        } else wing(age, flap, 0 + windup * .45, 1.05, 0);
    }

    private void arm(int s, int action, float t, float age, float flap, boolean second) {
        Vec3 dir = v(s * .28, -1, .08 + Math.sin(age * .07 + s) * .05);
        boolean right = s < 0;
        if (flap < 10) dir = v(s * .45, -.55, -.7);
        boolean struck = blows > 0;
        switch (action) {
            case Reaper.CLAW -> {
                dir = v(s * .9, .75, -.35); // raised and spread
                if (struck && blow < 4 && right == (blows % 2 == 1)) dir = mix(v(s, .9, -.2), v(-s * .7, -.45, .9), Math.min(1, blow / 2));
            }
            case Reaper.BARRAGE -> {
                dir = v(s * .45, -.3, -.75); // fists drawn back
                if (struck && blow < 3 && right == (blows % 2 == 1)) dir = v(-s * .12, -.05, 1);
            }
            case Reaper.WAVE -> dir = struck ? v(s * .25, -.1, 1) : v(s * .85, .55, -.75);
            case Reaper.LUNGE, Reaper.CANNON -> dir = right ? (struck ? v(0, 0, 1) : v(s * .3, .1, -1))
                    : (struck ? v(s * .5, -.6, -.3) : v(-s * .05, 0, 1)); // one hand takes aim, the other is pulled back
            case Reaper.SLAM, Reaper.DIVE -> dir = struck ? v(s * .14, -.75, .7) : v(s * .22, 1, -.15);
            case Reaper.ROUNDHOUSE -> dir = v(s, .15, -.25);
            case Reaper.CHAIN -> dir = struck && blow < 3 ? v(-s * .3, -.1, 1) : v(s * .9, -.35, -.7);
            case Reaper.RECOVER -> dir = v(s * .15, -1, .35 + Math.sin(age * .5) * .05);
            case Reaper.INTRO, Reaper.TRANSFORM -> dir = v(s, -.25 + Math.sin(age * .2) * .1, .1);
            default -> { }
        }
        if (drawingBack) { // move there gradually, then tremble with the strain
            Vec3 rest = v(s * .28, -1, .08);
            dir = mix(rest.normalize(), dir.normalize(), Math.min(1, windup * 1.6))
                    .add(Math.sin(age * 4 + s) * .03 * windup, Math.sin(age * 5) * .03 * windup, 0);
        }
        dir = dir.normalize();
        Vec3 shoulder = v(s * .215, 1.42, 0), hand = shoulder.add(dir.scale(.7));
        if (!glow) {
            tube(shoulder, shoulder.add(dir.scale(.35)), .058, .04, 1);
            tube(shoulder.add(dir.scale(.35)), hand, .04, .027, 1);
            tube(hand, hand.add(dir.scale(.1)), .042, .034, 1); // the fist
        } else {
            tube(shoulder.add(dir.scale(.5)), shoulder.add(dir.scale(.54)), .047, .047, 1);
            tube(hand, hand.add(dir.scale(.11)), .05, .04, 1);
        }
        if (!second && !glow) claws(hand.add(dir.scale(.08)), dir, s);
    }

    /** four curved blades, about as long as she is tall */
    private void claws(Vec3 hand, Vec3 dir, int s) {
        Vec3 forward = v(0, 0, 1);
        Vec3 bend = forward.subtract(dir.scale(forward.dot(dir)));
        bend = bend.lengthSqr() < .05 ? v(0, -1, 0) : bend.normalize();
        Vec3 across = dir.cross(bend).normalize();
        for (int k = 0; k < 4; k++) {
            Vec3 spread = across.scale((k - 1.5) * .13);
            Vec3 a = hand.add(spread.scale(.3));
            Vec3 b = a.add(dir.scale(.65)).add(spread.scale(.8)).add(bend.scale(.12));
            Vec3 c = b.add(dir.scale(.6)).add(spread.scale(.5)).add(bend.scale(.3));
            Vec3 d = c.add(dir.scale(.4)).add(spread.scale(.2)).add(bend.scale(.42));
            tube(a, b, .022, .018, 1);
            tube(b, c, .018, .011, 1);
            tube(c, d, .011, .001, 1);
        }
    }

    private void leg(int s, int action, float t, float age, float flap) {
        Vec3 dir = v(s * .07, -1, Math.sin(age * .06 + s) * .08 + (s > 0 ? .06 : -.04));
        boolean right = s < 0;
        if (flap < 10) dir = v(s * .1, -.8, -.6);
        if (action == Reaper.DIVE) dir = right ? (t >= 16 && blows == 0 ? v(0, -.55, 1) : v(0, -.3, -.8)) : v(s * .2, -.9, -.4);
        if (action == Reaper.ROUNDHOUSE && right) dir = blows > 0 && blow < 8 ? v(-1, .05, .15) : v(-.35, -.55, -.8);
        // every fourth blow of the barrage is a kick
        if (action == Reaper.BARRAGE && right && blows % 4 == 3 && blow < 3) dir = v(.05, -.1, 1);
        dir = dir.normalize();
        Vec3 hip = v(s * .095, .9, 0), knee = hip.add(dir.scale(.45)), foot = hip.add(dir.scale(.9));
        if (!glow) {
            tube(hip, knee, .095, .055, 1);
            tube(knee, foot, .055, .03, 1);
            tube(foot, foot.add(v(0, -.02, .12)), .034, .012, .7);
        } else {
            tube(hip.add(dir.scale(.62)), hip.add(dir.scale(.66)), .05, .048, 1);
            tube(foot, foot.add(v(0, -.02, .13)), .04, .016, .7);
        }
    }

    /** One pair of bird wings. lift raises or lowers the pair, size scales it. */
    private void wing(float age, float flap, double lift, double size, double drop) {
        double beat; // one great beat for a dash, a slow breath otherwise
        if (flap < 4) beat = .9 * flap / 4;
        else if (flap < 8) beat = .9 - 1.75 * (flap - 4) / 4;
        else if (flap < 16) beat = -.85 * (1 - (flap - 8) / 8);
        else beat = Math.sin(age * .11 - lift) * .16;
        for (int s = -1; s <= 1; s += 2) {
            Vec3 root = v(s * .09, 1.34 + drop, -.13);
            double inner = lift + beat * .8, outer = lift + beat * 1.25;
            Vec3 elbow = root.add(turned(s, .75 * size, .42 * size, -.16, inner));
            Vec3 wrist = elbow.add(turned(s, .85 * size, .22 * size, -.08, outer));
            Vec3 tip = wrist.add(turned(s, .65 * size, -.2 * size, -.06, outer));
            if (!glow) {
                tube(root, elbow, .065 * size, .045 * size, 1);
                tube(elbow, wrist, .045 * size, .032 * size, 1);
                tube(wrist, tip, .032 * size, .006, 1);
            }
            Vec3 down = turned(s, .12, -1, -.1, inner * .6).normalize();
            // flight feathers along the arm
            for (int k = 0; k < 16; k++) {
                double p = k / 15.0;
                Vec3 base = p < .45 ? mix(root, elbow, p / .45) : mix(elbow, wrist, (p - .45) / .55);
                feather(base.add(v(0, 0, -.004 * k)), down.add(v(s * p * .3, 0, -.05)).normalize(),
                        (.55 + .55 * p) * size, .085 * size);
            }
            // long primaries fanning out from the hand
            for (int k = 0; k < 12; k++) {
                double p = k / 11.0;
                Vec3 base = mix(wrist, tip, p);
                Vec3 out2 = turned(s, .12 + p * 1.0, -1 + p * .85, -.1, outer * .7).normalize();
                feather(base.add(v(0, 0, -.07 - .004 * k)), out2, (1.25 + .45 * Math.sin(p * Math.PI * .8)) * size, .08 * size);
            }
            if (glow) continue;
            // two rows of short coverts that round off the leading edge
            for (int row = 0; row < 2; row++)
                for (int k = 0; k < 20; k++) {
                    double p = k / 19.0;
                    Vec3 base = p < .33 ? mix(root, elbow, p / .33)
                            : p < .7 ? mix(elbow, wrist, (p - .33) / .37) : mix(wrist, tip, (p - .7) / .3);
                    feather(base.add(v(0, -.02 * row, .02 + .012 * row)), down.add(v(s * p * .5, 0, 0)).normalize(),
                            (row == 0 ? .26 : .44) * size, .065 * size);
                }
        }
    }

    private static Vec3 turned(int s, double x, double y, double z, double angle) {
        double c = Math.cos(angle), n = Math.sin(angle);
        return new Vec3(s * (x * c - y * n), x * n + y * c, z);
    }

    /** A leaf-shaped blade with a rounded point; in the second form its end burns pink. */
    private void feather(Vec3 base, Vec3 dir, double length, double width) {
        Vec3 side = dir.cross(v(0, 0, 1));
        side = side.lengthSqr() < 1e-4 ? v(1, 0, 0) : side.normalize().scale(width / 2);
        Vec3 mid = base.add(dir.scale(length * .45)), near = base.add(dir.scale(length * .8));
        Vec3 end = base.add(dir.scale(length)).add(v(0, 0, -.03));
        if (!glow) {
            quad(base, mid.add(side), mid, mid.subtract(side), 255);
            quad(mid.add(side), near.add(side.scale(.7)), near.subtract(side.scale(.7)), mid.subtract(side), 255);
            quad(near.add(side.scale(.7)), end, end, near.subtract(side.scale(.7)), 255);
        } else {
            Vec3 lift = v(0, 0, .002);
            quad(near.add(side.scale(.6)).add(lift), end.add(lift), end.add(lift), near.subtract(side.scale(.6)).add(lift), 210);
            quad(mid.add(side.scale(.08)).add(lift), end.add(lift), end.add(lift), mid.subtract(side.scale(.08)).add(lift), 140);
        }
    }

    /** A tapered round piece from a to b; flat squashes it front to back. */
    private void tube(Vec3 a, Vec3 b, double ra, double rb, double flat) {
        Vec3 d = b.subtract(a);
        if (d.lengthSqr() < 1e-8) return;
        d = d.normalize();
        Vec3 u = d.cross(v(0, 0, 1));
        u = u.lengthSqr() < 1e-3 ? v(1, 0, 0) : u.normalize();
        Vec3 w = d.cross(u).normalize();
        int sides = 10;
        for (int i = 0; i < sides; i++) {
            double a0 = Math.PI * 2 * i / sides, a1 = Math.PI * 2 * (i + 1) / sides;
            Vec3 n0 = u.scale(Math.cos(a0)).add(w.scale(Math.sin(a0) * flat));
            Vec3 n1 = u.scale(Math.cos(a1)).add(w.scale(Math.sin(a1) * flat));
            quad(a.add(n0.scale(ra)), a.add(n1.scale(ra)), b.add(n1.scale(rb)), b.add(n0.scale(rb)), glow ? 230 : 255);
        }
    }

    private void quad(Vec3 a, Vec3 b, Vec3 c, Vec3 d, int alpha) {
        vertex(a, alpha);
        vertex(b, alpha);
        vertex(c, alpha);
        vertex(d, alpha);
    }

    private void vertex(Vec3 p, int alpha) {
        out.addVertex(pose, (float) p.x, (float) p.y, (float) p.z)
                .setColor(glow ? 255 : 0, glow ? 55 : 0, glow ? 165 : 0, alpha)
                .setUv(.5f, .5f).setOverlay(OverlayTexture.NO_OVERLAY).setLight(glow ? 15728880 : 0)
                .setNormal(pose, 0, 1, 0);
    }

    private static Vec3 v(double x, double y, double z) { return new Vec3(x, y, z); }

    private static Vec3 mix(Vec3 a, Vec3 b, double p) { return a.lerp(b, p); }
}
