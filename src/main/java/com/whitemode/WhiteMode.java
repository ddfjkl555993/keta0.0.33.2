package com.whitemode;

import com.whitemode.server.Reaper;
import com.whitemode.server.ServerEvents;
import net.minecraft.core.registries.Registries;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.registries.DeferredHolder;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.ai.attributes.RangedAttribute;
import net.minecraft.world.item.Item;
import net.minecraft.world.item.Rarity;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.fml.event.lifecycle.FMLCommonSetupEvent;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.registries.DeferredItem;
import net.neoforged.neoforge.registries.DeferredRegister;

@Mod(WhiteMode.ID)
public class WhiteMode {
    public static final String ID = "whitemode";
    public static final DeferredRegister<EntityType<?>> ENTITIES = DeferredRegister.create(Registries.ENTITY_TYPE, ID);
    public static final DeferredHolder<EntityType<?>, EntityType<Reaper>> REAPER = ENTITIES.register("world_ender",
            () -> EntityType.Builder.<Reaper>of(Reaper::new, MobCategory.MONSTER).sized(1.2f, 4.14f).eyeHeight(3.7f)
                    .fireImmune().clientTrackingRange(16).updateInterval(1).build(ID + ":world_ender"));
    public static final DeferredRegister.Items ITEMS = DeferredRegister.createItems(ID);
    public static final DeferredItem<Item> SWORD = ITEMS.register("glass_sword",
            () -> new Item(new Item.Properties().stacksTo(1).fireResistant().rarity(Rarity.EPIC)));

    public WhiteMode(IEventBus modBus, ModContainer container) {
        ITEMS.register(modBus);
        ENTITIES.register(modBus);
        modBus.addListener((EntityAttributeCreationEvent e) -> e.put(REAPER.get(), Reaper.attributes().build()));
        modBus.addListener(Net::register);
        // vanilla caps max health at 1024; raise the cap (needs the access transformer)
        modBus.addListener((FMLCommonSetupEvent e) -> e.enqueueWork(() ->
                ((RangedAttribute) Attributes.MAX_HEALTH.value()).maxValue = 1_000_000.0));
        container.registerConfig(ModConfig.Type.COMMON, Config.SPEC);
        ServerEvents.register(NeoForge.EVENT_BUS);
    }
}
