package com.whitemode.server;

import com.whitemode.Config;
import com.whitemode.Net;
import com.whitemode.WhiteMode;
import net.minecraft.core.registries.Registries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.network.chat.Component;
import net.minecraft.network.protocol.game.ClientboundSetEntityMotionPacket;
import net.minecraft.network.syncher.EntityDataAccessor;
import net.minecraft.network.syncher.EntityDataSerializers;
import net.minecraft.network.syncher.SynchedEntityData;
import net.minecraft.resources.ResourceKey;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.level.ServerBossEvent;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.tags.DamageTypeTags;
import net.minecraft.world.BossEvent;
import net.minecraft.world.damagesource.DamageSource;
import net.minecraft.world.damagesource.DamageType;
import net.minecraft.world.entity.EntityDimensions;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.ai.attributes.AttributeSupplier;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.monster.Monster;
import net.minecraft.world.level.Level;
import net.minecraft.world.level.levelgen.Heightmap;
import net.minecraft.world.phys.AABB;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.network.PacketDistributor;

import java.util.*;

/**
 * The World Ender: a black, faceless, winged woman in two forms. She never speaks and never warns.
 * All behaviour runs on the server; the client only needs the form and the current action to draw her.
 */
public final class Reaper extends Monster {
    public static final int IDLE = 0, INTRO = 1, CLAW = 2, WAVE = 3, LUNGE = 4, BARRAGE = 5, SLAM = 6, DIVE = 7,
            ROUNDHOUSE = 8, CANNON = 9, CHAIN = 10, TRANSFORM = 11, RECOVER = 12;
    /** ticks she visibly draws back before any attack begins */
    public static final int WINDUP = 12;

    private static final EntityDataAccessor<Integer> FORM = SynchedEntityData.defineId(Reaper.class, EntityDataSerializers.INT);
    private static final EntityDataAccessor<Integer> ACTION = SynchedEntityData.defineId(Reaper.class, EntityDataSerializers.INT);
    /** goes up with every flap of a dash, so the client can replay the wing beat */
    private static final EntityDataAccessor<Integer> FLAP = SynchedEntityData.defineId(Reaper.class, EntityDataSerializers.INT);

    /** goes up with every blow, so the swing on screen lands together with the damage */
    private static final EntityDataAccessor<Integer> BLOW = SynchedEntityData.defineId(Reaper.class, EntityDataSerializers.INT);

    private static final ResourceKey<DamageType> DAMAGE = ResourceKey.create(Registries.DAMAGE_TYPE,
            ResourceLocation.fromNamespaceAndPath(WhiteMode.ID, "boss"));

    private final ServerBossEvent bar = new ServerBossEvent(Component.literal("The World Ender"),
            BossEvent.BossBarColor.WHITE, BossEvent.BossBarOverlay.PROGRESS);
    private int time, cooldown = 20, hits, swing;
    private Vec3 goal = Vec3.ZERO, way = new Vec3(0, 0, 1);
    private ServerPlayer victim;
    /** client: when the current action and the latest wing beat began */
    private int actionStart, flapStart = -100, blowStart = -100, blowBase;

    public Reaper(EntityType<? extends Monster> type, Level level) {
        super(type, level);
        setNoGravity(true);
        noPhysics = true;
        noCulling = true;
        setPersistenceRequired();
    }

    public static AttributeSupplier.Builder attributes() {
        return Monster.createMonsterAttributes()
                .add(Attributes.MAX_HEALTH, 15000)
                .add(Attributes.FOLLOW_RANGE, 256)
                .add(Attributes.KNOCKBACK_RESISTANCE, 1);
    }

    @Override
    protected void defineSynchedData(SynchedEntityData.Builder builder) {
        super.defineSynchedData(builder);
        builder.define(FORM, 1);
        builder.define(ACTION, IDLE);
        builder.define(FLAP, 0);
        builder.define(BLOW, 0);
    }

    @Override
    public void onSyncedDataUpdated(EntityDataAccessor<?> key) {
        super.onSyncedDataUpdated(key);
        if (ACTION.equals(key)) {
            actionStart = tickCount;
            blowBase = entityData.get(BLOW);
        }
        if (BLOW.equals(key)) blowStart = tickCount;
        if (FLAP.equals(key)) flapStart = tickCount;
        if (FORM.equals(key)) refreshDimensions();
    }

