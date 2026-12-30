package com.whitemode.server;

import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/** Damage fronts and creatures that have been sent flying. */
final class Waves {
    static final class Wave {
        final ServerPlayer owner;
        final ServerLevel level;
        final Vec3 origin;
        final List<Vec3> dirs;
        final double range, radius;
        final int duration;
        final float damage;
        final boolean explodes;
        final Set<Integer> hit = new HashSet<>();
        int age, explosions;
        /** how far a creature struck dead centre is thrown; 0 = no throwing */
        double knockback;

        Wave(ServerPlayer owner, Vec3 origin, List<Vec3> dirs, double range, int duration, double radius, float damage,
             boolean explodes) {
            this.owner = owner; this.level = owner.serverLevel(); this.origin = origin; this.dirs = dirs;
            this.range = range; this.duration = duration; this.radius = radius; this.damage = damage; this.explodes = explodes;
        }

        boolean step() {
            double from = range * age / duration;
            double to = range * ++age / duration;
            AABB box = new AABB(origin, origin);
            for (Vec3 d : dirs) box = box.minmax(new AABB(origin.add(d.scale(from)), origin.add(d.scale(to))));
            for (LivingEntity e : level.getEntitiesOfClass(LivingEntity.class, box.inflate(radius + 2))) {
                if (e == owner || !e.isAlive() || hit.contains(e.getId())) continue;
                Vec3 rel = e.getBoundingBox().getCenter().subtract(origin);
                double reach = radius + e.getBbWidth() / 2;
                for (Vec3 d : dirs) {
                    double along = rel.dot(d);
                    if (along < 0 || along > to || rel.subtract(d.scale(along)).length() > reach) continue;
                    hit.add(e.getId());
                    Skills.hit(owner, e, damage);
                    if (knockback > 0) {
                        Vec3 off = rel.subtract(d.scale(along));
                        // the middle third is the blade itself; further out it is only the wind, which shoves aside
                        if (off.length() <= radius / 3 + e.getBbWidth() / 2) fling(owner, e, d, knockback);
                        else hurl(owner, e, off.normalize(), 20);
                    }
                    if (explodes && explosions < 40) {
                        explosions++;
                        level.explode(owner, e.getX(), e.getY() + e.getBbHeight() / 2, e.getZ(), 4f, Level.ExplosionInteraction.NONE);
                    }
                    break;
                }
            }
            if (explodes && explosions < 55) {
                for (int i = 0; i < dirs.size() && explosions < 55; i += Math.max(1, dirs.size() / 5)) {
                    Vec3 a = origin.add(dirs.get(i).scale(Math.max(3, from)));
                    Vec3 b = origin.add(dirs.get(i).scale(Math.max(3, to)));
                    if (!level.isLoaded(net.minecraft.core.BlockPos.containing(b))) continue;
                    HitResult h = level.clip(new ClipContext(a, b, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, owner));
                    if (h.getType() != HitResult.Type.MISS) {
                        explosions++;
                        Vec3 v = h.getLocation();
                        level.explode(owner, v.x, v.y, v.z, 5f, Level.ExplosionInteraction.NONE);
                    }
                }
            }
            return age >= duration;
        }
    }

    /** A creature flying backwards: it explodes each time it smashes into something. */
    private static final class Knock {
        final ServerPlayer owner;
        final LivingEntity target;
        Vec3 dir;
        double left, pace = 6;
        int cooldown, delay;
        /** the lunge: one burst before flying, and no extra damage on the way */
        boolean burst;
        /** slammed downward: it stays where it hits the ground instead of going on through */
        boolean lands;

        Knock(ServerPlayer owner, LivingEntity target, Vec3 dir, double distance) {
            this.owner = owner; this.target = target;
            // she is far too great to be thrown across the land: a hit only drives her back a little
            this.left = target instanceof Reaper ? Math.min(distance * .08, 16) : distance;
            this.dir = dir.add(0, .12, 0).normalize();
        }

