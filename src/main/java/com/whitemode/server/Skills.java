package com.whitemode.server;

import com.whitemode.Config;
import com.whitemode.Net;
import com.whitemode.WhiteMode;
import net.minecraft.core.registries.Registries;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.Level;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.ArrayList;
import java.util.List;

final class Skills {
    private static final ResourceKey<DamageType> BLADE = ResourceKey.create(Registries.DAMAGE_TYPE,
            ResourceLocation.fromNamespaceAndPath(WhiteMode.ID, "blade"));

    static void fx(ServerPlayer p, int kind, Vec3 origin, List<Vec3> dirs, float size) {
        PacketDistributor.sendToPlayersInDimension(p.serverLevel(), new Net.Fx(kind, p.getUUID(), origin, dirs, size));
    }

    static void sound(ServerLevel level, Vec3 at, SoundEvent sound, float volume, float pitch) {
        level.playSound(null, at.x, at.y, at.z, sound, SoundSource.PLAYERS, volume, pitch);
    }

    /** Blade damage ignores armour, shields, enchantments and hit cooldown. */
    static void hit(ServerPlayer owner, LivingEntity target, float amount) {
        ServerLevel level = (ServerLevel) target.level();
        var type = level.registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(BLADE);
        target.invulnerableTime = 0;
        boolean landed = target.hurt(new DamageSource(type, owner), amount);
        target.invulnerableTime = 0;
        if (landed) impact(owner, level, target, amount);
    }

    private static long impactTick;
    private static int impacts;

    /** The burst, crack and thunder where a blow lands. At most six a tick, so crowds stay smooth. */
    private static void impact(ServerPlayer owner, ServerLevel level, LivingEntity target, float amount) {
        long now = level.getGameTime();
        if (now != impactTick) { impactTick = now; impacts = 0; }
        if (impacts++ >= 6) return;
        Vec3 c = target.getBoundingBox().getCenter();
        Vec3 way = c.subtract(owner.getEyePosition());
        way = way.lengthSqr() < 1e-4 ? owner.getLookAngle() : way.normalize();
        float size = amount >= 1000 ? 2.4f : amount >= 500 ? 1.7f : 1.2f;
        fx(owner, Net.FX_IMPACT, c, List.of(way), size);
        if (impacts > 2) return;
        sound(level, c, SoundEvents.PLAYER_ATTACK_CRIT, 3f, .5f);
        sound(level, c, SoundEvents.ANVIL_LAND, .7f, .5f);
        sound(level, c, SoundEvents.LIGHTNING_BOLT_IMPACT, 2f, 1.3f);
    }

    private static void clearAround(ServerPlayer p) {
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.sphere(p.serverLevel(), p.getEyePosition(), 3);
    }

    // ---- buttons ----
    static void leftDown(ServerPlayer p, Session s) {
        if (s.rHeld) { // the great skill: only a click sends the blade in
            if (s.lock != null && s.lock.isAlive()) {
                s.rHeld = false;
                s.specialCd = 40;
                Execution.start(p, s.lock);
                s.lock = null;
            }
            return;
        }
        if (s.dashing) return; // no thrusting while dashing
        // a press is never dropped: cooldown only delays the release
        s.rightHeld = false;
        s.leftHeld = true;
        s.leftTicks = 0;
    }

    static void leftUp(ServerPlayer p, Session s, int clientTicks) {
        if (!s.leftHeld) return;
        s.leftHeld = false;
        if (s.dashing) return;
        // trust the charge the player saw, within a few ticks of network jitter
        int held = Math.max(s.leftTicks, Math.min(clientTicks, s.leftTicks + 8));
        s.queued = held >= 20 ? 2 : 1;
        release(p, s);
    }

    private static void release(ServerPlayer p, Session s) {
        if (s.dashing) s.queued = 0;
        if (s.queued == 0 || s.leftCd > 0) return;
        int kind = s.queued;
        s.queued = 0;
        if (kind == 2) { charged(p, s); s.leftCd = 14; }
        else { thrust(p, s); s.leftCd = 10; }
    }

