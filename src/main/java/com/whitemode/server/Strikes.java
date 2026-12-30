package com.whitemode.server;

import com.whitemode.Config;
import com.whitemode.Net;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;

import java.util.List;

/** Server side of the sliding slash and the lunging stab. The client moves the body; this cuts. */
final class Strikes {
    // half widths: what is drawn is exactly what is destroyed and what gets hurt
    private static final double BLADE_REACH = 20, THICK = 1.25, LUNGE_RADIUS = 4;

    private static void phase(ServerPlayer p, int ticks) {
        long until = p.serverLevel().getGameTime() + ticks;
        if (until > p.getPersistentData().getLong("whitemodePhase")) p.getPersistentData().putLong("whitemodePhase", until);
    }

    /** Safety net: a back step that ended inside something unbreakable returns to where it began. */
    static void unstick(ServerPlayer p, Session s) {
        if (s.dodgeOrigin == null || p.serverLevel().getGameTime() != s.dodgeTime + 30) return;
        if (!p.serverLevel().noCollision(p)) p.teleportTo(s.dodgeOrigin.x, s.dodgeOrigin.y, s.dodgeOrigin.z);
    }

    static void slideStart(ServerPlayer p, Session s, Vec3 way) {
        if (s.rHeld || s.dashing || way.lengthSqr() < .5 || way.lengthSqr() > 1.5) return;
        s.slashed.clear();
        phase(p, 12);
        Vec3 look = p.getLookAngle(), flat = look.subtract(s.up.scale(look.dot(s.up)));
        s.swipe = flat.lengthSqr() < 1e-4 ? look : flat.normalize(); // the slash covers the front
        Vec3 at = p.position().add(0, 1, 0);
        // one long blade swept across the front while the body slides
        Skills.fx(p, Net.FX_BLADE, at, List.of(way.normalize(), s.up, s.swipe), (float) BLADE_REACH);
        Skills.sound(p.serverLevel(), at, SoundEvents.PLAYER_ATTACK_SWEEP, 3f, .5f);
        Skills.sound(p.serverLevel(), at, SoundEvents.LIGHTNING_BOLT_THUNDER, 1.6f, 1.6f);
    }

    static void slide(ServerPlayer p, Session s, Vec3 v) {
        if (s.rHeld || s.dashing || v.lengthSqr() > 16 * 16 || v.lengthSqr() < 1e-4) return;
        p.setDeltaMovement(v); // lets the vanilla speed check accept it
        p.noPhysics = true;
        phase(p, 4);
        p.fallDistance = 0;
        Vec3 from = p.position().add(0, 1, 0), to = from.add(v);
        if (Config.DESTROY_BLOCKS.get()) {
            BlockBreaker.capsule(p.serverLevel(), from, from.add(v.scale(2)), 1.8);
            BlockBreaker.blade(p.serverLevel(), from, to, s.up, BLADE_REACH, THICK, s.swipe);
        }
        cut(p, s, from, to, BLADE_REACH);
    }

    /** 300 damage to everything the flat of the blade passes; the same creature at most twice a second. */
    private static void cut(ServerPlayer p, Session s, Vec3 a, Vec3 b, double half) {
        long now = p.serverLevel().getGameTime();
        for (LivingEntity e : targets(p, a, b, half + 2)) {
            Vec3 rel = e.getBoundingBox().getCenter().subtract(nearest(a, b, e.getBoundingBox().getCenter()));
            double height = rel.dot(s.up);
            if (Math.abs(height) > THICK + e.getBbHeight() / 2
                    || rel.subtract(s.up.scale(height)).length() > half + e.getBbWidth() / 2
                    || rel.dot(s.swipe) < -.35 * half - e.getBbWidth()) continue;
            Long last = s.slashed.get(e.getId());
            if (last != null && now - last < 10) continue;
            s.slashed.put(e.getId(), now);
            Skills.hit(p, e, 300);
        }
    }

    static void lungeMove(ServerPlayer p, Vec3 v) {
        if (v.lengthSqr() > 30 * 30) return;
        p.noPhysics = true; // accept the movement even where the ground is still closing; reset next tick
        phase(p, 4);
        p.setDeltaMovement(v);
        p.fallDistance = 0;
        Vec3 from = p.position().add(0, 1, 0);
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.capsule(p.serverLevel(), from, from.add(v), 1.8);
    }

    /** A white streak with rings along it, left where the body went. */
    private static void trail(ServerPlayer p, Vec3 from, Vec3 to) {
        Vec3 d = to.subtract(from);
        double length = d.length();
        if (length < 1) return;
        d = d.scale(1 / length);
        Skills.fx(p, Net.FX_TRAIL, from.add(0, 1, 0), List.of(d, new Vec3(length, 0, 0)), 3);
        Skills.fx(p, Net.FX_DASH, from.add(0, 1, 0), List.of(d), 1);
    }