    /** Twice as wide and 2.3 times as tall as a player; the second form doubles that again. */
    @Override
    public EntityDimensions getDefaultDimensions(Pose pose) {
        boolean second = form() == 2;
        return EntityDimensions.scalable(second ? 2.4f : 1.2f, second ? 9.5f : 4.14f).withEyeHeight(second ? 8.6f : 3.7f);
    }

    public int form() { return entityData.get(FORM); }
    public int action() { return entityData.get(ACTION); }
    public float actionTime(float partial) { return tickCount - actionStart + partial; }
    public float flapTime(float partial) { return tickCount - flapStart + partial; }
    public float blowTime(float partial) { return tickCount - blowStart + partial; }
    public int blows() { return entityData.get(BLOW) - blowBase; }

    private void blow() { entityData.set(BLOW, entityData.get(BLOW) + 1); }

    private void act(int action) {
        entityData.set(ACTION, action);
        time = action >= CLAW && action <= CHAIN ? -WINDUP : 0;
        if (time < 0) telegraph(action);
        hits = 0;
    }

    /** No words and no marks on the ground, but every wind-up has its own sound. */
    private void telegraph(int action) {
        SoundEvent sound = switch (action) {
            case CLAW -> SoundEvents.GRINDSTONE_USE;
            case WAVE -> SoundEvents.EVOKER_PREPARE_ATTACK;
            case LUNGE -> SoundEvents.RESPAWN_ANCHOR_CHARGE;
            case BARRAGE -> SoundEvents.RAVAGER_ROAR;
            case SLAM -> SoundEvents.BELL_RESONATE;
            case DIVE -> SoundEvents.PHANTOM_SWOOP;
            case ROUNDHOUSE -> SoundEvents.ENDER_DRAGON_FLAP;
            case CANNON -> SoundEvents.WARDEN_SONIC_CHARGE;
            default -> SoundEvents.CHAIN_BREAK;
        };
        Skills.sound((ServerLevel) level(), position(), sound, 8f, action == ROUNDHOUSE ? .5f : .7f);
    }

    @Override protected void registerGoals() { }
    @Override public void travel(Vec3 input) { }
    @Override public boolean isPushable() { return false; }
    @Override public boolean removeWhenFarAway(double distance) { return false; }
    @Override protected boolean shouldDespawnInPeaceful() { return false; }
    @Override protected SoundEvent getHurtSound(DamageSource source) { return SoundEvents.AMETHYST_BLOCK_HIT; }

    @Override
    public void startSeenByPlayer(ServerPlayer player) {
        super.startSeenByPlayer(player);
        bar.addPlayer(player);
    }

    @Override
    public void stopSeenByPlayer(ServerPlayer player) {
        super.stopSeenByPlayer(player);
        bar.removePlayer(player);
    }

    @Override
    public void addAdditionalSaveData(CompoundTag tag) {
        super.addAdditionalSaveData(tag);
        tag.putInt("form", form());
    }

    @Override
    public void readAdditionalSaveData(CompoundTag tag) {
        super.readAdditionalSaveData(tag);
        if (tag.getInt("form") == 2) entityData.set(FORM, 2);
    }

    // ---- arriving and leaving ----
    private static List<Reaper> all(ServerLevel level) {
        List<Reaper> out = new ArrayList<>();
        for (var e : level.getAllEntities()) if (e instanceof Reaper r && r.isAlive()) out.add(r);
        return out;
    }

    /** Calls her down in front of the player, or sends her away if she is already here. */
    static void toggle(ServerLevel level, ServerPlayer near) {
        List<Reaper> here = all(level);
        if (!here.isEmpty()) {
            here.forEach(r -> r.discard());
            return;
        }
        summon(level, near);
    }