    static void rightDown(ServerPlayer p, Session s) {
        if (s.rHeld || s.leftHeld) return;
        s.rightHeld = true;
        s.rightTicks = 0;
        s.samples.clear();
        s.samples.add(aim(p, s, 140));
        s.startLook = p.getLookAngle();
        s.turned = false;
    }

    /** a swing needs the view to really move: about 8 degrees */
    private static boolean turned(ServerPlayer p, Session s) {
        return p.getLookAngle().dot(s.startLook) < .99;
    }

    static void rightUp(ServerPlayer p, Session s) {
        if (!s.rightHeld) return;
        s.rightHeld = false;
        // while dashing the right button slashes by itself; otherwise every release is a sweeping cut
        if (s.dashing || s.sweepCd > 0) return;
        if (!s.turned && !turned(p, s)) return; // no direction chosen, no cut
        s.samples.add(aim(p, s, 140));
        sweep(p, s.samples);
        s.sweepCd = 20;
    }

    /** Direction from the eyes so that a skill of this length ends exactly on the crosshair / red dot. */
    static Vec3 aim(ServerPlayer p, Session s, double range) {
        Vec3 eye = p.getEyePosition(), look = p.getLookAngle();
        if (s.aimPos == null || s.aimDir == null || p.serverLevel().getGameTime() - s.aimTime > 5
                || s.aimPos.distanceTo(eye) > 80) return look;
        Vec3 m = s.aimPos.subtract(eye);
        double b = m.dot(s.aimDir), disc = b * b - (m.lengthSqr() - range * range);
        if (disc < 0) return look;
        return m.add(s.aimDir.scale(Math.sqrt(disc) - b)).normalize();
    }