    static void dodgeStart(ServerPlayer p, Session s, Vec3 way) {
        s.dodgeOrigin = p.position();
        s.dodgeTime = p.serverLevel().getGameTime();
        phase(p, 30);
        s.followWay = null;
        s.dodgeWay = null;
        if (way.lengthSqr() > .5 && way.lengthSqr() < 1.5) {
            s.dodgeWay = way.normalize();
            trail(p, s.dodgeOrigin, s.dodgeOrigin.add(s.dodgeWay.scale(50)));
        }
        Skills.sound(p.serverLevel(), p.position(), SoundEvents.ENDER_DRAGON_FLAP, 2f, 1.8f);
    }

    /** Remembers which way the return blow will throw. */
    static void follow(ServerPlayer p, Session s, Vec3 way) {
        s.followWay = null;
        if (s.dodgeOrigin == null || way.lengthSqr() < .5 || way.lengthSqr() > 1.5) return;
        s.followWay = way.normalize();
        phase(p, 24);
        s.followTime = p.serverLevel().getGameTime();
        // the way back, from where the step ends
        Vec3 far = s.dodgeWay == null ? p.position() : s.dodgeOrigin.add(s.dodgeWay.scale(50));
        trail(p, far, s.dodgeOrigin);
        Skills.sound(p.serverLevel(), p.position(), SoundEvents.PLAYER_ATTACK_SWEEP, 3f, 1.4f);
        Skills.sound(p.serverLevel(), p.position(), SoundEvents.ENDER_DRAGON_FLAP, 3f, 1.4f);
    }

    /** The body has arrived: 300 damage, and the creature flies the chosen way from right there. */
    static void followHit(ServerPlayer p, Session s, int id) {
        Vec3 way = s.followWay, start = s.dodgeOrigin;
        s.followWay = null;
        s.dodgeOrigin = null;
        if (way == null || start == null || s.rHeld || p.serverLevel().getGameTime() - s.followTime > 60
                || !(p.serverLevel().getEntity(id) instanceof LivingEntity target) || target == p || !target.isAlive()
                || target.position().distanceTo(start) > 36 || target.distanceTo(p) > 8 + target.getBbWidth()) return;
        Vec3 c = target.getBoundingBox().getCenter(), at = p.position().add(0, 1, 0);
        Vec3 toward = c.subtract(at);
        toward = toward.lengthSqr() < 1e-4 ? p.getLookAngle() : toward.normalize();
        Skills.fx(p, Net.FX_CHOP, at, List.of(toward, way), 9);
        Skills.hit(p, target, 300);
        if (way.y < -.5) Waves.slam(p, target, way, 30); // stops where it meets the ground
        else Waves.hurl(p, target, way, 30);
        Skills.sound(p.serverLevel(), c, SoundEvents.PLAYER_ATTACK_SWEEP, 3f, .6f);
        Skills.sound(p.serverLevel(), c, SoundEvents.LIGHTNING_BOLT_IMPACT, 3f, 1f);
    }

    static void lunge(ServerPlayer p, Session s, Vec3 dir) {
        if (s.rHeld || s.dashing || s.lungeCd > 0 || dir.lengthSqr() < .5 || dir.lengthSqr() > 1.5) return;
        s.lungeCd = 9; // the client waits 10, one tick is slack for the network
        phase(p, 14);
        dir = dir.normalize();
        Vec3 o = p.getEyePosition(), end = o.add(dir.scale(75));
        // straight through whatever is in the way
        BlockBreaker.capsule(p.serverLevel(), o, end, LUNGE_RADIUS);
        for (LivingEntity e : targets(p, o, end, LUNGE_RADIUS + 2)) {
            Vec3 c = e.getBoundingBox().getCenter();
            if (c.distanceTo(nearest(o, end, c)) > LUNGE_RADIUS + e.getBbWidth() / 2) continue;
            Skills.hit(p, e, 700);
            Waves.blast(p, e, dir, 50, 4); // bursts 0.2 s later, then flies
        }
        Zones.attack(p, o, dir, 75);
        Skills.fx(p, Net.FX_LUNGE, o, List.of(dir), (float) LUNGE_RADIUS);
        Skills.sound(p.serverLevel(), o, SoundEvents.LIGHTNING_BOLT_IMPACT, 3f, .8f);
        Skills.sound(p.serverLevel(), o, SoundEvents.ENDER_DRAGON_FLAP, 3f, 1.4f);
    }

    private static List<LivingEntity> targets(ServerPlayer p, Vec3 a, Vec3 b, double grow) {
        return p.level().getEntitiesOfClass(LivingEntity.class, new AABB(a, b).inflate(grow),
                e -> e != p && e.isAlive() && !e.isSpectator()
                        && !(e instanceof net.minecraft.world.entity.decoration.ArmorStand));
    }

    private static Vec3 nearest(Vec3 a, Vec3 b, Vec3 c) {
        Vec3 ab = b.subtract(a);
        if (ab.lengthSqr() < 1e-6) return a;
        return a.add(ab.scale(Math.max(0, Math.min(1, c.subtract(a).dot(ab) / ab.lengthSqr()))));
    }
}
