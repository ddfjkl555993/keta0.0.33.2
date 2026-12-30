package com.whitemode.client;

import com.whitemode.Net;
import net.minecraft.client.CameraType;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.core.BlockPos;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/** Creative-style flight, drifting dash, body animation and the fourth camera. */
public final class Flight {
    /** where the local player is looking */
    static final Quaternionf ORIENT = new Quaternionf();
    private static boolean active;
    private static float appliedYaw, appliedPitch;
    private static Vec3 lastUp = new Vec3(0, 1, 0);

    static double heading; // dash direction in degrees: 0 forward, 90 right, 180 back
    static int cameraMode;
    static double cameraDistance = 8;
    static int cameraSide = 1;

    public static boolean phasing(Object player) {
        return player == Minecraft.getInstance().player && Strike.phasing();
    }

    static void reset() { active = false; cameraMode = 0; Strike.reset(); }

    private static Quaternionf toeIn() {
        return new Quaternionf()
                .rotateY((float) Math.atan(cameraSide * cameraDistance * .42 / (40 + cameraDistance)))
                .rotateX((float) Math.atan(cameraDistance * .28 / (40 + cameraDistance)));
    }

    static Quaternionf fromAngles(float yaw, float pitch, float roll) {
        return new Quaternionf().rotationYXZ(-yaw * Mth.DEG_TO_RAD, pitch * Mth.DEG_TO_RAD, roll * Mth.DEG_TO_RAD);
    }

    /** {yaw, pitch, roll} in degrees */
    static float[] angles(Quaternionf q) {
        Vector3f e = q.getEulerAnglesYXZ(new Vector3f());
        return new float[]{-e.y * Mth.RAD_TO_DEG, e.x * Mth.RAD_TO_DEG, e.z * Mth.RAD_TO_DEG};
    }

    static Vec3 axis(Quaternionf q, float x, float y, float z) {
        Vector3f v = q.transform(new Vector3f(x, y, z));
        return new Vec3(v.x, v.y, v.z);
    }

    /** Follows changes made by someone else (teleports, the R skill). */
    private static void check(LocalPlayer p) {
        if (!active || Math.abs(Mth.wrapDegrees(p.getYRot() - appliedYaw)) > 1 || Math.abs(p.getXRot() - appliedPitch) > 1) {
            ORIENT.set(fromAngles(p.getYRot(), p.getXRot(), 0));
            appliedYaw = p.getYRot();
            appliedPitch = p.getXRot();
            active = true;
        }
    }

    private static void apply(LocalPlayer p) {
        float[] a = angles(ORIENT);
        float yaw = p.getYRot() + Mth.wrapDegrees(a[0] - p.getYRot());
        float pitch = Mth.clamp(a[1], -90, 90);
        p.setYRot(yaw);
        p.setXRot(pitch);
        p.yRotO = yaw;
        p.xRotO = pitch;
        p.yBob = p.yBobO = yaw;
        p.xBob = p.xBobO = pitch;
        appliedYaw = yaw;
        appliedPitch = pitch;
    }

    /** Called instead of the vanilla mouse look. */
    public static boolean turn(Entity entity, double yaw, double pitch) {
        Minecraft mc = Minecraft.getInstance();
        if (entity != mc.player || !ClientState.local().white) return false;
        if (ClientState.local().frozen) return true;
        check(mc.player);
        // turn around the view's own axes, so there is no limit in any direction
        ORIENT.rotateY((float) (-yaw * .15) * Mth.DEG_TO_RAD).rotateX((float) (pitch * .15) * Mth.DEG_TO_RAD).normalize();
        apply(mc.player);
        return true;
    }

    /** Right before the local player moves. */
    static void move(Minecraft mc, boolean dashing) {
        LocalPlayer p = mc.player;
        ClientState.Info i = ClientState.local();
        check(p);
        p.getAbilities().flying = true; // white mode never walks
        p.getAbilities().setFlyingSpeed(.15f);
        p.setSprinting(false);
        p.fallDistance = 0;

        boolean input = mc.screen == null && !i.frozen;
        if (dashing || !input) Strike.stop(p);
        if (Strike.move(mc)) {
            limits(p, i, 0);
            return;
        }
        if (dashing) {
            int forward = !input ? 0 : (mc.options.keyUp.isDown() ? 1 : 0) - (mc.options.keyDown.isDown() ? 1 : 0);
            int strafe = !input ? 0 : (mc.options.keyRight.isDown() ? 1 : 0) - (mc.options.keyLeft.isDown() ? 1 : 0);
            dash(mc, forward, strafe, axis(ORIENT, 0, 0, 1), axis(ORIENT, -1, 0, 0));
        } else if (i.stabAge < 45 || i.frozen) {
            p.setDeltaMovement(Vec3.ZERO); // held still; otherwise walking, falling and flying are vanilla's
        }
        // how far up or down creative flight is about to add this tick
        double lift = !dashing && input && i.stabAge >= 45 && p.getAbilities().flying
                ? ((mc.options.keyJump.isDown() ? 1 : 0) - (mc.options.keyShift.isDown() ? 1 : 0))
                        * p.getAbilities().getFlyingSpeed() * 3 : 0;
        limits(p, i, lift);
    }