    /** Dashing with the right button held: cut everything that comes within 7 blocks, every 0.4 s. */
    private static void dashSlash(ServerPlayer p, Session s) {
        List<LivingEntity> near = new ArrayList<>(p.level().getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(7),
                e -> e != p && e.isAlive() && !e.isSpectator()
                        && !(e instanceof net.minecraft.world.entity.decoration.ArmorStand)
                        && e.getBoundingBox().distanceToSqr(p.position().add(0, 1, 0)) <= 49));
        if (near.isEmpty()) return;
        near.sort(java.util.Comparator.comparingDouble(e -> e.distanceToSqr(p)));
        s.slashCd = 8;
        s.flurrySide = -s.flurrySide;
        int degrees = 15 * (1 + p.getRandom().nextInt(4));
        double tilt = Math.toRadians(p.getRandom().nextBoolean() ? degrees : -degrees);
        Vec3 o = p.getEyePosition();
        Vec3 look = near.get(0).getBoundingBox().getCenter().subtract(o).normalize();
        Vec3 r = right(look), up = r.cross(look).normalize();
        Vec3 axis = r.scale(Math.cos(tilt)).add(up.scale(Math.sin(tilt)));
        List<Vec3> dirs = new ArrayList<>();
        for (int i = 0; i <= 24; i++) {
            double angle = Math.toRadians(65 - i * 130 / 24.0) * s.flurrySide;
            dirs.add(look.scale(Math.cos(angle)).add(axis.scale(Math.sin(angle))).normalize());
        }
        fx(p, Net.FX_FLURRY, o, dirs, (float) Math.toDegrees(tilt) + (s.flurrySide > 0 ? 1000 : -1000));
        sound(p.serverLevel(), o, SoundEvents.PLAYER_ATTACK_SWEEP, 3f, .5f);
        sound(p.serverLevel(), o, SoundEvents.LIGHTNING_BOLT_THUNDER, 1.6f, 1.6f);
        for (int i = 0; i < Math.min(12, near.size()); i++) hit(p, near.get(i), 500);
        for (Vec3 d : dirs) if (Zones.attack(p, o, d, 10)) break;
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.sweep(p.serverLevel(), o, dirs, 10, 2, 2);
    }

    static void tick(ServerPlayer p, Session s) {
        release(p, s);
        if (s.leftHeld && ++s.leftTicks == 20) {
            fx(p, Net.FX_FLASH, p.getEyePosition().add(p.getLookAngle().scale(1.5)), List.of(p.getLookAngle()), 1);
            sound(p.serverLevel(), p.position(), SoundEvents.WITHER_SPAWN, 1.5f, 1.6f);
        }
        if (s.rightHeld) {
            s.rightTicks++;
            if (s.dashing) { s.startLook = p.getLookAngle(); s.turned = false; }
            else if (turned(p, s)) s.turned = true;
            Vec3 look = aim(p, s, 140);
            if (s.dashing) s.samples.clear(); // the dash slashes are not part of a later sweep
            if (s.samples.isEmpty()) s.samples.add(look);
            if (s.samples.size() < 80 && s.samples.get(s.samples.size() - 1).distanceTo(look) > 0.05) s.samples.add(look);
        }
        if (s.rHeld && ++s.rTicks == 24) {
            fx(p, Net.FX_FLASH, p.getEyePosition().add(p.getLookAngle().scale(1.5)), List.of(p.getLookAngle()), 1.2f);
            sound(p.serverLevel(), p.position(), SoundEvents.WITHER_SPAWN, 3f, 1f);
        }
        if (s.lock != null && (!s.lock.isAlive() || s.lock.level() != p.level())) s.lock = null;
        if (s.rHeld && s.rTicks >= 24 && s.lock == null) { // lock whatever is nearest the red dot
            Vec3 eye = p.getEyePosition();
            boolean aimed = s.aimPos != null && s.aimDir != null && s.aimPos.distanceTo(eye) < 80;
            s.lock = pick(p, aimed ? s.aimPos : eye, aimed ? s.aimDir : p.getLookAngle(), 500, 35);
        }

        if (s.dashing) {
            dashTick(p, s);
            if (s.rightHeld && s.slashCd == 0) dashSlash(p, s);
        }
    }

    /** Living entity closest to the crosshair. */
    static LivingEntity pick(ServerPlayer p, double range, double degrees) {
        return pick(p, p.getEyePosition(), p.getLookAngle(), range, degrees);
    }

    static LivingEntity pick(ServerPlayer p, Vec3 eye, Vec3 look, double range, double degrees) {
        LivingEntity best = null;
        double bestDot = -1;
        for (var e : p.serverLevel().getAllEntities()) {
            if (!(e instanceof LivingEntity living) || e == p || !living.isAlive() || e.isSpectator()) continue;
            Vec3 to = e.getBoundingBox().getCenter().subtract(eye);
            double dist = to.length();
            if (dist > range) continue;
            double dot = to.normalize().dot(look);
            double limit = Math.cos(Math.max(Math.toRadians(degrees), Math.atan(Math.max(e.getBbWidth(), 1) / dist)));
            if (dot >= limit && dot > bestDot) { best = living; bestDot = dot; }
        }
        return best;
    }

    /** Turns the recorded look directions into a dense, smooth arc. */
    private static List<Vec3> arc(List<Vec3> samples) {
        List<Vec3> in = new ArrayList<>(samples);
        Vec3 first = in.get(0), last = in.get(in.size() - 1);
        if (first.distanceTo(last) < 0.2) {
            Vec3 side = right(last);
            in = List.of(last.subtract(side.scale(.12)).normalize(), last, last.add(side.scale(.12)).normalize());
        }
        List<Vec3> out = new ArrayList<>();
        for (int i = 0; i + 1 < in.size(); i++) {
            int steps = Math.max(1, (int) Math.ceil(in.get(i).distanceTo(in.get(i + 1)) / 0.05));
            for (int k = 0; k < steps && out.size() < 150; k++)
                out.add(in.get(i).lerp(in.get(i + 1), k / (double) steps).normalize());
        }
        out.add(in.get(in.size() - 1));
        return out;
    }

    private static Vec3 right(Vec3 look) {
        Vec3 r = look.cross(new Vec3(0, 1, 0));
        return r.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : r.normalize();
    }

    // ---- attacks ----
    // radii are half of the requested widths
    private static void sweep(ServerPlayer p, List<Vec3> samples) {
        Vec3 o = p.getEyePosition();
        List<Vec3> dirs = arc(samples);
        clearAround(p);
        fx(p, Net.FX_SLASH, o, dirs, 10);
        for (Vec3 d : dirs) if (Zones.attack(p, o, d, 140)) break;
        sound(p.serverLevel(), o, SoundEvents.PLAYER_ATTACK_SWEEP, 3f, .5f);
        sound(p.serverLevel(), o, SoundEvents.LIGHTNING_BOLT_THUNDER, 2f, 1.6f);
        Waves.add(new Waves.Wave(p, o, dirs, 140, 8, 10, 1000, true));
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.sweep(p.serverLevel(), o, dirs, 140, 10, 8);
    }

    private static void thrust(ServerPlayer p, Session s) {
        Vec3 o = p.getEyePosition(), dir = aim(p, s, 200);
        clearAround(p);
        fx(p, Net.FX_THRUST, o, List.of(dir), 1);
        sound(p.serverLevel(), o, SoundEvents.LIGHTNING_BOLT_IMPACT, 3f, .6f);
        sound(p.serverLevel(), o, SoundEvents.ENDER_DRAGON_FLAP, 3f, 1.2f);
        Zones.attack(p, o, dir, 200);
        Waves.Wave wave = new Waves.Wave(p, o, List.of(dir), 200, 10, 12, 1000, true);
        wave.knockback = 200;
        Waves.add(wave);
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.tunnel(p.serverLevel(), o, dir, 200, 12, 10);
    }

    private static void charged(ServerPlayer p, Session s) {
        Vec3 o = p.getEyePosition(), dir = aim(p, s, 400);
        clearAround(p);
        fx(p, Net.FX_THRUST, o, List.of(dir), 2);
        fx(p, Net.FX_LASER, o, List.of(dir), 400);
        sound(p.serverLevel(), o, SoundEvents.LIGHTNING_BOLT_THUNDER, 6f, .7f);
        sound(p.serverLevel(), o, SoundEvents.WITHER_SPAWN, 3f, 1.3f);
        Zones.attack(p, o, dir, 400);
        Waves.Wave wave = new Waves.Wave(p, o, List.of(dir), 400, 16, 24, 3000, true);
        wave.knockback = 400;
        Waves.add(wave);
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.tunnel(p.serverLevel(), o, dir, 400, 24, 16);
    }

    static void dashStart(ServerPlayer p) {
        Vec3 at = p.position().add(0, 1, 0);
        fx(p, Net.FX_DASH, at, List.of(p.getLookAngle()), p.onGround() ? 2 : 1);
        sound(p.serverLevel(), at, SoundEvents.ENDER_DRAGON_FLAP, 4f, .5f);
        sound(p.serverLevel(), at, SoundEvents.TOTEM_USE, .5f, 1.8f);
        sound(p.serverLevel(), at, SoundEvents.WARDEN_SONIC_BOOM, 3f, .7f);
        sound(p.serverLevel(), at, SoundEvents.LIGHTNING_BOLT_IMPACT, 3f, .5f);
        clearAround(p);
        for (LivingEntity e : p.serverLevel().getEntitiesOfClass(LivingEntity.class, p.getBoundingBox().inflate(10))) {
            if (e == p || e.distanceTo(p) > 10) continue;
            hit(p, e, 30);
            Vec3 away = e.position().subtract(p.position()).normalize();
            e.push(away.x, .5, away.z);
        }
        p.setForcedPose(net.minecraft.world.entity.Pose.STANDING);
    }

    private static void dashTick(ServerPlayer p, Session s) {
        p.fallDistance = 0;
        p.setForcedPose(net.minecraft.world.entity.Pose.STANDING);
        openPath(p, s);
    }

    /**
     * Must run before the server reads the client's next movement, or the server still sees a wall
     * and pulls the player back: so it is called as soon as each dash packet arrives.
     */
    static void openPath(ServerPlayer p, Session s) {
        // lets the vanilla speed check accept this much movement (no packet is sent for this)
        p.setDeltaMovement(s.dashDir.scale(11.7));
        // open a 4 wide path ahead of the player before they get there
        if (Config.DESTROY_BLOCKS.get()) {
            // a wide path all around the body, so nothing can snag it
            Vec3 from = p.position().add(0, 1.2, 0);
            BlockBreaker.capsule(p.serverLevel(), from.subtract(s.dashDir.scale(2)), from.add(s.dashDir.scale(32)), 3);
        }
    }
}