    static void summon(ServerLevel level, ServerPlayer near) {
        Reaper her = WhiteMode.REAPER.get().create(level);
        if (her == null) return;
        Vec3 ahead = near.getLookAngle().multiply(1, 0, 1);
        ahead = ahead.lengthSqr() < 1e-3 ? new Vec3(0, 0, 1) : ahead.normalize();
        her.setPos(near.getX() + ahead.x * 24, near.getY() + 30, near.getZ() + ahead.z * 24);
        her.entityData.set(ACTION, INTRO);
        her.setHealth(her.getMaxHealth());
        level.addFreshEntity(her);
        her.effect(Net.FX_DARK_BURST, her.centre(), List.of(), 14);
        Skills.sound(level, near.position(), SoundEvents.WITHER_SPAWN, 8f, .5f);
        Skills.sound(level, near.position(), SoundEvents.LIGHTNING_BOLT_THUNDER, 10f, .5f);
    }

    // ---- damage taken ----
    @Override
    public boolean hurt(DamageSource source, float amount) {
        if (level().isClientSide) return false;
        if (source.is(DamageTypeTags.BYPASSES_INVULNERABILITY)) return super.hurt(source, amount);
        if (!(source.getEntity() instanceof ServerPlayer)) return false; // lava, falls and blasts do nothing
        if (action() == INTRO || action() == TRANSFORM) return false;
        float dealt = Math.min(amount * .5f, form() == 1 ? 2000 : 3000);
        if (form() == 1 && dealt >= getHealth()) {
            setHealth(1);
            act(TRANSFORM);
            Skills.sound((ServerLevel) level(), position(), SoundEvents.ENDER_DRAGON_GROWL, 10f, .5f);
            return true;
        }
        invulnerableTime = 0;
        return super.hurt(source, dealt);
    }

    @Override
    public void die(DamageSource source) {
        super.die(source);
        if (level() instanceof ServerLevel level) {
            bar.setProgress(0);
            for (int k = 0; k < 3; k++) effect(Net.FX_DARK_BURST, centre(), List.of(), -(14 + k * 10));
            Skills.sound(level, position(), SoundEvents.WITHER_DEATH, 10f, .6f);
            Skills.sound(level, position(), SoundEvents.TOTEM_USE, 10f, .6f);
        }
    }

    // ---- helpers ----
    private Vec3 centre() { return position().add(0, getBbHeight() * .55, 0); }

    /** the second form hits 1.5 times as wide */
    private double big() { return form() == 1 ? 1 : 1.5; }

    /** negative sizes tell the client to add the pink of the second form */
    private float tint(double size) { return (float) (form() == 1 ? size : -size); }

    private void effect(int kind, Vec3 at, List<Vec3> dirs, float size) {
        PacketDistributor.sendToPlayersInDimension((ServerLevel) level(), new Net.Fx(kind, getUUID(), at, dirs, size));
    }

    private void face(Vec3 at) {
        Vec3 d = at.subtract(position());
        if (d.x * d.x + d.z * d.z < 1e-3) return;
        float yaw = (float) Math.toDegrees(Math.atan2(-d.x, d.z));
        setYRot(yaw);
        setYHeadRot(yaw);
        setYBodyRot(yaw);
    }

    /** One beat of the wings and she is gone: three times as fast in the second form. */
    private void beat(Vec3 to) {
        entityData.set(FLAP, entityData.get(FLAP) + 1);
        Vec3 step = to.subtract(position());
        if (step.lengthSqr() > 1) effect(Net.FX_DARK_DASH, centre(), List.of(step.normalize()), tint(4 * big()));
        Skills.sound((ServerLevel) level(), position(), SoundEvents.ENDER_DRAGON_FLAP, 6f, .6f);
        Skills.sound((ServerLevel) level(), position(), SoundEvents.WARDEN_SONIC_BOOM, 2f, 1.2f);
    }

    /** Dashes glide so the eye can follow them; only a jump across the arena lands at once. */
    @Override
    public void lerpTo(double x, double y, double z, float yRot, float xRot, int steps) {
        super.lerpTo(x, y, z, yRot, xRot, distanceToSqr(x, y, z) > 900 ? 1 : steps);
    }

    /** Moves towards a point, tearing through anything in the way; returns the distance left. */
    private double rush(Vec3 to, double speed) {
        Vec3 d = to.subtract(position());
        double length = d.length();
        Vec3 next = length > speed ? position().add(d.scale(speed / length)) : to;
        if (Config.DESTROY_BLOCKS.get() && length > .5)
            BlockBreaker.capsule((ServerLevel) level(), centre(), next.add(0, getBbHeight() * .55, 0), 2 * big());
        setPos(next);
        face(to);
        return Math.max(0, length - speed);
    }

