package com.aether.protection.combat;

import com.aether.protection.combat.DamagePipeline.CompiledDamageType;
import com.aether.protection.combat.DamagePipeline.CompiledEvalOut;
import com.aether.protection.combat.DamagePipeline.DamageRequest;
import com.aether.protection.combat.DamagePipeline.EvalMode;
import com.aether.protection.combat.DamagePipeline.EvEStatSource;
import org.junit.jupiter.api.Test;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class DamagePipelineTest {

    @Test
    void scopedOriginBlocksReentryAndChainDepth() {
        UUID actor = UUID.randomUUID();
        assertFalse(DamagePipeline.isInsideSkillDamage());
        assertFalse(DamagePipeline.blocksExecution("weave", "alpha", false, 0));

        DamagePipeline.runWithOrigin(actor, "weave:alpha", "skill.fire.nova", () -> {
            assertTrue(DamagePipeline.isInsideSkillDamage());
            assertEquals(1, DamagePipeline.currentChainDepth());
            assertTrue(DamagePipeline.currentHasSourceTag("skill"));
            assertTrue(DamagePipeline.currentHasSourceTag("skill.fire"));
            assertFalse(DamagePipeline.currentHasSourceTag("skill.fir"));
            assertTrue(DamagePipeline.blocksReentry("weave", "alpha", false));
            assertFalse(DamagePipeline.blocksReentry("weave", "alpha", true));
            assertTrue(DamagePipeline.blocksExecution("weave", "beta", false, 0));
            assertFalse(DamagePipeline.blocksExecution("weave", "beta", false, 1));
        });

        assertFalse(DamagePipeline.isInsideSkillDamage());
    }

    @Test
    void evaluateCompiledMatchesFullEvaluateAcrossElementsAndShield() {
        CompiledDamageType phys = new CompiledDamageType(0, "physical", false, 0, false);
        CompiledDamageType fire = new CompiledDamageType(1, "fire", true, 1, false);
        Map<String, CompiledDamageType> reg = Map.of("physical", phys, "fire", fire);
        EvEStatSource eve = (_, _, key, _) -> switch (key) {
            case "damage_flat" -> 3.0;
            case "crit_chance" -> 0.25;
            case "damage_multiplier" -> 0.10;
            default -> 0.0;
        };

        DamageRequest req = new DamageRequest(
                UUID.randomUUID(), UUID.randomUUID(), 20.0, 5.0,
                "physical", "fire", 0.4,
                0.20, 1.75, 0.30, 4.0, 1.1, 0.25, 0.10, 0.20, 6.0, 0.15, 0.10,
                "skill.fire", EvalMode.CONSUME);
        var expected = DamagePipeline.evaluate(req, reg, eve);

        CompiledEvalOut out = new CompiledEvalOut();
        DamagePipeline.evaluateCompiled(
                20.0, 5.0, phys, fire, 0.4,
                0.20, 1.75, 0.30, 4.0, 1.1, 0.25, 0.10, 0.20, 6.0, 0.15, 0.10,
                3.0, 0.25, 0.10, out);

        assertEquals(expected.finalDamage(), out.finalDamage, 1e-12);
        assertEquals(expected.absorbedByShield(), out.absorbedByShield, 1e-12);
        assertEquals(expected.lifestealHeal(), out.lifestealHeal, 1e-12);
        assertEquals(expected.reflectedDamage(), out.reflectedDamage, 1e-12);
        assertEquals(expected.critical(), out.critical);
    }
}
