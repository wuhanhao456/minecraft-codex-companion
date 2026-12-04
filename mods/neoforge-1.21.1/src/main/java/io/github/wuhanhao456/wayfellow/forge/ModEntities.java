package io.github.wuhanhao456.wayfellow.forge;

import io.github.wuhanhao456.wayfellow.WayfellowMod;
import net.minecraft.world.entity.EntityType;
import net.minecraft.world.entity.MobCategory;
import net.neoforged.neoforge.registries.DeferredRegister;
import net.minecraft.core.registries.Registries;
import net.neoforged.neoforge.registries.DeferredHolder;

public final class ModEntities {
    public static final DeferredRegister<EntityType<?>> ENTITY_TYPES =
        DeferredRegister.create(Registries.ENTITY_TYPE, WayfellowMod.MOD_ID);

    public static final DeferredHolder<EntityType<?>, EntityType<WayfellowNpcEntity>> COMPANION_NPC = ENTITY_TYPES.register(
        "companion",
        () -> EntityType.Builder.of(WayfellowNpcEntity::new, MobCategory.CREATURE)
            .sized(0.6F, 1.8F)
            .clientTrackingRange(10)
            .updateInterval(2)
            .build("companion")
    );

    private ModEntities() {
    }
}
