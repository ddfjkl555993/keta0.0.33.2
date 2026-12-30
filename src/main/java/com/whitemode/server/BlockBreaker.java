package com.whitemode.server;

import com.whitemode.Config;
import it.unimi.dsi.fastutil.longs.LongArrayList;
import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.phys.Vec3;

import java.util.*;

/** Removes every kind of block (chests, bedrock, modded) spread over several ticks. */
final class BlockBreaker {
    private static abstract class Job {
        final ServerLevel level;
        int age;
        Job(ServerLevel level) { this.level = level; }
        /** Do work until the budget {changed, checked} is used up. True when finished. */
        abstract boolean run(int[] budget);
    }

    private static final List<Job> JOBS = new ArrayList<>();
    static void clear() { JOBS.clear(); }

    private static final java.util.Random RANDOM = new java.util.Random();

    static void tick() {
        if (JOBS.isEmpty()) return;
        int limit = Math.min(Config.BLOCKS_PER_TICK.get(), 25000);
        int n = Math.min(JOBS.size(), 8);
        for (Job job : new ArrayList<>(JOBS.subList(0, n))) {
            job.age++;
            if (job.run(new int[]{limit / n, limit * 20 / n})) JOBS.remove(job);
        }
    }

    private static boolean ready(ServerLevel level, BlockPos pos, boolean load) {
        if (level.isOutsideBuildHeight(pos)) return false;
        if (level.isLoaded(pos)) return true;
        if (!load || !Config.LOAD_CHUNKS.get()) return false;
        level.getChunk(pos.getX() >> 4, pos.getZ() >> 4);
        return true;
    }

    private static void remove(ServerLevel level, BlockPos pos, int[] budget) {
        if (level.getBlockState(pos).isAir()) return;
        level.setBlock(pos, Blocks.AIR.defaultBlockState(), 2 | 16);
        budget[0]--;
    }

    /** Immediate clear, so you are never stuck against a block. */
    static void sphere(ServerLevel level, Vec3 c, double r) { capsule(level, c, c, r); }

    /** Immediate clear of everything within r of the segment a-b. */
    static void capsule(ServerLevel level, Vec3 a, Vec3 b, double r) {
        if (!Config.DESTROY_BLOCKS.get()) return;
        Vec3 ab = b.subtract(a);
        int steps = Math.max(1, (int) Math.ceil(ab.length() / Math.max(1, r)));
        int[] budget = {Integer.MAX_VALUE, 0};
        for (int s = 0; s <= steps; s++) {
            Vec3 c = a.add(ab.scale(s / (double) steps));
            for (BlockPos pos : BlockPos.betweenClosed(BlockPos.containing(c.x - r, c.y - r, c.z - r),
                    BlockPos.containing(c.x + r, c.y + r, c.z + r))) {
                if (!ready(level, pos, false)) continue;
                double dist = Vec3.atCenterOf(pos).distanceTo(c);
                if (dist > r + .8) continue;
                remove(level, pos.immutable(), budget);
            }
        }
    }

    /** A flat blade square to the normal: everything within half of the segment a-b and thick to either face, at once. */
    static void blade(ServerLevel level, Vec3 a, Vec3 b, Vec3 normal, double half, double thick) {
        blade(level, a, b, normal, half, thick, null);
    }

    /** With "ahead" given, only the part in front (110 degrees to either side) is cut, like the sweep that is drawn. */
    static void blade(ServerLevel level, Vec3 a, Vec3 b, Vec3 normal, double half, double thick, Vec3 ahead) {
        if (!Config.DESTROY_BLOCKS.get()) return;
        Vec3 ab = b.subtract(a);
        int[] budget = {Integer.MAX_VALUE, 0};
        // how far the tilted disc reaches along each axis
        double x = half * Math.sqrt(Math.max(0, 1 - normal.x * normal.x)) + thick * Math.abs(normal.x);
        double y = half * Math.sqrt(Math.max(0, 1 - normal.y * normal.y)) + thick * Math.abs(normal.y);
        double z = half * Math.sqrt(Math.max(0, 1 - normal.z * normal.z)) + thick * Math.abs(normal.z);
        for (BlockPos pos : BlockPos.betweenClosed(
                BlockPos.containing(Math.min(a.x, b.x) - x, Math.min(a.y, b.y) - y, Math.min(a.z, b.z) - z),
                BlockPos.containing(Math.max(a.x, b.x) + x, Math.max(a.y, b.y) + y, Math.max(a.z, b.z) + z))) {
            Vec3 c = Vec3.atCenterOf(pos);
            double t = ab.lengthSqr() < 1e-6 ? 0 : Math.max(0, Math.min(1, c.subtract(a).dot(ab) / ab.lengthSqr()));
            Vec3 rel = c.subtract(a.add(ab.scale(t)));
            double height = rel.dot(normal);
            if (Math.abs(height) > thick) continue;
            Vec3 flat = rel.subtract(normal.scale(height));
            double out = flat.length();
            if (out > half || (ahead != null && rel.dot(ahead) < -.35 * half) || !ready(level, pos, false)) continue;
            remove(level, pos.immutable(), budget);
        }
    }