    private double dashSpeed() { return form() == 1 ? 10 : 20; }

    private List<LivingEntity> around(AABB box) {
        return level().getEntitiesOfClass(LivingEntity.class, box, e -> e != this && e.isAlive() && !e.isSpectator()
                && !(e instanceof ArmorStand) && !(e instanceof ServerPlayer p && p.isCreative()));
    }

    private void wound(LivingEntity e, float damage, Vec3 push) {
        var type = level().registryAccess().registryOrThrow(Registries.DAMAGE_TYPE).getHolderOrThrow(DAMAGE);
        e.invulnerableTime = 0;
        boolean landed = e.hurt(new DamageSource(type, this), damage);
        e.invulnerableTime = 0;
        if (!landed) return; // parried or fully guarded
        e.setDeltaMovement(push);
        e.hurtMarked = true;
        if (e instanceof ServerPlayer p) p.connection.send(new ClientboundSetEntityMotionPacket(p));
        effect(Net.FX_DARK_BURST, e.getBoundingBox().getCenter(), List.of(), tint(2.5 * big()));
        Skills.sound((ServerLevel) level(), e.position(), SoundEvents.ANVIL_LAND, 1f, .4f);
        Skills.sound((ServerLevel) level(), e.position(), SoundEvents.PLAYER_ATTACK_CRIT, 3f, .4f);
    }

    /** Everything within reach of a point; half = true only counts what is in front. */
    private void hitArea(Vec3 at, double reach, float damage, double push, boolean half) {
        Vec3 ahead = Vec3.directionFromRotation(0, getYRot());
        for (LivingEntity e : around(new AABB(at, at).inflate(reach + 3))) {
            if (e.getBoundingBox().distanceToSqr(at) > reach * reach) continue;
            Vec3 rel = e.getBoundingBox().getCenter().subtract(at);
            if (half && rel.multiply(1, 0, 1).normalize().dot(ahead) < -.2 && rel.length() > 4) continue;
            wound(e, damage, rel.normalize().scale(push).add(0, .4, 0));
        }
    }

    private void hitLine(Vec3 from, Vec3 dir, double length, double radius, float damage, double push) {
        Vec3 end = from.add(dir.scale(length));
        for (LivingEntity e : around(new AABB(from, end).inflate(radius + 2))) {
            Vec3 c = e.getBoundingBox().getCenter();
            double along = Math.max(0, Math.min(length, c.subtract(from).dot(dir)));
            if (c.distanceTo(from.add(dir.scale(along))) <= radius + e.getBbWidth())
                wound(e, damage, dir.scale(push).add(0, .3, 0));
        }
    }

    /** A straight blow through the world: what is drawn is exactly what is torn away. */
    private void beam(Vec3 from, Vec3 dir, double length, double radius, float damage, double push) {
        effect(Net.FX_DARK_WAVE, from, List.of(dir, new Vec3(length, 0, 0)), tint(radius));
        if (Config.DESTROY_BLOCKS.get())
            BlockBreaker.tunnel((ServerLevel) level(), from, dir, length, radius, 6);
        hitLine(from, dir, length, radius, damage, push);
        Skills.sound((ServerLevel) level(), from, SoundEvents.LIGHTNING_BOLT_THUNDER, 6f, .5f);
    }

    /** A swing of claw or leg: a black crescent in the plane of the two directions. */
    private void crescent(Vec3 from, Vec3 forward, Vec3 side, double reach, float damage, double push) {
        effect(Net.FX_DARK_SLASH, from, List.of(forward, side), tint(reach));
        if (Config.DESTROY_BLOCKS.get()) {
            List<Vec3> dirs = new ArrayList<>();
            for (int i = 0; i <= 22; i++) {
                double a = Math.toRadians(-110 + i * 10);
                dirs.add(forward.scale(Math.cos(a)).add(side.scale(Math.sin(a))).normalize());
            }
            BlockBreaker.sweep((ServerLevel) level(), from, dirs, reach, 1.25, 3);
        }
        hitArea(from, reach, damage, push, true);
        Skills.sound((ServerLevel) level(), from, SoundEvents.PLAYER_ATTACK_SWEEP, 6f, .5f);
    }

