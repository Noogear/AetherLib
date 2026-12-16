package com.aether.text.placeholder;

import org.junit.jupiter.api.Test;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class PapiSlotBinderTest {

    @Test
    void extractsAndDeduplicatesFormulaTokensWithoutConfusingPercentOrModulo() {
        PapiSlotCollector collector = new PapiSlotCollector();
        String out = PapiSlotBinder.extractFormulaTokens(
                "15% + %vault_eco_balance:-10% + %target:player_health:-20% + %vault_eco_balance:-10% + (a % b)",
                collector
        );
        assertEquals("15% + __papi_0 + __papi_1 + __papi_0 + (a % b)", out);
        CompiledPapiSlot[] slots = collector.toArray();
        assertEquals(2, slots.length);
        assertEquals(CompiledPapiSlot.SUBJECT_ACTOR, slots[0].subjectKind());
        assertEquals("%vault_eco_balance%", slots[0].normalizedToken());
        assertEquals(10.0, slots[0].defaultValue(), 1e-9);
        assertEquals(CompiledPapiSlot.SUBJECT_TARGET, slots[1].subjectKind());
        assertEquals("%player_health%", slots[1].normalizedToken());
        assertEquals(20.0, slots[1].defaultValue(), 1e-9);

        assertFalse(PapiSlotBinder.hasFormulaTokens("15% + level * 8%"));
        assertTrue(PapiSlotBinder.hasFormulaTokens("15% + %rel_factions_relation%"));
        assertEquals("Deal 12.5 dmg (2)", PapiSlotBinder.applyStaticVars("Deal {dmg} dmg ({hits})", Map.of("dmg", 12.5, "hits", 2.0)));
    }
}