    /**
     * Exact round tunnel: walks slice by slice along the main axis and tests every block
     * in the slice, so no floating leftovers can remain inside the radius.
     */
    static void tunnel(ServerLevel level, Vec3 o, Vec3 d, double range, double radius, int duration) {
        double[] dv = {d.x, d.y, d.z}, ov = {o.x, o.y, o.z};
        int m = Math.abs(dv[0]) >= Math.abs(dv[1]) && Math.abs(dv[0]) >= Math.abs(dv[2]) ? 0 : Math.abs(dv[1]) >= Math.abs(dv[2]) ? 1 : 2;
        int a = (m + 1) % 3, b = (m + 2) % 3;
        double shell = radius;
        int half = (int) Math.ceil(shell / Math.abs(dv[m])) + 1;
        int sign = dv[m] >= 0 ? 1 : -1;
        int start = (int) Math.floor(ov[m]) - sign * 2;
        int end = (int) Math.floor(ov[m] + dv[m] * range);
        int slices = Math.abs(end - start) + 1;
        JOBS.add(new Job(level) {
            int k, i = -half, j = -half;

            @Override boolean run(int[] budget) {
                double allowed = range * age / duration;
                while (budget[0] > 0 && budget[1] > 0) {
                    if (k >= slices) return true;
                    int major = start + sign * k;
                    double t = (major + .5 - ov[m]) / dv[m];
                    if (t > allowed) return false;
                    int[] c = new int[3];
                    c[m] = major;
                    c[a] = (int) Math.floor(ov[a] + dv[a] * t) + i;
                    c[b] = (int) Math.floor(ov[b] + dv[b] * t) + j;
                    budget[1]--;
                    double x = c[0] + .5 - o.x, y = c[1] + .5 - o.y, z = c[2] + .5 - o.z;
                    double along = x * d.x + y * d.y + z * d.z;
                    double dist = Math.sqrt(Math.max(0, x * x + y * y + z * z - along * along));
                    if (along >= -1 && along <= range && dist <= shell) {
                        BlockPos pos = new BlockPos(c[0], c[1], c[2]);
                        if (ready(level, pos, true)) {
                            if (dist <= radius) {
                                remove(level, pos, budget);
                            }
                        }
                    }
                    if (++j > half) { j = -half; if (++i > half) { i = -half; k++; } }
                }
                return false;
            }
        });
    }

    /** A flat fan cut following the recorded directions, spaced tightly enough to leave nothing behind. */
    static void sweep(ServerLevel level, Vec3 o, List<Vec3> dirs, double range, double radius, int duration) {
        double step = .55;
        List<Vec3> dense = new ArrayList<>();
        for (int i = 0; i + 1 < dirs.size(); i++) {
            int n = Math.max(1, (int) Math.ceil(dirs.get(i).distanceTo(dirs.get(i + 1)) * range / step));
            for (int k = 0; k < n && dense.size() < 6000; k++) dense.add(dirs.get(i).lerp(dirs.get(i + 1), k / (double) n).normalize());
        }
        dense.add(dirs.get(dirs.size() - 1));
        Vec3 plane = dirs.get(0).cross(dirs.get(dirs.size() - 1));
        Vec3 fixed = plane.lengthSqr() > 1e-3 ? plane.normalize() : null;
        int count = (int) Math.ceil(radius / step);
        JOBS.add(new Job(level) {
            int ray, offset = -count;
            double d = 0;

            @Override boolean run(int[] budget) {
                double allowed = range * age / duration;
                while (budget[0] > 0 && budget[1] > 0) {
                    if (d > range) return true;
                    if (d > allowed) return false;
                    // close to the eye the rays overlap, so only every few of them is needed
                    int stride = (int) Math.max(1, range / Math.max(1, d));
                    Vec3 dir = dense.get(ray);
                    Vec3 normal = fixed;
                    if (normal == null) {
                        Vec3 side = dir.cross(new Vec3(0, 1, 0));
                        side = side.lengthSqr() < 1e-4 ? new Vec3(1, 0, 0) : side.normalize();
                        normal = side.cross(dir).normalize();
                    }
                    double off = offset * step;
                    BlockPos pos = BlockPos.containing(o.add(dir.scale(d)).add(normal.scale(off)));
                    budget[1]--;
                    if (ready(level, pos, true)) {
                        if (Math.abs(off) <= radius) {
                            remove(level, pos, budget);
                        }
                    }
                    if (++offset > count) {
                        offset = -count;
                        // the last ray is the edge of the swing and is never skipped
                        if (ray == dense.size() - 1) { ray = 0; d += step; }
                        else ray = Math.min(dense.size() - 1, ray + stride);
                    }
                }
                return false;
            }
        });
    }

