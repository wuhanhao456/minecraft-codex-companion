package io.github.wuhanhao456.wayfellow.forge.magic;

import net.minecraft.nbt.CompoundTag;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.phys.Vec3;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Optional;

/**
 * One magic mod as seen by the companion. Adapters call the mod's own API reflectively, so
 * the bridge builds and runs without the mod; a mismatch disables that adapter only.
 *
 * <p>Attack spells are cast through {@link CompanionMagic#caster()}, a FakePlayer that carries
 * the owner's profile: the mod sees a real player, so its mana, cooldowns, events, claims and
 * summon ownership work as they do for the owner. Spells that land on the caster (heals, buffs)
 * are cast by the visible NPC itself so the companion receives them.
 */
public interface MagicAdapter {
    /** Mod id, also the namespace of the spell ids this adapter reports. */
    String modId();

    /** Short label for messages, such as "铁魔法". */
    String label();

    /** Spells the companion can cast from the books, scrolls and casting items it carries. */
    List<KnownSpell> spells(CompanionMagic magic);

    Mana mana(CompanionMagic magic);

    /** Starts a cast, or returns the reason it could not start. */
    Optional<String> begin(CompanionMagic magic, KnownSpell spell, Aim aim);

    /** True when {@link #begin} already resolves the whole spell, so a target dying afterwards does not interrupt it. */
    default boolean resolvesImmediately() {
        return false;
    }

    /** Advances the running cast by one tick; false once it has finished. */
    boolean tickCast(CompanionMagic magic, KnownSpell spell, Aim aim);

    void cancel(CompanionMagic magic);

    /** Mana regeneration and cooldown timers, every server tick. */
    void tickResources(CompanionMagic magic, long gameTime);

    void save(FakePlayer caster, CompoundTag tag);

    /** Called once after the caster player is created, with the values {@link #save} wrote. */
    void restore(FakePlayer caster, CompoundTag tag);

    record Mana(double current, double max) {
        public static final Mana NONE = new Mana(0.0D, 0.0D);
    }

    /**
     * A castable spell found in the companion's inventory.
     *
     * @param inventorySlot NPC inventory slot holding the book, scroll or casting item
     * @param bookSlot spell index inside that item
     */
    record KnownSpell(
        String mod,
        String spellId,
        String displayName,
        int level,
        int inventorySlot,
        int bookSlot,
        boolean scroll,
        MagicSpellPolicy.Role role,
        boolean blockAltering,
        double manaCost,
        boolean onCooldown,
        double range,
        String source
    ) {
        public MagicSpellPolicy.Candidate candidate(double manaAvailable) {
            return new MagicSpellPolicy.Candidate(mod, spellId, level, role, blockAltering, scroll, manaCost,
                manaAvailable, onCooldown, range);
        }
    }

    /** What a cast is aimed at: an entity, a point, or the caster itself. */
    record Aim(@Nullable LivingEntity entity, @Nullable Vec3 point) {
        public static final Aim SELF = new Aim(null, null);

        public boolean self() {
            return entity == null && point == null;
        }

        public @Nullable Vec3 target() {
            if (entity != null) return entity.getBoundingBox().getCenter();
            return point;
        }
    }
}
