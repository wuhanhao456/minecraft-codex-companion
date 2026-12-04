package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.world.entity.EntityType;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.neoforge.event.entity.EntityAttributeCreationEvent;
import net.neoforged.neoforge.event.entity.EntityAttributeModificationEvent;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.capabilities.Capabilities;
import net.neoforged.neoforge.capabilities.RegisterCapabilitiesEvent;

@EventBusSubscriber(modid = WayfellowMod.MOD_ID, bus = EventBusSubscriber.Bus.MOD)
public final class ForgeModEvents {
    private ForgeModEvents() {
    }

    @SubscribeEvent
    public static void createAttributes(EntityAttributeCreationEvent event) {
        event.put(ModEntities.COMPANION_NPC.get(), WayfellowNpcEntity.createAttributes().build());
    }

    /**
     * Gives the companion every modded attribute players have (Ars Nouveau's max mana and spell
     * damage, for example, are added to players only), so equipment and Curios bonuses for those
     * attributes land on the NPC instead of being dropped. Runs last so other mods' additions are
     * seen; vanilla player-only attributes are left out because the NPC is not a player.
     */
    @SubscribeEvent(priority = EventPriority.LOWEST)
    public static void addPlayerAttributes(EntityAttributeModificationEvent event) {
        EntityType<WayfellowNpcEntity> npc = ModEntities.COMPANION_NPC.get();
        BuiltInRegistries.ATTRIBUTE.holders().forEach(attribute -> {
            if ("minecraft".equals(attribute.key().location().getNamespace())) return;
            if (event.has(EntityType.PLAYER, attribute) && !event.has(npc, attribute)) event.add(npc, attribute);
        });
    }

    @SubscribeEvent
    public static void registerCapabilities(RegisterCapabilitiesEvent event) {
        event.registerEntity(
            Capabilities.ItemHandler.ENTITY,
            ModEntities.COMPANION_NPC.get(),
            (npc, context) -> npc.inventoryHandler()
        );
    }
}