    private void quake(Vec3 at, double radius, float damage) {
        effect(Net.FX_DARK_BURST, at, List.of(), tint(radius));
        ServerLevel level = (ServerLevel) level();
        if (Config.DESTROY_BLOCKS.get()) BlockBreaker.sphere(level, at, radius);
        level.explode(this, at.x, at.y, at.z, 6f, Level.ExplosionInteraction.NONE);
        hitArea(at, radius, damage, 2.5, false);
        Skills.sound(level, at, SoundEvents.LIGHTNING_BOLT_IMPACT, 8f, .5f);
    }

    private ServerPlayer findPlayer(ServerLevel level) {
        ServerPlayer best = null;
        double nearest = 600 * 600;
        for (ServerPlayer p : level.players()) {
            if (!p.isAlive() || p.isCreative() || p.isSpectator()) continue;
            double d = p.distanceToSqr(this);
            if (d < nearest) {
                nearest = d;
                best = p;
            }
        }
        return best;
    }

    // ---- the brain ----
    @Override
    public void tick() {
        super.tick();
        if (level().isClientSide) return;
        if (isDeadOrDying()) return;
        ServerLevel level = (ServerLevel) level();
        fallDistance = 0;
        clearFire();
        if (getY() < level.getMinBuildHeight()) setPos(getX(), level.getMinBuildHeight() + 30, getZ());
        bar.setProgress(Math.max(0, Math.min(1, getHealth() / getMaxHealth())));
        bar.setColor(form() == 1 ? BossEvent.BossBarColor.WHITE : BossEvent.BossBarColor.PINK);
        time++;
        if (cooldown > 0) cooldown--;

        if (action() == INTRO) {
            setPos(getX(), getY() - .25, getZ());
            if (time % 12 == 1) entityData.set(FLAP, entityData.get(FLAP) + 1);
            if (time >= 50) act(IDLE);
            return;
        }
        if (action() == TRANSFORM) {
            transforming(level);
            return;
        }
        if (tickCount % 100 == 0) ruin(level);
        if (action() == IDLE) {
            choose(level);
            return;
        }
        if (action() == RECOVER) { // spent: a second in which she can be struck freely
            if (time >= 20) finish();
            return;
        }
        if (victim == null || !victim.isAlive() || victim.level() != level || victim.isCreative()) {
            finish();
            return;
        }
        if (time <= 0) { // drawing back: she holds still and watches
            face(victim.position());
            return;
        }
        switch (action()) {
            case CLAW -> claw();
            case WAVE -> wave();
            case LUNGE -> lunge();
            case BARRAGE -> barrage();
            case SLAM -> slam();
            case DIVE -> dive();
            case ROUNDHOUSE -> roundhouse();
            case CANNON -> cannon();
            case CHAIN -> chain();
            default -> finish();
        }
    }

    private void finish() {
        cooldown = form() == 1 ? 20 : 16;
        act(IDLE);
    }

    private void transforming(ServerLevel level) {
        if (time % 8 == 1) {
            effect(Net.FX_DARK_BURST, centre(), List.of(), -(float) (6 + time / 3.0));
            Skills.sound(level, position(), SoundEvents.WARDEN_SONIC_CHARGE, 8f, .7f);
        }
        if (time < 50) return;
        entityData.set(FORM, 2);
        refreshDimensions();
        getAttribute(Attributes.MAX_HEALTH).setBaseValue(30000);
        setHealth(30000);
        entityData.set(FLAP, entityData.get(FLAP) + 1);
        quake(position(), 22, 3000);
        effect(Net.FX_DARK_BURST, centre(), List.of(), -60);
        Skills.sound(level, position(), SoundEvents.WARDEN_ROAR, 12f, .5f);
        finish();
    }

    /** She came to end the world, so the land around her keeps breaking. */
    private void ruin(ServerLevel level) {
        double a = random.nextDouble() * Math.PI * 2, r = 16 + random.nextDouble() * 40;
        int x = (int) Math.floor(getX() + Math.cos(a) * r), z = (int) Math.floor(getZ() + Math.sin(a) * r);
        if (!level.hasChunk(x >> 4, z >> 4)) return;
        Vec3 at = new Vec3(x, level.getHeight(Heightmap.Types.MOTION_BLOCKING, x, z), z);
        effect(Net.FX_DARK_WAVE, at.add(0, 60, 0), List.of(new Vec3(0, -1, 0), new Vec3(60, 0, 0)), tint(3 * big()));
        quake(at, 6 * big(), 1500);
    }