        boolean step() {
            if (!(target.level() instanceof ServerLevel level) || target.isRemoved()) return true;
            if (delay > 0) {
                if (--delay > 0) return false;
                Vec3 c = target.getBoundingBox().getCenter();
                target.invulnerableTime = 0;
                level.explode(owner, c.x, c.y, c.z, 5f, Level.ExplosionInteraction.NONE);
            }
            if (!target.isAlive() && target instanceof net.minecraft.world.entity.player.Player) return true;
            double speed = Math.min(pace, left);
            left -= speed;
            Vec3 half = new Vec3(0, target.getBbHeight() / 2, 0);
            Vec3 from = target.position().add(half), to = from.add(dir.scale(speed));
            var ahead = net.minecraft.core.BlockPos.containing(to);
            if (!level.isLoaded(ahead)) {
                if (pace <= 6 || !com.whitemode.Config.LOAD_CHUNKS.get()) return true;
                level.getChunk(ahead.getX() >> 4, ahead.getZ() >> 4);
            }
            HitResult h = level.clip(new ClipContext(from, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, target));
            boolean crashed = h.getType() != HitResult.Type.MISS
                    || !level.getEntitiesOfClass(LivingEntity.class, target.getBoundingBox().move(dir.scale(speed)),
                    e -> e != target && e != owner).isEmpty();
            if (lands && h instanceof net.minecraft.world.phys.BlockHitResult ground
                    && h.getType() != HitResult.Type.MISS && ground.getDirection() == net.minecraft.core.Direction.UP) {
                Vec3 v = h.getLocation();
                target.teleportTo(v.x, v.y, v.z);
                target.fallDistance = 0;
                BlockBreaker.sphere(level, v, 3); // the crater
                level.explode(owner, v.x, v.y, v.z, 5f, Level.ExplosionInteraction.NONE);
                Skills.fx(owner, com.whitemode.Net.FX_IMPACT, v.add(0, .5, 0), List.of(new Vec3(0, 1, 0)), 2.4f);
                return true;
            }
            if (cooldown > 0) cooldown--;
            if (pace > 6) { // thrown so hard that it tears its own way through, leaving rings behind
                if (h.getType() != HitResult.Type.MISS) BlockBreaker.capsule(level, h.getLocation(), to, 3);
                Skills.fx(owner, com.whitemode.Net.FX_IMPACT, from, List.of(dir), .6f);
            }
            if (crashed && cooldown == 0) {
                cooldown = 2;
                Vec3 v = h.getType() != HitResult.Type.MISS ? h.getLocation() : to;
                BlockBreaker.sphere(level, v, 4);
                target.invulnerableTime = 0;
                level.explode(owner, v.x, v.y, v.z, 5f, Level.ExplosionInteraction.NONE);
                if (!burst) Skills.hit(owner, target, 100);
            }
            Vec3 next = to.subtract(half);
            target.teleportTo(next.x, next.y, next.z);
            target.fallDistance = 0;
            return left <= 0;
        }
    }

    private static final List<Wave> ACTIVE = new ArrayList<>();
    private static final List<Knock> KNOCKS = new ArrayList<>();

    static void add(Wave w) { ACTIVE.add(w); }

    static void knock(ServerPlayer owner, LivingEntity target, Vec3 dir, double distance) {
        if (KNOCKS.size() < 200) KNOCKS.add(new Knock(owner, target, dir, distance));
    }

    /** Explodes on the creature after a delay even if the blow already killed it, then throws survivors. */
    static void blast(ServerPlayer owner, LivingEntity target, Vec3 dir, double distance, int delay) {
        if (KNOCKS.size() >= 200) return;
        Knock k = new Knock(owner, target, dir, distance);
        k.delay = delay;
        k.burst = true;
        KNOCKS.add(k);
    }

    /** The great throw of a thrust: straight back along the blade, very fast, dead or alive. */
    static void fling(ServerPlayer owner, LivingEntity target, Vec3 dir, double distance) {
        if (KNOCKS.size() >= 200) return;
        Knock k = new Knock(owner, target, dir, distance);
        k.dir = dir.normalize();
        k.pace = 20;
        k.burst = true;
        KNOCKS.add(k);
    }

    /** Throws a creature, without the extra damage a punched one takes on the way. */
    static void hurl(ServerPlayer owner, LivingEntity target, Vec3 dir, double distance) {
        if (KNOCKS.size() >= 200) return;
        Knock k = new Knock(owner, target, dir, distance);
        k.burst = true;
        KNOCKS.add(k);
    }

    static void slam(ServerPlayer owner, LivingEntity target, Vec3 dir, double distance) {
        if (KNOCKS.size() >= 200) return;
        Knock k = new Knock(owner, target, dir, distance);
        k.burst = k.lands = true;
        KNOCKS.add(k);
    }

    static void clear() { ACTIVE.clear(); KNOCKS.clear(); }

    static void tick() {
        for (Wave w : new ArrayList<>(ACTIVE)) if (w.step()) ACTIVE.remove(w);
        for (Knock k : new ArrayList<>(KNOCKS)) if (k.step()) KNOCKS.remove(k);
    }
}
