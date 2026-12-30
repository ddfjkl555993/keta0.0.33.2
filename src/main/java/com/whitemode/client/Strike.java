package com.whitemode.client;

import com.whitemode.Net;
import net.minecraft.client.Minecraft;
import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

/**
 * Attacks that move the body: the sliding slash (A, D), the lunging stab (W), and the back step (S),
 * which may be followed within half a second by a return blow in any direction.
 */
final class Strike {
    private static final int NONE = 0, SLIDE = 1, LUNGE = 2, DODGE = 3, RETURN = 4;
    private static final double SLIDE_DISTANCE = 45, LUNGE_DISTANCE = 75, DODGE_DISTANCE = 50;
    private static int window;
    private static boolean follow;
    private static Vec3 origin = Vec3.ZERO;
    private static int kind, age, lungeCooldown;
    private static boolean used;
    private static net.minecraft.world.entity.LivingEntity prey;
    private static double travelled;
    private static Vec3 dir = Vec3.ZERO;

    static boolean active() { return kind != NONE; }

    /** Rock cannot hold the body while attacking, or in the half second after a back step. */
    static boolean phasing() { return kind != NONE || window > 0; }

    /** True while the current press of the attack button belongs to a moving attack. */
    static boolean used() { return used; }

    static boolean moving(Minecraft mc) {
        var o = mc.options;
        return o.keyUp.isDown() || o.keyDown.isDown() || o.keyLeft.isDown() || o.keyRight.isDown();
    }

    private static int forward(Minecraft mc) {
        return (mc.options.keyUp.isDown() ? 1 : 0) - (mc.options.keyDown.isDown() ? 1 : 0);
    }

    private static int strafe(Minecraft mc) {
        return (mc.options.keyRight.isDown() ? 1 : 0) - (mc.options.keyLeft.isDown() ? 1 : 0);
    }

    private static Vec3 direction(int f, int s) {
        return Flight.axis(Flight.ORIENT, 0, 0, 1).scale(f)
                .add(Flight.axis(Flight.ORIENT, -1, 0, 0).scale(s)).normalize();
    }

    /** The attack button went down while a movement key was held. */
    static void press(Minecraft mc) {
        used = true;
        int f = forward(mc), s = strafe(mc);
        if (window > 0 && kind != RETURN) { // the return blow: the held keys say where the enemy goes
            if (f == 0 && s == 0) return;
            window = 0;
            follow = true;
            prey = pick(mc);
            send(Net.DODGE_FOLLOW, throwWay(f, s));
            if (kind != DODGE) {
                kind = RETURN;
                age = 0;
            }
            return;
        }
        if (s == 0 && f < 0) { // step back out of reach, straight and level
            kind = DODGE;
            follow = false;
            origin = mc.player.position();
            dir = Vec3.directionFromRotation(0, mc.player.getYRot()).scale(-1);
            travelled = 0;
            age = 0;
            window = 12; // 0.5 s after the two ticks of the step itself
            send(Net.DODGE_START, dir);
        } else if (s != 0) {
            window = 0;
            kind = SLIDE;
            dir = direction(f, s);
            travelled = 0;
            age = 0;
            send(Net.ORIENT, Flight.axis(Flight.ORIENT, 0, 1, 0)); // which way is up for the body right now
            send(Net.SLIDE_START, dir);
        } else if (f > 0 && kind != LUNGE && lungeCooldown == 0) {
            window = 0;
            kind = LUNGE;
            dir = aim(mc, LUNGE_DISTANCE);
            travelled = 0;
            age = 0;
            lungeCooldown = 10; // 0.5 s
            send(Net.LUNGE, dir);
        }
    }

    /** Where the return blow throws: left and right as seen on screen, up and down. */
    private static Vec3 throwWay(int f, int s) {
        Vec3 side = Flight.axis(Flight.ORIENT, -1, 0, 0);
        side = new Vec3(side.x, 0, side.z).normalize().scale(s);
        return side.add(0, Flight.upsideDown() ? -f : f, 0).normalize();
    }