    /**
     * R skill terrain: everything within 120 dissolves, as one round front racing outwards.
     * Blocks are first noted down by their distance from the centre, then removed nearest first,
     * never spending more than part of a tick on it.
     */
    static void nova(ServerLevel level, Vec3 c) {
        final int radius = 120, speed = 6; // blocks the front may advance per tick
        final long time = 22_000_000L; // nanoseconds per tick
        List<int[]> sections = new ArrayList<>();
        int sx = (int) Math.floor(c.x) >> 4, sy = (int) Math.floor(c.y) >> 4, sz = (int) Math.floor(c.z) >> 4;
        int reach = radius / 16 + 1;
        for (int x = sx - reach; x <= sx + reach; x++)
            for (int y = sy - reach; y <= sy + reach; y++)
                for (int z = sz - reach; z <= sz + reach; z++) {
                    if (y < level.getMinSection() || y >= level.getMaxSection()) continue;
                    // distance to the nearest point of the section, not its middle
                    double dx = Math.max(0, Math.max(x * 16 - c.x, c.x - x * 16 - 16));
                    double dy = Math.max(0, Math.max(y * 16 - c.y, c.y - y * 16 - 16));
                    double dz = Math.max(0, Math.max(z * 16 - c.z, c.z - z * 16 - 16));
                    int near = (int) Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (near <= radius) sections.add(new int[]{x, y, z, near});
                }
        sections.sort(Comparator.comparingInt(a -> a[3]));
        LongArrayList[] shells = new LongArrayList[radius + 4];
        for (int i = 0; i < shells.length; i++) shells[i] = new LongArrayList();
        JOBS.add(new Job(level) {
            int section, shell, index;

            @Override boolean run(int[] budget) {
                long stop = System.nanoTime() + time;
                int front = age * speed;
                BlockPos.MutableBlockPos pos = new BlockPos.MutableBlockPos();
                while (budget[0] > 0 && System.nanoTime() < stop) {
                    // every section that can hold a block of this shell has to be read first
                    if (section < sections.size() && sections.get(section)[3] <= shell + 1) {
                        note(sections.get(section++));
                        continue;
                    }
                    if (shell >= shells.length) return true;
                    if (shell > front) return false;
                    LongArrayList list = shells[shell];
                    for (int n = 0; n < 256 && index < list.size() && budget[0] > 0; n++)
                        remove(level, pos.set(list.getLong(index++)).immutable(), budget);
                    if (index >= list.size()) {
                        shells[shell++] = null;
                        index = 0;
                    }
                }
                return false;
            }

            private void note(int[] s) {
                var chunk = level.getChunk(s[0], s[2]);
                var blocks = chunk.getSection(level.getSectionIndexFromSectionY(s[1]));
                if (blocks.hasOnlyAir()) return;
                for (int i = 0; i < 4096; i++) {
                    int lx = i & 15, ly = i >> 8, lz = i >> 4 & 15;
                    if (blocks.getBlockState(lx, ly, lz).isAir()) continue;
                    int x = s[0] * 16 + lx, y = s[1] * 16 + ly, z = s[2] * 16 + lz;
                    double dx = x + .5 - c.x, dy = y + .5 - c.y, dz = z + .5 - c.z;
                    double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
                    if (dist > radius) continue;
                    // a ragged edge, so the front crumbles instead of slicing
                    int at = Math.max(shell, (int) (dist + RANDOM.nextDouble() * 3));
                    shells[at].add(BlockPos.asLong(x, y, z));
                }
            }
        });
    }
}
