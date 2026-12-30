package com.whitemode.client;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import com.whitemode.Net;
import com.whitemode.WhiteMode;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.BlockEntityWithoutLevelRenderer;
import net.minecraft.client.renderer.MultiBufferSource;
import net.minecraft.client.renderer.RenderType;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/** The sword is real 3D geometry built here: grip at (0,0,0), blade along +Y. */
public class SwordRenderer extends BlockEntityWithoutLevelRenderer {
    static final float TIP = 2.6f;
    private static final ResourceLocation WHITE =
            ResourceLocation.fromNamespaceAndPath(WhiteMode.ID, "textures/misc/white.png");

    public SwordRenderer() {
        super(Minecraft.getInstance().getBlockEntityRenderDispatcher(), Minecraft.getInstance().getEntityModels());
    }

    static boolean aiming(ClientState.Info i) { return i.action == Net.AIM || i.action == Net.R_LOCK; }

    /** set by the first person hand transform when it has already placed the sword */
    static boolean handPosed;

    @Override
    public void renderByItem(ItemStack stack, ItemDisplayContext ctx, PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        pose.pushPose();
        pose.translate(.5f, .5f, .5f);
        switch (ctx) {
            case FIRST_PERSON_LEFT_HAND, FIRST_PERSON_RIGHT_HAND -> {
                if (!handPosed) {
                    pose.translate(0, .1f, 0);
                    pose.mulPose(Axis.XP.rotationDegrees(-30));
                    pose.mulPose(Axis.ZP.rotationDegrees(8));
                    pose.scale(.45f, .45f, .45f);
                }
            }
            case THIRD_PERSON_LEFT_HAND, THIRD_PERSON_RIGHT_HAND -> {
                var who = ClientState.rendering != null ? ClientState.rendering : Minecraft.getInstance().player;
                if (who != null) {
                    ClientState.Info i = ClientState.get(who.getUUID());
                    if (aiming(i) || i.swingAge < 6 || i.stabAge < 45)
                        pose.mulPose(Axis.XP.rotationDegrees(-90)); // continue straight out of the raised arm
                    else if (i.dashing) // blade down along the right leg, tip slightly forward
                        pose.mulPose(Axis.XP.rotationDegrees(-70));
                    else if (i.parryAge < 8)
                        pose.mulPose(Axis.ZP.rotationDegrees(90));
                    else if (i.action == Net.GUARD && i.guardAnim == 0)
                        pose.mulPose(Axis.ZP.rotationDegrees(55)); // across the body
                    else if (i.guardAnim > 0) {
                        // turn the blade to suit each guard
                        switch (i.guardPose()) {
                            case 1, 3, 8, 9 -> pose.mulPose(Axis.ZP.rotationDegrees(90)); // held across
                            case 5, 11 -> pose.mulPose(Axis.ZP.rotationDegrees(90));
                            case 6, 10 -> pose.mulPose(Axis.XP.rotationDegrees(80));
                            case 7 -> pose.mulPose(Axis.XP.rotationDegrees(i.guardAnim * 45));
                            default -> { }
                        }
                    }
                }
                pose.scale(.75f, .75f, .75f);
            }
            case GUI -> {
                pose.mulPose(Axis.ZP.rotationDegrees(-45));
                pose.scale(.4f, .4f, .4f);
                pose.translate(0, -1.12f, 0);
            }
            default -> pose.scale(.35f, .35f, .35f);
        }
        draw(pose, buffers, light, overlay);
        pose.popPose();
    }

