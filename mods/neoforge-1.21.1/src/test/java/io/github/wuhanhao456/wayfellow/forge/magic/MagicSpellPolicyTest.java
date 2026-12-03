package io.github.wuhanhao456.wayfellow.forge.magic;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

final class MagicSpellPolicyTest {
    private static MagicSpellPolicy.Candidate irons(String path, int level, double cost, double mana) {
        String id = "irons_spellbooks:" + path;
        return new MagicSpellPolicy.Candidate(MagicSpellPolicy.IRONS, id, level, MagicSpellPolicy.ironsRole(id),
            MagicSpellPolicy.ironsBlockAltering(id), false, cost, mana, false, MagicSpellPolicy.ironsRange(id));
    }

    private static MagicSpellPolicy.Candidate scroll(MagicSpellPolicy.Candidate candidate) {
        return new MagicSpellPolicy.Candidate(candidate.mod(), candidate.spellId(), candidate.level(), candidate.role(),
            candidate.blockAltering(), true, candidate.manaCost(), candidate.manaAvailable(), candidate.onCooldown(), candidate.range());
    }

    private static Optional<MagicSpellPolicy.Candidate> choose(List<MagicSpellPolicy.Candidate> candidates, double distance,
                                                               float health, MagicSpellPolicy.Mode mode) {
        return MagicSpellPolicy.chooseForCombat(candidates, mode, distance, health, Set.of(),
            MagicSpellPolicy.Settings.DEFAULT, false, false);
    }