    private static void dash(Minecraft mc, int forward, int strafe, Vec3 look, Vec3 right) {
        if (forward != 0 || strafe != 0) {
            double target = Math.toDegrees(Math.atan2(strafe, forward));
            double diff = Mth.wrapDegrees(target - heading);
            // drift towards the new direction; the opposite direction is ignored
            if (Math.abs(diff) <= 150) heading += Mth.clamp(diff, -4.5, 4.5);
        }
        double rad = Math.toRadians(heading);
        Vec3 dir = look.scale(Math.cos(rad)).add(right.scale(Math.sin(rad))).normalize();
        PacketDistributor.sendToServer(new Net.Input(Net.DASH_DIR, dir));
        mc.player.setForcedPose(Pose.STANDING);
        mc.player.setDeltaMovement(dir.scale(11.7)); // 3.5 x the fastest elytra dive
        Vec3 from = mc.player.position().add(0, 1, 0);
        for (int s = -2; s <= 26; s += 2) clear(mc, from.add(dir.scale(s)), 3.2);
        if (mc.player.horizontalCollision || mc.player.verticalCollision) clear(mc, from, 5);
    }

    /** Looking "over the top": left and right are mirrored for ordinary walking. */
    static boolean upsideDown() { return active && axis(ORIENT, 0, 1, 0).y < 0; }