    private void choose(ServerLevel level) {
        ServerPlayer p = findPlayer(level);
        if (p == null) return;
        face(p.position());
        double distance = distanceTo(p);
        if (distance > 60) { // nowhere to run
            Vec3 near = p.position().add(position().subtract(p.position()).normalize().scale(14));
            if (time % 4 == 1) beat(near);
            rush(near, dashSpeed() * 1.5);
            return;
        }
        if (cooldown > 0) { // prowl around the victim
            double a = tickCount * (form() == 1 ? .05 : .09);
            rush(p.position().add(Math.cos(a) * 12, 2, Math.sin(a) * 12), 1.2 * big());
            face(p.position());
            return;
        }
        victim = p;
        int roll = random.nextInt(100);
        int next = form() == 1
                ? (roll < 30 ? CLAW : roll < 48 ? WAVE : roll < 64 ? LUNGE : roll < 82 ? BARRAGE : SLAM)
                : (roll < 22 ? DIVE : roll < 42 ? ROUNDHOUSE : roll < 58 ? CANNON : roll < 76 ? CHAIN : BARRAGE);
        act(next);
    }

    /** Dashes up to the victim; true once close enough to strike. */
    private boolean close(double gap) {
        Vec3 from = position().subtract(victim.position()).multiply(1, 0, 1);
        from = from.lengthSqr() < 1e-3 ? new Vec3(0, 0, 1) : from.normalize();
        Vec3 to = victim.position().add(from.scale(gap));
        if (time == 1) beat(to);
        return rush(to, dashSpeed()) < 1 || time > 12;
    }

    private Vec3 toVictim() {
        Vec3 d = victim.getBoundingBox().getCenter().subtract(centre());
        return d.lengthSqr() < 1e-4 ? Vec3.directionFromRotation(0, getYRot()) : d.normalize();
    }

    private static Vec3 sideOf(Vec3 forward) {
        Vec3 side = forward.cross(new Vec3(0, 1, 0));
        return side.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : side.normalize();
    }

    /** true from the moment she has arrived; counts the ticks since */
    private boolean arrived(double gap) {
        if (hits == 0) {
            if (!close(gap)) return false;
            hits = 1;
            swing = 0;
        } else swing++;
        face(victim.position());
        return true;
    }

    /** three huge cuts with claws longer than a man, each drawn back before it falls */
    private void claw() {
        if (!arrived(7)) return;
        if (swing == 4 || swing == 12 || swing == 20) {
            Vec3 f = toVictim(), s = sideOf(f);
            double tilt = swing == 4 ? .6 : swing == 12 ? -.6 : 0;
            Vec3 axis = s.scale(Math.cos(tilt)).add(s.cross(f).scale(Math.sin(tilt)));
            blow();
            crescent(centre(), f, swing == 12 ? axis.scale(-1) : axis, 14, 2500, swing == 20 ? 3 : .6);
        }
        if (swing >= 28) finish();
    }

    /** five claw marks racing across the land */
    private void wave() {
        if (time == 1) way = toVictim(); // the aim is fixed here: step aside now
        if (time == 4) {
            blow();
            for (int k = -2; k <= 2; k++) beam(centre(), way.yRot(k * .2f), 120, 2, 3500, 2);
        }
        if (time >= 18) finish();
    }

    private void lunge() {
        if (time == 1) way = toVictim();
        if (time == 4) {
            blow();
            beam(centre(), way, 200, 10, 5000, 4);
        }
        if (time >= 20) act(RECOVER);
    }