    @Test
    void classifiesIronsSpells() {
        assertEquals(MagicSpellPolicy.Role.ATTACK, MagicSpellPolicy.ironsRole("irons_spellbooks:fireball"));
        assertEquals(MagicSpellPolicy.Role.SELF, MagicSpellPolicy.ironsRole("irons_spellbooks:heal"));
        assertEquals(MagicSpellPolicy.Role.ALLY_AREA, MagicSpellPolicy.ironsRole("irons_spellbooks:healing_circle"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("irons_spellbooks:teleport"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("irons_spellbooks:recall"));
        assertTrue(MagicSpellPolicy.ironsBlockAltering("irons_spellbooks:touch_dig"));
        assertEquals(MagicSpellPolicy.MELEE_SPELL_RANGE, MagicSpellPolicy.ironsRange("irons_spellbooks:flaming_strike"));
        assertEquals(MagicSpellPolicy.DEFAULT_ATTACK_RANGE, MagicSpellPolicy.ironsRange("irons_spellbooks:icicle"));
    }

    @Test
    void classifiesArsSpellsByForm() {
        List<String> selfHeal = List.of("ars_nouveau:glyph_self", "ars_nouveau:glyph_heal");
        List<String> projectileHarm = List.of("ars_nouveau:glyph_projectile", "ars_nouveau:glyph_harm", "ars_nouveau:glyph_amplify");
        List<String> touchHeal = List.of("ars_nouveau:glyph_touch", "ars_nouveau:glyph_heal");
        List<String> blink = List.of("ars_nouveau:glyph_self", "ars_nouveau:glyph_blink");
        List<String> breakBlocks = List.of("ars_nouveau:glyph_projectile", "ars_nouveau:glyph_break");
        assertEquals(MagicSpellPolicy.Role.SELF, MagicSpellPolicy.arsRole(selfHeal));
        assertEquals(MagicSpellPolicy.Role.ATTACK, MagicSpellPolicy.arsRole(projectileHarm));
        assertEquals(MagicSpellPolicy.Role.SELF, MagicSpellPolicy.arsRole(touchHeal), "heals are never fired at enemies");
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.arsRole(blink));
        assertEquals(MagicSpellPolicy.Role.BLOCKED,
            MagicSpellPolicy.arsRole(List.of("ars_nouveau:glyph_self", "ars_nouveau:glyph_harm")),
            "a Self spell that harms would hit the companion");
        assertTrue(MagicSpellPolicy.arsBlockAltering(breakBlocks));
        assertFalse(MagicSpellPolicy.arsBlockAltering(projectileHarm));
        assertEquals(MagicSpellPolicy.DEFAULT_ATTACK_RANGE, MagicSpellPolicy.arsRange(projectileHarm));
        assertEquals(MagicSpellPolicy.MELEE_SPELL_RANGE, MagicSpellPolicy.arsRange(touchHeal));
        assertEquals("ars_nouveau:slot2/glyph_projectile+glyph_harm+glyph_amplify", MagicSpellPolicy.arsSpellId(2, projectileHarm));
    }

    @Test
    void rejectsDisabledBlockAlteringBlacklistedAndUnaffordableSpells() {
        MagicSpellPolicy.Candidate fireball = irons("fireball", 3, 40, 100);
        assertTrue(MagicSpellPolicy.rejectReason(fireball, MagicSpellPolicy.Settings.DEFAULT, false).isEmpty());
        assertTrue(MagicSpellPolicy.rejectReason(fireball, new MagicSpellPolicy.Settings(false, false, Set.of(), 0), false).isPresent());
        assertTrue(MagicSpellPolicy.rejectReason(fireball,
            new MagicSpellPolicy.Settings(true, false, Set.of("irons_spellbooks:fireball"), 0), false).isPresent());
        assertTrue(MagicSpellPolicy.rejectReason(fireball, new MagicSpellPolicy.Settings(true, false, Set.of(), 2), false).isPresent());
        MagicSpellPolicy.Candidate poor = irons("fireball", 3, 40, 10);
        assertTrue(MagicSpellPolicy.rejectReason(poor, MagicSpellPolicy.Settings.DEFAULT, false).orElseThrow().contains("法力不足"));
        assertTrue(MagicSpellPolicy.rejectReason(poor, MagicSpellPolicy.Settings.DEFAULT, true).isEmpty(), "creative ignores mana");
        MagicSpellPolicy.Candidate dig = irons("touch_dig", 1, 5, 100);
        assertTrue(MagicSpellPolicy.rejectReason(dig, MagicSpellPolicy.Settings.DEFAULT, false).isPresent());
        assertTrue(MagicSpellPolicy.rejectReason(dig, new MagicSpellPolicy.Settings(true, true, Set.of(), 0), false).isEmpty());
    }

    @Test
    void blacklistedArsGlyphBlocksEverySpellUsingIt() {
        String id = MagicSpellPolicy.arsSpellId(0, List.of("ars_nouveau:glyph_projectile", "ars_nouveau:glyph_explosion"));
        assertTrue(MagicSpellPolicy.blacklisted(id, Set.of("ars_nouveau:glyph_explosion")));
        assertFalse(MagicSpellPolicy.blacklisted(id, Set.of("ars_nouveau:glyph_harm")));
    }

    @Test
    void combatPrefersHealWhenHurtThenBuffsThenAttacksInRange() {
        MagicSpellPolicy.Candidate heal = irons("heal", 2, 20, 100);
        MagicSpellPolicy.Candidate haste = irons("haste", 1, 20, 100);
        MagicSpellPolicy.Candidate fireball = irons("fireball", 3, 40, 100);
        MagicSpellPolicy.Candidate strike = irons("flaming_strike", 5, 30, 100);
        List<MagicSpellPolicy.Candidate> all = List.of(heal, haste, fireball, strike);

        assertEquals(heal, choose(all, 10, 0.3F, MagicSpellPolicy.Mode.FULL).orElseThrow());
        assertEquals(haste, choose(all, 10, 0.9F, MagicSpellPolicy.Mode.FULL).orElseThrow());
        Optional<MagicSpellPolicy.Candidate> attack = MagicSpellPolicy.chooseForCombat(all, MagicSpellPolicy.Mode.FULL, 10, 0.9F,
            Set.of(haste.spellId()), MagicSpellPolicy.Settings.DEFAULT, false, false);
        assertEquals(fireball, attack.orElseThrow(), "flaming strike is out of range at 10 blocks");
        Optional<MagicSpellPolicy.Candidate> close = MagicSpellPolicy.chooseForCombat(all, MagicSpellPolicy.Mode.FULL, 3, 0.9F,
            Set.of(haste.spellId()), MagicSpellPolicy.Settings.DEFAULT, false, false);
        assertEquals(strike, close.orElseThrow(), "higher level wins when both are in range");
        assertTrue(MagicSpellPolicy.chooseForCombat(all, MagicSpellPolicy.Mode.SUPPORT, 3, 0.9F,
            Set.of(haste.spellId()), MagicSpellPolicy.Settings.DEFAULT, false, false).isEmpty());
        assertTrue(choose(all, 3, 0.1F, MagicSpellPolicy.Mode.OFF).isEmpty());
    }

    @Test
    void scrollsAreOnlySpentWhenAllowed() {
        MagicSpellPolicy.Candidate fireballScroll = scroll(irons("fireball", 3, 40, 100));
        assertTrue(choose(List.of(fireballScroll), 10, 1.0F, MagicSpellPolicy.Mode.FULL).isEmpty());
        assertEquals(fireballScroll, MagicSpellPolicy.chooseForCombat(List.of(fireballScroll), MagicSpellPolicy.Mode.FULL, 10, 1.0F,
            Set.of(), MagicSpellPolicy.Settings.DEFAULT, true, false).orElseThrow());
    }

    @Test
    void parsesModes() {
        assertEquals(MagicSpellPolicy.Mode.FULL, MagicSpellPolicy.Mode.parse(null, MagicSpellPolicy.Mode.FULL));
        assertEquals(MagicSpellPolicy.Mode.OFF, MagicSpellPolicy.Mode.parse("off", MagicSpellPolicy.Mode.FULL));
        assertEquals(MagicSpellPolicy.Mode.SUPPORT, MagicSpellPolicy.Mode.parse("Support", MagicSpellPolicy.Mode.FULL));
        assertEquals(MagicSpellPolicy.Mode.FULL, MagicSpellPolicy.Mode.parse("bogus", MagicSpellPolicy.Mode.FULL));
    }

    private static MagicSpellPolicy.Candidate addon(String id, boolean griefing) {
        return new MagicSpellPolicy.Candidate(MagicSpellPolicy.IRONS, id, 1, MagicSpellPolicy.ironsRole(id),
            MagicSpellPolicy.ironsBlockAltering(id, griefing), false, 10, 100, false, MagicSpellPolicy.ironsRange(id));
    }

    @Test
    void classifiesIronsAddonSpellsByNamespaceAndId() {
        assertTrue(MagicSpellPolicy.ironsBlockAltering("alshanex_familiars:ice_age"));
        assertTrue(MagicSpellPolicy.ironsBlockAltering("alshanex_familiars:fire_fist"));
        assertFalse(MagicSpellPolicy.ironsBlockAltering("gtbcs_geomancy_plus:petrivise"), "geomancy walls are entities");
        assertFalse(MagicSpellPolicy.ironsBlockAltering("iss_magicfromtheeast:jade_bullet"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("touhou_little_maid_spell:teleport_modified"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("gtbcs_geomancy_plus:seismic_surf"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("iss_magicfromtheeast:cloud_ride"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("alshanex_familiars:switcheroo"));
        assertEquals(MagicSpellPolicy.Role.SELF, MagicSpellPolicy.ironsRole("touhou_little_maid_spell:void_phase"));
        assertEquals(MagicSpellPolicy.MELEE_SPELL_RANGE, MagicSpellPolicy.ironsRange("iss_magicfromtheeast:calamity_cut"));
        // An add-on spell that shares a name with a core spell is not mistaken for it.
        assertEquals(MagicSpellPolicy.Role.ATTACK, MagicSpellPolicy.ironsRole("some_addon:heal_bolt"));
        assertFalse(MagicSpellPolicy.ironsVerified("some_addon:heal_bolt"));
        assertEquals(MagicSpellPolicy.Role.BLOCKED, MagicSpellPolicy.ironsRole("some_addon:shadow_step"), "movement words block unknown spells");
    }

    @Test
    void everyCheckedAddonSpellHasARule() {
        assertEquals(54, MagicSpellPolicy.IRONS_ADDON_SPELLS.size());
        MagicSpellPolicy.IRONS_ADDON_SPELLS.forEach((id, rule) -> {
            assertFalse(MagicSpellPolicy.ironsCore(id), id);
            assertTrue(rule.role() == MagicSpellPolicy.Role.BLOCKED || rule.role() == MagicSpellPolicy.Role.SELF || rule.range() > 0, id);
        });
    }

    @Test
    void unverifiedAddonSpellsCountAsBlockAlteringUntilTrusted() {
        MagicSpellPolicy.Candidate unknown = addon("some_addon:earth_wave", false);
        assertTrue(unknown.blockAltering());
        String reason = MagicSpellPolicy.rejectReason(unknown, MagicSpellPolicy.Settings.DEFAULT, false).orElseThrow();
        assertTrue(reason.contains("未核实"), reason);
        assertTrue(MagicSpellPolicy.rejectReason(unknown, new MagicSpellPolicy.Settings(true, true, Set.of(), 0), false).isEmpty());
        MagicSpellPolicy.Settings trusted = new MagicSpellPolicy.Settings(true, false, Set.of(), 0, Set.of(), Set.of("some_addon:earth_wave"));
        assertTrue(MagicSpellPolicy.rejectReason(unknown, trusted, false).isEmpty());
        MagicSpellPolicy.Settings trustedMod = new MagicSpellPolicy.Settings(true, false, Set.of(), 0, Set.of(), Set.of("SOME_ADDON:*"));
        assertTrue(MagicSpellPolicy.rejectReason(unknown, trustedMod, false).isEmpty());
        MagicSpellPolicy.Candidate ice = addon("alshanex_familiars:ice_age", false);
        assertTrue(MagicSpellPolicy.rejectReason(ice, MagicSpellPolicy.Settings.DEFAULT, false).orElseThrow().contains("改变方块"));
        MagicSpellPolicy.Candidate bullet = addon("iss_magicfromtheeast:jade_bullet", false);
        assertTrue(MagicSpellPolicy.rejectReason(bullet, MagicSpellPolicy.Settings.DEFAULT, false).isEmpty());
        MagicSpellPolicy.Settings markAltering = new MagicSpellPolicy.Settings(true, false, Set.of(), 0, Set.of("iss_magicfromtheeast:*"), Set.of());
        assertTrue(MagicSpellPolicy.rejectReason(bullet, markAltering, false).isPresent());
        // Unknown add-on spells are skipped by combat automation as well.
        assertTrue(choose(List.of(unknown), 10, 1.0F, MagicSpellPolicy.Mode.FULL).isEmpty());
        assertEquals(bullet, choose(List.of(unknown, bullet), 10, 1.0F, MagicSpellPolicy.Mode.FULL).orElseThrow());
    }

    @Test
    void ironsSpellGriefingMakesFireSpellsBlockAltering() {
        assertFalse(MagicSpellPolicy.ironsBlockAltering("irons_spellbooks:fireball", false));
        assertTrue(MagicSpellPolicy.ironsBlockAltering("irons_spellbooks:fireball", true));
        assertFalse(MagicSpellPolicy.ironsBlockAltering("irons_spellbooks:icicle", true));
        assertTrue(MagicSpellPolicy.ironsBlockAltering("irons_spellbooks:touch_dig", false));
    }

    @Test
    void blacklistAcceptsWholeNamespaces() {
        MagicSpellPolicy.Settings settings = new MagicSpellPolicy.Settings(true, false, Set.of("iss_magicfromtheeast:*"), 0);
        assertTrue(MagicSpellPolicy.rejectReason(addon("iss_magicfromtheeast:jade_bullet", false), settings, false).orElseThrow().contains("禁用"));
        assertTrue(MagicSpellPolicy.rejectReason(irons("fireball", 1, 1, 100), settings, false).isEmpty());
    }

    @Test
    void trustingOneArsGlyphDoesNotTrustTheOtherBlockAlteringGlyphs() {
        List<String> glyphs = List.of("ars_nouveau:glyph_projectile", "ars_nouveau:glyph_break", "ars_nouveau:glyph_explosion");
        MagicSpellPolicy.Candidate spell = new MagicSpellPolicy.Candidate(MagicSpellPolicy.ARS, MagicSpellPolicy.arsSpellId(1, glyphs), 1,
            MagicSpellPolicy.arsRole(glyphs), MagicSpellPolicy.arsBlockAltering(glyphs), false, 10, 100, false, MagicSpellPolicy.arsRange(glyphs));
        MagicSpellPolicy.Settings breakOnly = new MagicSpellPolicy.Settings(true, false, Set.of(), 0, Set.of(), Set.of("ars_nouveau:glyph_break"));
        assertTrue(MagicSpellPolicy.rejectReason(spell, breakOnly, false).isPresent(), "explosion is still untrusted");
        MagicSpellPolicy.Settings both = new MagicSpellPolicy.Settings(true, false, Set.of(), 0, Set.of(),
            Set.of("ars_nouveau:glyph_break", "ars_nouveau:glyph_explosion"));
        assertTrue(MagicSpellPolicy.rejectReason(spell, both, false).isEmpty());
    }
}