    private static void draw(PoseStack pose, MultiBufferSource buffers, int light, int overlay) {
        VertexConsumer glass = buffers.getBuffer(RenderType.entityTranslucent(WHITE));
        PoseStack.Pose p = pose.last();
        float time = (System.currentTimeMillis() % 100000L) / 1000f;
        // the outline of one half of the blade: height and half width
        float[] ys = {.30f, .46f, .62f, 1.45f, 1.98f, 2.10f, 2.24f};
        float[] half = {.070f, .135f, .092f, .082f, .100f, .128f, .082f};
        for (int side = -1; side <= 1; side += 2) {
            float ridge = .038f * side;
            for (int i = 0; i + 1 < ys.length; i++) {
                for (int edge = -1; edge <= 1; edge += 2) {
                    // one face of each facet is clearer than the other, which gives a cut crystal look
                    int a = (i + (edge + 1) / 2 + (side + 1) / 2) % 2 == 0 ? 150 : 90;
                    quad(glass, p, light, overlay, 222, 242, 255, a,
                            0, ys[i], ridge, edge * half[i], ys[i], 0, edge * half[i + 1], ys[i + 1], 0, 0, ys[i + 1], ridge);
                }
            }
            tri(glass, p, light, overlay, 140, -half[6], 2.24f, 0, 0, 2.24f, ridge, 0, TIP, 0);
            tri(glass, p, light, overlay, 190, half[6], 2.24f, 0, 0, 2.24f, ridge, 0, TIP, 0);
        }
        // silver cutting edges following the outline exactly
        for (int s = -1; s <= 1; s += 2) {
            for (int i = 0; i + 1 < ys.length; i++)
                quad(glass, p, light, overlay, 255, 255, 255, 245,
                        s * half[i], ys[i], 0, s * half[i + 1], ys[i + 1], 0,
                        s * (half[i + 1] - .016f), ys[i + 1], .008f, s * (half[i] - .016f), ys[i], .008f);
            quad(glass, p, light, overlay, 255, 255, 255, 245,
                    s * half[6], 2.24f, 0, 0, TIP, 0, 0, TIP - .055f, .008f, s * (half[6] - .022f), 2.24f, .008f);
        }
        // swept guard: two long thin crescents and a short pair below them
        for (int s = -1; s <= 1; s += 2) {
            quad(glass, p, light, overlay, 245, 250, 255, 250,
                    s * .03f, .20f, 0, s * .26f, .29f, 0, s * .46f, .56f, 0, s * .21f, .36f, 0);
            tri(glass, p, light, overlay, 230, s * .21f, .36f, 0, s * .46f, .56f, 0, s * .06f, .31f, 0);
            tri(glass, p, light, overlay, 200, s * .03f, .18f, .012f, s * .30f, .08f, 0, s * .09f, .25f, .012f);
            // two shards that hover beside the blade without touching it
            float lift = .025f * (float) Math.sin(time * 2.2f + s);
            tri(glass, p, light, overlay, 170, s * .20f, .60f + lift, 0, s * .30f, .78f + lift, 0, s * .17f, 1.14f + lift, 0);
            tri(glass, p, light, overlay, 120, s * .23f, 1.20f - lift, 0, s * .27f, 1.32f - lift, 0, s * .19f, 1.56f - lift, 0);
        }
        // wrapped grip with silver bands, ending in a crystal point
        box(glass, p, light, overlay, 52, 58, 70, 255, .03f, -.40f, .15f);
        for (float y = -.40f; y < .14f; y += .105f) box(glass, p, light, overlay, 232, 242, 255, 255, .036f, y, y + .022f);
        octahedron(glass, p, overlay, .055f, -.47f, 225, 242, 255, 220);
        // the glowing heart of the sword
        VertexConsumer glow = buffers.getBuffer(RenderType.entityTranslucentEmissive(WHITE));
        // a line of light running up the middle of the blade
        for (int side = -1; side <= 1; side += 2)
            quad(glow, p, 15728880, overlay, 215, 238, 255, 210,
                    -.012f, .34f, .041f * side, .012f, .34f, .041f * side, .002f, 2.3f, .041f * side, -.002f, 2.3f, .041f * side);
        octahedron(glow, p, overlay, .062f, .22f, 255, 20, 30, 255);
        float pulse = .095f + .012f * (float) Math.sin(time * 6.6f);
        octahedron(glow, p, overlay, pulse, .22f, 255, 40, 40, 80);
        // a thin halo turning around the orb
        for (int k = 0; k < 16; k++) {
            double a0 = time * 1.4 + k * Math.PI / 8, a1 = a0 + Math.PI / 8 * .75;
            float x0 = (float) Math.cos(a0), z0 = (float) Math.sin(a0), x1 = (float) Math.cos(a1), z1 = (float) Math.sin(a1);
            quad(glow, p, 15728880, overlay, 235, 248, 255, 220,
                    x0 * .14f, .22f + x0 * .03f, z0 * .14f, x1 * .14f, .22f + x1 * .03f, z1 * .14f,
                    x1 * .155f, .22f + x1 * .033f, z1 * .155f, x0 * .155f, .22f + x0 * .033f, z0 * .155f);
        }
    }

    private static void vertex(VertexConsumer v, PoseStack.Pose p, int light, int overlay, int r, int g, int b, int a, float x, float y, float z) {
        v.addVertex(p, x, y, z).setColor(r, g, b, a).setUv(.5f, .5f).setOverlay(overlay).setLight(light).setNormal(p, 0, 1, 0);
    }

    private static void quad(VertexConsumer v, PoseStack.Pose p, int light, int overlay, int r, int g, int b, int a, float... c) {
        for (int i = 0; i < 4; i++) vertex(v, p, light, overlay, r, g, b, a, c[i * 3], c[i * 3 + 1], c[i * 3 + 2]);
    }

    private static void tri(VertexConsumer v, PoseStack.Pose p, int light, int overlay, int a,
                            float x1, float y1, float z1, float x2, float y2, float z2, float x3, float y3, float z3) {
        quad(v, p, light, overlay, 232, 248, 255, a, x1, y1, z1, x2, y2, z2, x3, y3, z3, x3, y3, z3);
    }

    private static void box(VertexConsumer v, PoseStack.Pose p, int light, int overlay, int r, int g, int b, int a, float h, float y0, float y1) {
        float[][] c = {{-h, -h}, {h, -h}, {h, h}, {-h, h}};
        for (int i = 0; i < 4; i++) {
            float[] m = c[i], n = c[(i + 1) % 4];
            quad(v, p, light, overlay, r, g, b, a, m[0], y0, m[1], n[0], y0, n[1], n[0], y1, n[1], m[0], y1, m[1]);
        }
    }

    private static void octahedron(VertexConsumer v, PoseStack.Pose p, int overlay, float s, float y, int r, int g, int b, int a) {
        float[][] c = {{s, 0}, {0, s}, {-s, 0}, {0, -s}};
        for (int i = 0; i < 4; i++) {
            float[] m = c[i], n = c[(i + 1) % 4];
            for (int d = -1; d <= 1; d += 2)
                quad(v, p, 15728880, overlay, r, g, b, a, m[0], y, m[1], n[0], y, n[1], 0, y + d * s, 0, 0, y + d * s, 0);
        }
    }
}
