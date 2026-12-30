package com.whitemode.server;

import net.minecraft.core.HolderLookup;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.saveddata.SavedData;

/** She arrives by herself on the hundredth day of the world, once. */
final class ReaperSpawner {
    private static final class Data extends SavedData {
        boolean spawned;

        static Data load(CompoundTag tag, HolderLookup.Provider registries) {
            Data d = new Data();
            d.spawned = tag.getBoolean("spawned");
            return d;
        }

        @Override
        public CompoundTag save(CompoundTag tag, HolderLookup.Provider registries) {
            tag.putBoolean("spawned", spawned);
            return tag;
        }
    }

    static void tick(MinecraftServer server) {
        if (server.getTickCount() % 100 != 0) return;
        ServerLevel level = server.overworld();
        if (level.getDayTime() < 99 * 24000L) return;
        Data data = level.getDataStorage().computeIfAbsent(new SavedData.Factory<>(Data::new, Data::load), "whitemode_ender");
        if (data.spawned) return;
        for (ServerPlayer p : level.players()) {
            if (!p.isAlive() || p.isCreative() || p.isSpectator()) continue;
            Reaper.summon(level, p);
            data.spawned = true;
            data.setDirty();
            return;
        }
    }
}