    /** The creature nearest the red dot, within 30 blocks of where the step began. */
    private static net.minecraft.world.entity.LivingEntity pick(Minecraft mc) {
        var camera = mc.gameRenderer.getMainCamera();
        var l = camera.getLookVector();
        Vec3 eye = camera.getPosition(), look = new Vec3(l.x(), l.y(), l.z()).normalize();
        Vec3 locked = BossLock.point();
        if (locked != null) look = locked.subtract(eye).normalize();
        net.minecraft.world.entity.LivingEntity best = null;
        double closest = .5; // within 60 degrees of the dot
        for (var e : mc.level.entitiesForRendering()) {
            if (!(e instanceof net.minecraft.world.entity.LivingEntity living) || e == mc.player || !living.isAlive()
                    || e.isSpectator() || e instanceof net.minecraft.world.entity.decoration.ArmorStand
                    || e.position().distanceTo(origin) > 30) continue;
            double dot = e.getBoundingBox().getCenter().subtract(eye).normalize().dot(look);
            if (dot > closest) {
                closest = dot;
                best = living;
            }
        }
        return best;
    }

    /** Once per client tick. */
    static void tick(Minecraft mc, boolean attackDown) {
        if (lungeCooldown > 0) lungeCooldown--;
        if (window > 0) window--;
        if (!attackDown) used = false;
    }

    static void reset() { kind = NONE; used = follow = false; prey = null; lungeCooldown = window = 0; }

    static void stop(LocalPlayer p) {
        if (kind == NONE) return;
        follow = false;
        kind = NONE;
        p.setDeltaMovement(Vec3.ZERO);
    }

    /** Right before the local player moves. Returns true while this attack is steering. */
    static boolean move(Minecraft mc) {
        if (kind == NONE) return false;
        LocalPlayer p = mc.player;
        if (kind == DODGE && travelled >= DODGE_DISTANCE) {
            if (!follow) {
                stop(p);
                return false;
            }
            kind = RETURN;
            age = 0;
        }
        if (kind == RETURN) { // fly straight at the enemy and strike it there; without one, just come back
            boolean chase = prey != null && prey.isAlive() && prey.position().distanceTo(origin) <= 34;
            Vec3 goal = origin;
            if (chase) {
                Vec3 to = prey.position().subtract(p.position());
                // stop just short of its body
                double keep = prey.getBbWidth() / 2 + 1.2;
                goal = to.length() <= keep ? p.position() : prey.position().subtract(to.normalize().scale(keep));
            }
            Vec3 gap = goal.subtract(p.position());
            double far = gap.length();
            if (far < .8 || age++ > 14) {
                stop(p);
                if (chase) send(Net.DODGE_HIT, new Vec3(prey.getId(), 0, 0));
                prey = null;
                return false;
            }
            step(mc, gap.scale(1 / far), Math.min(28, far), Net.LUNGE_MOVE, 1.8);
            return true;
        }
        double speed;
        if (kind == DODGE) speed = Math.min(25, DODGE_DISTANCE - travelled);
        else if (kind == SLIDE) speed = Math.min(7.5, SLIDE_DISTANCE - travelled);
        else speed = age > 8 ? 0 : Math.min(12.5, LUNGE_DISTANCE - travelled);
        if (speed <= .01) {
            stop(p);
            return false;
        }
        travelled += speed;
        age++;
        step(mc, dir, speed, kind == SLIDE ? Net.SLIDE_MOVE : Net.LUNGE_MOVE, kind == LUNGE ? 3 : 1.8);
        return true;
    }

    private static void step(Minecraft mc, Vec3 way, double speed, int code, double clearance) {
        Vec3 v = way.scale(speed);
        send(code, v);
        mc.player.setDeltaMovement(v);
        Vec3 from = mc.player.position().add(0, 1, 0);
        for (int s = 0; s <= speed + 3; s += 2) Flight.clear(mc, from.add(way.scale(s)), clearance);
    }

    /** Direction from the eyes that ends on the red dot after this many blocks. */
    private static Vec3 aim(Minecraft mc, double range) {
        Vec3 eye = mc.player.getEyePosition(), look = mc.player.getLookAngle();
        Vec3 locked = BossLock.point();
        if (locked != null) return locked.subtract(eye).normalize();
        if (Flight.cameraMode != 3) return look;
        var camera = mc.gameRenderer.getMainCamera();
        var cl = camera.getLookVector();
        Vec3 from = camera.getPosition(), d = new Vec3(cl.x(), cl.y(), cl.z()).normalize();
        Vec3 m = from.subtract(eye);
        double b = m.dot(d), disc = b * b - (m.lengthSqr() - range * range);
        if (disc < 0) return look;
        return m.add(d.scale(Math.sqrt(disc) - b)).normalize();
    }

    private static void send(int code, Vec3 v) { PacketDistributor.sendToServer(new Net.Input(code, v)); }
}
