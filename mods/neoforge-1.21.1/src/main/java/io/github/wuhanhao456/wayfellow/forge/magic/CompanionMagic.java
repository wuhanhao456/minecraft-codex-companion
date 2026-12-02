package io.github.wuhanhao456.wayfellow.forge.magic;

import io.github.wuhanhao456.wayfellow.forge.WayfellowNpcEntity;
import io.github.wuhanhao456.wayfellow.forge.CompanionIdentity;
import io.github.wuhanhao456.wayfellow.forge.CompanionServerPolicy;
import io.github.wuhanhao456.wayfellow.forge.equipment.CompanionEquipment;
import io.github.wuhanhao456.wayfellow.forge.equipment.CuriosBridge;
import com.mojang.authlib.GameProfile;
import net.minecraft.core.Holder;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.nbt.CompoundTag;
import net.minecraft.nbt.Tag;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.InteractionHand;
import net.minecraft.world.entity.EquipmentSlot;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.effect.MobEffectInstance;
import net.minecraft.world.entity.ai.attributes.Attribute;
import net.minecraft.world.entity.ai.attributes.AttributeInstance;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.GameType;
import net.minecraft.world.phys.Vec3;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.util.FakePlayer;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * Spellcasting state of one companion NPC.
 *
 * <p>The companion owns a private {@link FakePlayer} with its owner's profile. Magic mods see
 * that player cast: mana, cooldowns, spell events, protection mods and summon ownership follow
 * the mods' own player code paths. The FakePlayer stands where the NPC stands and, before every
 * cast and once a second, takes on everything that boosts the NPC: armor, the item in each hand,
 * Curios accessories, the spellbook it carries and its potion effects (see {@link #mirrorEquipment}).
 * The NPC is not pickable while a cast is resolved so the mod's aim ray does not stop on the
 * companion itself.
 */
public final class CompanionMagic {
    private static final List<MagicAdapter> ADAPTERS = loadAdapters();
    /** Every companion's caster player, so events can tell companion spells from the owner's own. */
    private static final Set<FakePlayer> CASTERS = java.util.Collections.newSetFromMap(new java.util.WeakHashMap<>());
    private static final int SPELL_CACHE_TICKS = 20;

    private final WayfellowNpcEntity npc;
    private @Nullable FakePlayer caster;
    private CompoundTag pendingRestore = new CompoundTag();
    private @Nullable Session session;
    private long lastCombatCastTick = Long.MIN_VALUE / 2;
    private final Map<String, Long> buffUseTicks = new HashMap<>();
    /** Bonuses copied onto the caster player. */
    private final CompanionEquipment.Mirror casterBonuses = new CompanionEquipment.Mirror();
    /** Bonuses of the virtual spellbook slot on the NPC itself (spells the NPC casts as itself). */
    private final CompanionEquipment.Mirror npcSpellbookBonuses = new CompanionEquipment.Mirror();
    private ItemStack npcSpellbook = ItemStack.EMPTY;
    /** The item a cast is being started from, while the adapter's {@code begin} runs. */
    private @Nullable ItemStack startingSource;
    private List<MagicAdapter.KnownSpell> cachedSpells = List.of();
    private long cachedSpellsTick;
    private boolean spellsCached;
    private String lastResult = "";
    private long sessionCounter;
    /**
     * Casts a task is waiting on, by session id; the final result stays here until the task
     * reads it with {@link #takeResult} or forgets it, however many other casts happen meanwhile.
     */
    private final Map<Long, String> trackedResults = new HashMap<>();
    /** Free slot for the adapter running the current cast. */
    public @Nullable Object adapterState;

    private record Session(long id, MagicAdapter adapter, MagicAdapter.KnownSpell spell, MagicAdapter.Aim aim, long startedTick, ItemStack source) {
    }

    public CompanionMagic(WayfellowNpcEntity npc) {
        this.npc = npc;
    }

    private static List<MagicAdapter> loadAdapters() {
        List<MagicAdapter> adapters = new ArrayList<>();
        ModList mods = ModList.get();
        if (mods == null) return List.of();
        try {
            if (mods.isLoaded(MagicSpellPolicy.IRONS)) adapters.add(new IronsSpellsAdapter());
        } catch (RuntimeException | LinkageError ignored) {
            // Incompatible Iron's Spells build: spellcasting from it stays off.
        }
        try {
            if (mods.isLoaded(MagicSpellPolicy.ARS)) adapters.add(new ArsNouveauAdapter());
        } catch (RuntimeException | LinkageError ignored) {
            // Incompatible Ars Nouveau build.
        }
        return List.copyOf(adapters);
    }

    /** True when {@code player} is the private caster of some companion. */
    public static boolean isCompanionCaster(@Nullable Object player) {
        if (!(player instanceof FakePlayer fake)) return false;
        synchronized (CASTERS) {
            return CASTERS.contains(fake);
        }
    }

    /** True when at least one supported magic mod is installed. */
    public static boolean anyModLoaded() {
        return !ADAPTERS.isEmpty();
    }

    public static List<String> loadedMods() {
        return ADAPTERS.stream().map(MagicAdapter::modId).toList();
    }

    public WayfellowNpcEntity npc() {
        return npc;
    }

    public ServerLevel level() {
        return (ServerLevel) npc.level();
    }

    public boolean creative() {
        return npc.creativeResources();
    }

    public static MagicSpellPolicy.Settings settings() {
        CompanionServerPolicy policy = CompanionServerPolicy.get();
        return new MagicSpellPolicy.Settings(
            policy.allowSpellcasting,
            policy.allowBlockAlteringSpells,
            Set.copyOf(policy.spellBlacklist),
            policy.maxSpellLevel,
            Set.copyOf(policy.blockAlteringSpells),
            Set.copyOf(policy.trustedSpells)
        );
    }

    // ---------------------------------------------------------------- caster player

    /** The companion's FakePlayer, created on first use with the owner's profile. */
    public FakePlayer caster() {
        ServerLevel level = level();
        // The owner's identity, kept while they are offline, so a running cast, its cooldowns
        // and claim permissions stay with it.
        GameProfile wanted = CompanionIdentity.profile(npc);
        GameProfile profile = caster != null && caster.getUUID().equals(wanted.getId()) ? caster.getGameProfile() : wanted;
        if (caster != null && (caster.level() != level || !caster.getUUID().equals(profile.getId()))) {
            if (session != null) {
                // The old caster carried the cast; it cannot continue on a new player.
                finish(session, session.spell().displayName() + " 施法中断（施法者已更换）");
                session = null;
                adapterState = null;
            }
            CompoundTag carry = new CompoundTag();
            FakePlayer previous = caster;
            for (MagicAdapter adapter : ADAPTERS) safely(() -> adapter.save(previous, carry));
            pendingRestore = carry;
            // The old player is dropped together with the modifiers that were copied onto it.
            casterBonuses.clear(previous);
            caster = null;
        }
        if (caster == null) {
            FakePlayer created = new FakePlayer(level, profile);
            caster = created;
            synchronized (CASTERS) {
                CASTERS.add(created);
            }
            CompoundTag restore = pendingRestore;
            mirrorEquipment(created);
            for (MagicAdapter adapter : ADAPTERS) safely(() -> adapter.restore(created, restore));
            pendingRestore = new CompoundTag();
        }
        return caster;
    }

    /** Places the caster at the NPC, aims it and gives it {@code mainHand} (a copy) and the NPC's equipment. */
    public FakePlayer prepareCaster(ItemStack mainHand, MagicAdapter.Aim aim) {
        FakePlayer player = caster();
        player.setPos(npc.getX(), npc.getY(), npc.getZ());
        player.setYRot(npc.getYRot());
        player.setXRot(npc.getXRot());
        player.setYHeadRot(npc.getYHeadRot());
        player.yBodyRot = npc.yBodyRot;
        player.setOnGround(npc.onGround());
        player.gameMode.changeGameModeForPlayer(creative() ? GameType.CREATIVE : GameType.SURVIVAL);
        player.getInventory().selected = 0;
        player.setItemInHand(InteractionHand.MAIN_HAND, mainHand.copy());
        mirrorEquipment(player);
        Vec3 target = aim.target();
        if (target != null) {
            aimAt(player, target);
            npc.getLookControl().setLookAt(target.x, target.y, target.z, 60.0F, 60.0F);
        }
        return player;
    }

    /** Runs a call into the magic mod with the NPC hidden from its aim rays. */
    public <T> T resolving(Supplier<T> action) {
        npc.beginMagicResolution();
        try {
            return action.get();
        } finally {
            npc.endMagicResolution();
        }
    }

    public void resolving(Runnable action) {
        resolving(() -> {
            action.run();
            return null;
        });
    }

    /**
     * Gives the caster player every bonus the NPC has, the way a player wearing the same things
     * would have them: armor (items and modifiers), the off-hand item, the main-hand item (the
     * item being cast from, or the NPC's weapon when that is a spellbook or nothing), Curios
     * accessories and the virtual spellbook slot, and the attribute modifiers of the NPC's potion
     * effects. The FakePlayer never ticks, so neither vanilla nor Curios applies these on its own.
     */
    private void mirrorEquipment(FakePlayer player) {
        casterBonuses.clear(player);
        int[] slots = {WayfellowNpcEntity.HEAD_SLOT, WayfellowNpcEntity.CHEST_SLOT, WayfellowNpcEntity.LEGS_SLOT, WayfellowNpcEntity.FEET_SLOT};
        EquipmentSlot[] equipment = {EquipmentSlot.HEAD, EquipmentSlot.CHEST, EquipmentSlot.LEGS, EquipmentSlot.FEET};
        for (int index = 0; index < slots.length; index++) {
            ItemStack armor = npc.inventory().getStackInSlot(slots[index]);
            EquipmentSlot slot = equipment[index];
            player.getInventory().armor.set(slot.getIndex(), armor.copy());
            if (!armor.isEmpty()) armor.forEachModifier(slot, (attribute, modifier) -> casterBonuses.add(player, attribute, modifier));
        }
        ItemStack offhand = npc.inventory().getStackInSlot(WayfellowNpcEntity.OFF_HAND_SLOT);
        player.setItemInHand(InteractionHand.OFF_HAND, offhand.copy());
        if (!offhand.isEmpty()) offhand.forEachModifier(EquipmentSlot.OFFHAND, (attribute, modifier) -> casterBonuses.add(player, attribute, modifier));

        ItemStack casting = castingSource();
        // A scroll or spell weapon being cast from is held like a player would; otherwise (a spellbook,
        // or no cast) the NPC's own weapon counts. Never the caster's hand, which keeps the last cast's item.
        ItemStack wielded = casting != null && !casting.isEmpty() && !CompanionEquipment.isSpellbook(casting)
            ? casting
            : npc.inventory().getStackInSlot(WayfellowNpcEntity.MAIN_HAND_SLOT);
        if (!wielded.isEmpty() && !CompanionEquipment.isSpellbook(wielded)) {
            wielded.forEachModifier(EquipmentSlot.MAINHAND, (attribute, modifier) -> casterBonuses.add(player, attribute, modifier));
        }

        List<CuriosBridge.Worn> worn = CompanionEquipment.worn(npc, casting);
        casterBonuses.addCurios(player, worn);
        CompanionEquipment.copyCurios(worn, player);

        for (MobEffectInstance effect : npc.getActiveEffects()) {
            effect.getEffect().value().createModifiers(effect.getAmplifier(),
                (attribute, modifier) -> casterBonuses.add(player, attribute, modifier));
        }
    }

    private @Nullable ItemStack castingSource() {
        return session != null ? session.source() : startingSource;
    }

    /**
     * Applies the virtual spellbook slot's bonuses to the NPC itself; its real Curios slots are
     * handled by Curios. Re-applied only when the counted book changes.
     */
    private void mirrorNpcSpellbook() {
        ItemStack book = CompanionEquipment.wornSpellbook(npc, castingSource());
        if (ItemStack.matches(book, npcSpellbook) && (book.isEmpty() || !npcSpellbookBonuses.isEmpty())) return;
        npcSpellbookBonuses.clear(npc);
        npcSpellbook = book.copy();
        if (!book.isEmpty()) {
            npcSpellbookBonuses.addCurios(npc, List.of(new CuriosBridge.Worn(CompanionEquipment.SPELLBOOK_SLOT, 0, book)));
        }
    }

    private static void aimAt(LivingEntity entity, Vec3 target) {
        Vec3 eye = entity.getEyePosition();
        double x = target.x - eye.x;
        double y = target.y - eye.y;
        double z = target.z - eye.z;
        double horizontal = Math.sqrt(x * x + z * z);
        float yaw = (float) (Math.toDegrees(Math.atan2(z, x)) - 90.0D);
        float pitch = (float) -Math.toDegrees(Math.atan2(y, horizontal));
        entity.setYRot(yaw);
        entity.setXRot(pitch);
        entity.setYHeadRot(yaw);
        entity.yRotO = yaw;
        entity.xRotO = pitch;
        entity.yHeadRotO = yaw;
        entity.yBodyRot = yaw;
    }

    /** Turns the visible NPC toward the target before it casts a spell on itself or nearby. */
    public void faceNpc(MagicAdapter.Aim aim) {
        Vec3 target = aim.target();
        if (target != null) aimAt(npc, target);
    }

    // ---------------------------------------------------------------- spells

    public List<MagicAdapter.KnownSpell> spells() {
        long now = npc.level().getGameTime();
        if (spellsCached && now >= cachedSpellsTick && now - cachedSpellsTick < SPELL_CACHE_TICKS) return cachedSpells;
        List<MagicAdapter.KnownSpell> spells = new ArrayList<>();
        for (MagicAdapter adapter : ADAPTERS) {
            try {
                spells.addAll(adapter.spells(this));
            } catch (RuntimeException | LinkageError ignored) {
                // The adapter no longer matches the installed mod.
            }
        }
        cachedSpells = List.copyOf(spells);
        cachedSpellsTick = now;
        spellsCached = true;
        return cachedSpells;
    }

    public void invalidateSpells() {
        spellsCached = false;
    }

    public Map<String, MagicAdapter.Mana> mana() {
        Map<String, MagicAdapter.Mana> result = new LinkedHashMap<>();
        for (MagicAdapter adapter : ADAPTERS) {
            try {
                result.put(adapter.modId(), adapter.mana(this));
            } catch (RuntimeException | LinkageError ignored) {
                result.put(adapter.modId(), MagicAdapter.Mana.NONE);
            }
        }
        return result;
    }

    public double manaFor(String mod) {
        MagicAdapter.Mana mana = mana().get(mod);
        return mana == null ? 0.0D : mana.current();
    }

    /** Finds a carried spell by id, display name or Ars book slot ("ars_nouveau:slot2"). */
    public Optional<MagicAdapter.KnownSpell> find(String query, @Nullable String mod) {
        String wanted = query.trim().toLowerCase(java.util.Locale.ROOT);
        for (MagicAdapter.KnownSpell spell : spells()) {
            if (mod != null && !mod.isBlank() && !spell.mod().equals(normalizeMod(mod))) continue;
            String id = spell.spellId().toLowerCase(java.util.Locale.ROOT);
            if (id.equals(wanted) || MagicSpellPolicy.path(id).equals(wanted)
                || spell.displayName().equalsIgnoreCase(query.trim())
                || id.startsWith(wanted + "/")) return Optional.of(spell);
        }
        return Optional.empty();
    }

    public static String normalizeMod(String mod) {
        return switch (mod.trim().toLowerCase(java.util.Locale.ROOT)) {
            case "irons", "iron", "irons_spellbooks", "铁魔法" -> MagicSpellPolicy.IRONS;
            case "ars", "ars_nouveau", "新生魔艺" -> MagicSpellPolicy.ARS;
            default -> mod.trim();
        };
    }

    public Optional<String> rejectReason(MagicAdapter.KnownSpell spell) {
        return MagicSpellPolicy.rejectReason(spell.candidate(manaFor(spell.mod())), settings(), creative());
    }

    /** Starts casting {@code spell}; returns the reason when it cannot. */
    public Optional<String> cast(MagicAdapter.KnownSpell spell, MagicAdapter.Aim aim) {
        if (session != null) return Optional.of("正在施放 " + session.spell().displayName());
        // The inventory may have changed since the spell list was cached: re-read it so the role,
        // cost and policy checks belong to the book or scroll that is really in that slot now.
        Optional<MagicAdapter.KnownSpell> fresh = refreshed(spell);
        if (fresh.isEmpty()) return Optional.of(spell.displayName() + " 已不在原来的格子里，请重新查看法术");
        spell = fresh.get();
        ItemStack source = npc.inventory().getStackInSlot(spell.inventorySlot()).copyWithCount(1);
        startingSource = source;
        Optional<String> failure;
        MagicAdapter adapter;
        try {
            // The book being cast from counts as the worn one, also for the NPC's own self-cast spells.
            mirrorNpcSpellbook();
            mirrorEquipment(caster());
            Optional<String> rejected = rejectReason(spell);
            if (rejected.isPresent()) return rejected;
            adapter = adapter(spell.mod());
            if (adapter == null) return Optional.of("未安装 " + spell.mod());
            try {
                failure = adapter.begin(this, spell, aim);
            } catch (RuntimeException | LinkageError error) {
                failure = Optional.of(adapter.label() + " 施法接口与当前版本不兼容：" + error.getClass().getSimpleName());
            }
        } finally {
            startingSource = null;
        }
        if (failure.isPresent()) {
            lastResult = failure.get();
            return failure;
        }
        session = new Session(++sessionCounter, adapter, spell, aim, npc.level().getGameTime(), source);
        if (spell.role() == MagicSpellPolicy.Role.SELF) buffUseTicks.put(spell.spellId(), npc.level().getGameTime());
        lastResult = "正在施放 " + spell.displayName();
        return Optional.empty();
    }

    private Optional<MagicAdapter.KnownSpell> refreshed(MagicAdapter.KnownSpell spell) {
        invalidateSpells();
        for (MagicAdapter.KnownSpell candidate : spells()) {
            if (candidate.mod().equals(spell.mod()) && candidate.spellId().equals(spell.spellId())
                && candidate.inventorySlot() == spell.inventorySlot() && candidate.bookSlot() == spell.bookSlot()) {
                return Optional.of(candidate);
            }
        }
        return Optional.empty();
    }

    /** Id of the running cast, or 0 when none is running. */
    public long currentSessionId() {
        return session == null ? 0L : session.id();
    }

    /** Id of the cast started by the last successful {@link #cast}. */
    public long lastStartedSessionId() {
        return sessionCounter;
    }

    /** Keeps the result of cast {@code sessionId} until {@link #takeResult} or {@link #forgetResult}. */
    public void trackResult(long sessionId) {
        if (sessionId > 0) trackedResults.putIfAbsent(sessionId, null);
    }

    /** Final result of a tracked cast, removed once read; null while it runs or when untracked. */
    public @Nullable String takeResult(long sessionId) {
        String result = trackedResults.get(sessionId);
        if (result != null) trackedResults.remove(sessionId);
        return result;
    }

    public void forgetResult(long sessionId) {
        trackedResults.remove(sessionId);
    }

    private void finish(Session finished, String result) {
        lastResult = result;
        if (trackedResults.containsKey(finished.id())) trackedResults.put(finished.id(), result);
    }

    public boolean casting() {
        return session != null;
    }

    public @Nullable MagicAdapter.KnownSpell currentSpell() {
        return session == null ? null : session.spell();
    }

    public String lastResult() {
        return lastResult;
    }

    public void cancel() {
        Session current = session;
        session = null;
        try {
            // The adapter reads its own state to finish the mod's cast, so clear it only afterwards.
            if (current != null) safely(() -> current.adapter().cancel(this));
        } finally {
            adapterState = null;
            if (current != null) finish(current, current.spell().displayName() + " 施法已取消");
        }
    }

    /** Called once per server tick by the NPC. */
    public void tick() {
        if (ADAPTERS.isEmpty() || !(npc.level() instanceof ServerLevel)) return;
        long now = npc.level().getGameTime();
        if (now % 20 == 0) mirrorNpcSpellbook();
        if (caster != null || session != null) {
            // Equipment can raise max mana or regeneration: keep the caster's attributes in step.
            if (now % 20 == 0 && caster != null) mirrorEquipment(caster);
            for (MagicAdapter adapter : ADAPTERS) safely(() -> adapter.tickResources(this, now));
        } else if (now % 100 == 0) {
            // Mana regenerates even before the first cast once the companion carries magic items.
            if (!spells().isEmpty()) caster();
        }
        Session current = session;
        if (current == null) return;
        boolean running;
        try {
            LivingEntity target = current.aim().entity();
            if (target != null && !target.isAlive() && !current.adapter().resolvesImmediately()) {
                // Finish the mod's own casting state before the session (and its adapter state) is dropped.
                safely(() -> current.adapter().cancel(this));
                running = false;
                lastResult = "目标已消失，" + current.spell().displayName() + " 施法中断";
            } else {
                running = current.adapter().tickCast(this, current.spell(), current.aim());
            }
        } catch (RuntimeException | LinkageError error) {
            running = false;
            lastResult = "施法中断：" + error.getClass().getSimpleName();
        }
        if (running && now - current.startedTick() > MagicSpellPolicy.MAX_CAST_TICKS) {
            safely(() -> current.adapter().cancel(this));
            running = false;
            lastResult = current.spell().displayName() + " 施法超时，已中断";
        }
        if (!running) {
            session = null;
            adapterState = null;
            if (lastResult.startsWith("正在施放")) {
                // Only a cast that ran to the end spends a scroll and counts as done.
                if (current.spell().scroll()) consumeScroll(current.spell(), current.source());
                lastResult = "已施放 " + current.spell().displayName();
            }
            finish(current, lastResult);
            invalidateSpells();
        }
    }

    /**
     * Spends the scroll the cast was started from. The slot may have changed while the spell
     * charged, so only a stack that is still that same scroll is shrunk; if it moved, the first
     * matching stack is used, and if it is gone nothing else is touched.
     */
    private void consumeScroll(MagicAdapter.KnownSpell spell, ItemStack scroll) {
        if (scroll.isEmpty()) return;
        int slot = spell.inventorySlot();
        if (!ItemStack.isSameItemSameComponents(npc.inventory().getStackInSlot(slot), scroll)) {
            slot = -1;
            for (int index = 0; index < WayfellowNpcEntity.INVENTORY_SIZE; index++) {
                if (ItemStack.isSameItemSameComponents(npc.inventory().getStackInSlot(index), scroll)) {
                    slot = index;
                    break;
                }
            }
            if (slot < 0) return;
        }
        ItemStack stack = npc.inventory().getStackInSlot(slot).copy();
        stack.shrink(1);
        npc.inventory().setStackInSlot(slot, stack);
    }

    // ---------------------------------------------------------------- combat

    /**
     * One combat step: casts a heal, buff or attack spell when one fits and the cast interval
     * has passed. Returns true while a cast is running or was just started, so the caller skips
     * its melee swing this tick.
     */
    public boolean combatStep(@Nullable LivingEntity target, MagicSpellPolicy.Mode mode, boolean allowScrolls) {
        if (session != null) return true;
        if (mode == MagicSpellPolicy.Mode.OFF || ADAPTERS.isEmpty()) return false;
        long now = npc.level().getGameTime();
        if (now - lastCombatCastTick < MagicSpellPolicy.COMBAT_CAST_INTERVAL_TICKS) return false;
        List<MagicAdapter.KnownSpell> spells = spells();
        if (spells.isEmpty()) return false;
        Map<String, MagicAdapter.Mana> mana = mana();
        List<MagicSpellPolicy.Candidate> candidates = new ArrayList<>();
        Map<MagicSpellPolicy.Candidate, MagicAdapter.KnownSpell> bySpell = new HashMap<>();
        for (MagicAdapter.KnownSpell spell : spells) {
            MagicAdapter.Mana pool = mana.getOrDefault(spell.mod(), MagicAdapter.Mana.NONE);
            MagicSpellPolicy.Candidate candidate = spell.candidate(pool.current());
            candidates.add(candidate);
            bySpell.put(candidate, spell);
        }
        Set<String> recentBuffs = new HashSet<>();
        buffUseTicks.forEach((id, tick) -> {
            if (now - tick < MagicSpellPolicy.BUFF_REPEAT_TICKS) recentBuffs.add(id);
        });
        double distance = target == null ? Double.MAX_VALUE : npc.distanceTo(target);
        float health = npc.getMaxHealth() <= 0 ? 1.0F : npc.getHealth() / npc.getMaxHealth();
        Optional<MagicSpellPolicy.Candidate> choice = MagicSpellPolicy.chooseForCombat(
            candidates, target == null ? MagicSpellPolicy.Mode.SUPPORT : mode, distance, health, recentBuffs,
            settings(), allowScrolls, creative());
        if (choice.isEmpty()) return false;
        MagicAdapter.KnownSpell spell = bySpell.get(choice.get());
        MagicAdapter.Aim aim = spell.role() == MagicSpellPolicy.Role.ATTACK && target != null
            ? new MagicAdapter.Aim(target, null)
            : MagicAdapter.Aim.SELF;
        lastCombatCastTick = now;
        return cast(spell, aim).isEmpty();
    }

    // ---------------------------------------------------------------- persistence

    public void save(CompoundTag tag) {
        CompoundTag magic = new CompoundTag();
        FakePlayer current = caster;
        if (current != null) {
            for (MagicAdapter adapter : ADAPTERS) safely(() -> adapter.save(current, magic));
        } else {
            magic.merge(pendingRestore);
        }
        if (!magic.isEmpty()) tag.put("WayfellowMagic", magic);
    }

    public void load(CompoundTag tag) {
        if (tag.contains("WayfellowMagic", Tag.TAG_COMPOUND)) pendingRestore = tag.getCompound("WayfellowMagic").copy();
    }

    /** One-line summary used by inspect-magic and the NPC snapshot. */
    public String describe() {
        if (ADAPTERS.isEmpty()) return "未安装铁魔法或新生魔艺";
        List<String> parts = new ArrayList<>();
        mana().forEach((mod, pool) -> parts.add(label(mod) + "法力 " + Math.round(pool.current()) + "/" + Math.round(pool.max())));
        List<MagicAdapter.KnownSpell> spells = spells();
        if (spells.isEmpty()) {
            parts.add("NPC 身上没有法术书、卷轴或施法物品");
        } else {
            List<String> names = new ArrayList<>();
            for (MagicAdapter.KnownSpell spell : spells) {
                if (names.size() >= 16) {
                    names.add("…");
                    break;
                }
                String note = rejectReason(spell).map(reason -> "（" + shortReason(reason) + "）").orElse("");
                names.add(spell.displayName() + " Lv" + spell.level() + (spell.scroll() ? "[卷轴]" : "") + note);
            }
            parts.add("可用法术：" + String.join("，", names));
        }
        List<String> bonuses = bonusSummary(6);
        if (!bonuses.isEmpty()) parts.add("装备加成：" + String.join("，", bonuses));
        if (session != null) parts.add("正在施放 " + session.spell().displayName());
        return String.join("；", parts);
    }

    /**
     * The caster's magic attributes that differ from their base value (spell power, max mana,
     * cooldown and cast-time reduction, resistances...), after copying the NPC's equipment onto it.
     */
    public List<String> bonusSummary(int limit) {
        if (ADAPTERS.isEmpty()) return List.of();
        FakePlayer player = caster();
        mirrorEquipment(player);
        Set<String> namespaces = new HashSet<>(loadedMods());
        List<String> parts = new ArrayList<>();
        for (Holder.Reference<Attribute> attribute : BuiltInRegistries.ATTRIBUTE.holders().toList()) {
            if (!namespaces.contains(attribute.key().location().getNamespace())) continue;
            AttributeInstance instance = player.getAttribute(attribute);
            if (instance == null) continue;
            double base = instance.getBaseValue();
            double value = instance.getValue();
            if (Math.abs(value - base) < 1.0E-4D) continue;
            if (parts.size() >= limit) {
                parts.add("…");
                break;
            }
            String name = attributeName(attribute);
            parts.add(Math.abs(base - 1.0D) < 1.0E-9D
                ? String.format(java.util.Locale.ROOT, "%s %+.0f%%", name, (value - 1.0D) * 100.0D)
                : String.format(java.util.Locale.ROOT, "%s %.1f", name, value));
        }
        return parts;
    }

    private static String attributeName(Holder<Attribute> attribute) {
        String key = attribute.value().getDescriptionId();
        String translated = net.minecraft.network.chat.Component.translatable(key).getString();
        return translated.equals(key) ? attribute.unwrapKey().map(id -> id.location().getPath()).orElse(key) : translated;
    }

    private static String shortReason(String reason) {
        if (reason.contains("冷却")) return "冷却中";
        if (reason.contains("法力不足")) return "法力不足";
        if (reason.contains("方块")) return "禁止改方块";
        if (reason.contains("禁用")) return "已禁用";
        if (reason.contains("无法安全")) return "不支持";
        return reason;
    }

    public static String label(String mod) {
        return switch (mod) {
            case MagicSpellPolicy.IRONS -> "铁魔法";
            case MagicSpellPolicy.ARS -> "新生魔艺";
            default -> mod;
        };
    }

    private static @Nullable MagicAdapter adapter(String mod) {
        for (MagicAdapter adapter : ADAPTERS) {
            if (adapter.modId().equals(mod)) return adapter;
        }
        return null;
    }

    /** True when {@code entity} is this companion's caster player. */
    public boolean isCaster(@Nullable Object entity) {
        return entity != null && entity == caster;
    }

    public @Nullable UUID casterUuid() {
        return caster == null ? null : caster.getUUID();
    }

    private static void safely(Runnable action) {
        try {
            action.run();
        } catch (RuntimeException | LinkageError ignored) {
            // A magic mod changed its API; keep the companion running without that feature.
        }
    }
}