    static void clear(Minecraft mc, Vec3 c, double r) {
        for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(c.x - r, c.y - r, c.z - r),
                BlockPos.containing(c.x + r, c.y + r, c.z + r))) {
            if (Vec3.atCenterOf(pos).distanceTo(c) <= r + .7 && !mc.level.getBlockState(pos).isAir())
                mc.level.setBlock(pos.immutable(), Blocks.AIR.defaultBlockState(), 18);
        }
    }

    /** The white floor, and the two places with no way back. */
    private static void limits(LocalPlayer p, ClientState.Info i, double lift) {
        if (p.level().dimension() != net.minecraft.world.level.Level.OVERWORLD) return;
        Vec3 v = p.getDeltaMovement();
        double y = p.getY(), next = y + v.y + lift, floor = p.level().getMinBuildHeight() - 30;
        if (i.zone == 1 && next < 10000) {
            p.setPos(p.getX(), Math.max(y, 10000), p.getZ());
            hold(p, v, 10000 - p.getY(), lift);
        } else if (i.zone == 2 && next > -11000) {
            p.setPos(p.getX(), Math.min(y, -11000), p.getZ());
            p.setDeltaMovement(v.x, -11000 - p.getY() - lift, v.z);
        } else if (y >= floor - .01 && next < floor
                && !(i.floorBroken && Math.hypot(p.getX() - i.floorPos.x, p.getZ() - i.floorPos.z) < 30)) {
            // the white glass holds until it is broken, and then only the hole lets you through
            hold(p, v, floor - y, lift);
        }
    }

    /** Come to rest exactly on an unseen floor, and be able to walk and jump there. */
    private static void hold(LocalPlayer p, Vec3 v, double gap, double lift) {
        p.setDeltaMovement(v.x, gap - lift, v.z);
        if (!p.getAbilities().flying) p.setOnGround(true);
    }

    /** Once per tick for every player: where the body points and how it moves. */
    static void animate(Player p, ClientState.Info i) {
        Quaternionf look = new Quaternionf();
        if (p == Minecraft.getInstance().player && active) {
            look.set(ORIENT);
            Vec3 up = axis(ORIENT, 0, 1, 0);
            if (up.distanceTo(lastUp) > .02) {
                lastUp = up;
                PacketDistributor.sendToServer(new Net.Input(Net.ORIENT, up));
            }
        } else {
            look.set(fromAngles(p.getYHeadRot(), p.getXRot(), 0));
            if (i.up != null) { // apply the roll the other player sent
                Vec3 flat = axis(look, 0, 1, 0), side = axis(look, 1, 0, 0);
                look.rotateZ((float) Math.atan2(-i.up.dot(side), i.up.dot(flat)));
            }
        }
        i.look.set(look);
        i.bodyOld.set(i.body);
        i.forwardOld = i.forward;
        i.strafeOld = i.strafe;
        i.dashOld = i.dashAmount;

        boolean grounded = false; // white players float even when touching the ground
        Vec3 moved = grounded ? Vec3.ZERO : p.position().subtract(p.xo, p.yo, p.zo); // no leaning while walking
        Vector3f local = i.body.conjugate(new Quaternionf())
                .transform(new Vector3f((float) moved.x, (float) moved.y, (float) moved.z));
        i.forward += (Mth.clamp(local.z / 1.2f, -1, 1) - i.forward) * .2f;
        i.strafe += (Mth.clamp(-local.x / 1.2f, -1, 1) - i.strafe) * .2f;
        i.dashAmount += ((i.dashing ? 1 : 0) - i.dashAmount) * .35f;

        // the body lags behind the head: it only starts turning beyond 45 degrees
        // the body follows the view all the way round; on foot it stays upright
        Quaternionf aim = grounded ? fromAngles(angles(look)[0], 0, 0) : look;
        float dot = Math.abs(i.body.x * aim.x + i.body.y * aim.y + i.body.z * aim.z + i.body.w * aim.w);
        double angle = Math.toDegrees(2 * Math.acos(Math.min(1, dot)));
        boolean busy = i.dashing || moved.lengthSqr() > .04 || i.action != Net.IDLE;
        double dead = busy ? 4 : 45;
        if (angle > dead) i.body.slerp(aim, (float) ((angle - dead) / angle * (busy ? .35 : .25)));
    }

    /** Body rotation for drawing: follows the view and leans 60 degrees into a dash. */
    static Quaternionf bodyRotation(ClientState.Info i, float partial) {
        Quaternionf q = new Quaternionf(i.bodyOld).slerp(i.body, partial);
        float f = Mth.lerp(partial, i.forwardOld, i.forward), s = Mth.lerp(partial, i.strafeOld, i.strafe);
        float dash = Mth.lerp(partial, i.dashOld, i.dashAmount);
        float length = Mth.sqrt(f * f + s * s);
        float ax = f, az = s;
        if (length < .05f) { ax = dash > .05f ? 1 : 0; az = 0; }
        if (ax != 0 || az != 0) {
            float n = Mth.sqrt(ax * ax + az * az);
            float degrees = 60 * dash + 16 * Math.min(1, length) * (1 - dash);
            q.mul(new Quaternionf().rotationAxis(degrees * Mth.DEG_TO_RAD, ax / n, 0, az / n));
        }
        return q;
    }

    public static Quaternionf bodyRotationFor(ClientState.Info i, float partial) { return bodyRotation(i, partial); }

    // ---- camera ----
    static void cycleCamera(Minecraft mc) {
        cameraMode = (cameraMode + 1) % 4;
        mc.options.setCameraType(cameraMode == 0 ? CameraType.FIRST_PERSON
                : cameraMode == 2 ? CameraType.THIRD_PERSON_FRONT : CameraType.THIRD_PERSON_BACK);
    }

    /** Rotation the camera should use, or null for vanilla. */
    static Quaternionf cameraRotation(Minecraft mc) {
        if (!active || mc.player == null || mc.getCameraEntity() != mc.player || !ClientState.local().white) return null;
        Quaternionf q = new Quaternionf(ORIENT);
        if (cameraMode == 3) { // turn in slightly so the crosshair still marks where attacks go
            q.mul(toeIn());
        }
        return q;
    }

    public static Vec3 shoulderCamera(Entity entity, float partial) {
        Minecraft mc = Minecraft.getInstance();
        if (cameraMode != 3 || !active || entity != mc.player || !ClientState.local().white
                || mc.options.getCameraType() != CameraType.THIRD_PERSON_BACK) return null;
        return entity.getEyePosition(partial)
                .subtract(axis(ORIENT, 0, 0, 1).scale(cameraDistance))
                .add(axis(ORIENT, -1, 0, 0).scale(cameraSide * cameraDistance * .42))
                .add(axis(ORIENT, 0, 1, 0).scale(cameraDistance * .28));
    }
}