    /** fists (and, in the second form, shins) one after another, then one that sends you flying */
    private void barrage() {
        if (!arrived(4.5 * big())) return;
        int count = form() == 1 ? 6 : 8;
        Vec3 f = toVictim();
        if (swing % 4 == 0 && swing > 0 && swing <= count * 4) {
            rush(victim.position().add(position().subtract(victim.position()).multiply(1, 0, 1).normalize().scale(4.5 * big())), 4);
            Vec3 at = victim.getBoundingBox().getCenter().add((random.nextDouble() - .5) * 2, (random.nextDouble() - .5) * 2,
                    (random.nextDouble() - .5) * 2);
            blow();
            effect(Net.FX_DARK_BURST, at, List.of(), tint(4 * big()));
            if (Config.DESTROY_BLOCKS.get()) BlockBreaker.sphere((ServerLevel) level(), at, 3 * big());
            hitArea(at, 3 * big(), form() == 1 ? 800 : 900, 0, false);
        }
        if (swing == count * 4 + 10) { // a breath before the last one
            blow();
            beam(centre(), f, 40, 5 * big(), form() == 1 ? 3000 : 5000, 5);
        }
        if (swing >= count * 4 + 20) finish();
    }

    /** up, a moment hanging there, then both fists down like a falling mountain */
    private void slam() {
        if (time == 1) {
            goal = victim.position().add(0, 26, 0);
            beat(goal);
        }
        if (time <= 5) rush(goal, 8);
        else if (hits == 0) face(victim.position());
        if (time == 16) {
            goal = victim.position();
            beat(goal);
        }
        if (time >= 16 && hits == 0 && (rush(goal, 10) < 1 || time > 24)) {
            hits = 1;
            swing = time;
            blow();
            quake(position(), 16, 7000);
        }
        if (hits == 1 && time >= swing + 12) act(RECOVER);
    }

    /** the second form falls on you heel first */
    private void dive() {
        if (time == 1) {
            Vec3 back = position().subtract(victim.position()).multiply(1, 0, 1).normalize();
            goal = victim.position().add(back.scale(24)).add(0, 45, 0);
            beat(goal);
        }
        if (time <= 5) rush(goal, 14);
        else if (hits == 0) face(victim.position());
        if (time == 16) {
            goal = victim.position();
            beat(goal);
        }
        if (time >= 16 && hits == 0 && (rush(goal, 20) < 1 || time > 24)) {
            hits = 1;
            swing = time;
            blow();
            quake(position(), 24, 9000);
        }
        if (hits == 1 && time >= swing + 12) act(RECOVER);
    }

    private void roundhouse() {
        if (!arrived(8)) return;
        if (swing == 5 || swing == 19) {
            Vec3 f = Vec3.directionFromRotation(0, getYRot()), s = sideOf(f);
            Vec3 at = position().add(0, getBbHeight() * .35, 0);
            blow();
            effect(Net.FX_DARK_SLASH, at, List.of(f, s, f), tint(22));
            if (Config.DESTROY_BLOCKS.get()) BlockBreaker.blade((ServerLevel) level(), at, at, new Vec3(0, 1, 0), 22, 1.25);
            hitArea(at, 22, 5000, 4, false);
            Skills.sound((ServerLevel) level(), at, SoundEvents.PLAYER_ATTACK_SWEEP, 8f, .5f);
        }
        if (swing >= 30) finish();
    }

    /** one punch whose pressure carves a canyon */
    private void cannon() {
        if (time == 1) way = toVictim();
        if (time == 6) {
            blow();
            beam(centre(), way, 300, 18, 9000, 6);
        }
        if (time >= 22) act(RECOVER);
    }

    /** four crossing dashes straight through the victim, each one paused at its start */
    private void chain() {
        int phase = (time - 1) % 10;
        if (time <= 40) {
            if (phase == 0) {
                double a = random.nextDouble() * Math.PI * 2;
                Vec3 off = new Vec3(Math.cos(a) * 18, random.nextDouble() * 6 - 1, Math.sin(a) * 18);
                setPos(victim.position().add(off));
                goal = victim.position().subtract(off.x, 0, off.z);
                way = goal.subtract(position()).normalize();
                face(goal);
            }
            if (phase == 6) beat(goal);
            if (phase >= 6) rush(goal, 12);
            if (phase == 7) {
                Vec3 f = toVictim();
                blow();
                crescent(victim.getBoundingBox().getCenter().subtract(f.scale(6)), f, sideOf(f), 14, 2500, 1);
            }
        }
        if (time >= 46) finish();
    }
}
