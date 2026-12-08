package com.aether.action;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AetherActionTest {

    @Test
    void conditionEvaluatesLogicBareVarsArithmeticChanceAndCustomPredicates() throws Exception {
        Action.Registry registry = Action.Registry.core().child();
        AutoCloseable handle = registry.registerCondition("tier", (ctx, arg) -> arg.equals(ctx.variable("tier")));

        ConditionExpr expr = registry.compileCondition(
                "({level} >= 10 && context:vip) || (tier:legend && {role} in [owner,admin])"
        );

        EvalContext pass1 = EvalContext.of(null, null, Map.of("level", "15", "tier", "none", "role", "member"), Set.of("vip"));
        EvalContext pass2 = EvalContext.of(null, null, Map.of("level", "3", "tier", "legend", "role", "admin"), Set.of());
        EvalContext fail = EvalContext.of(null, null, Map.of("level", "3", "tier", "none", "role", "member"), Set.of("vip"));

        assertTrue(expr.test(pass1));
        assertTrue(expr.test(pass2));
        assertFalse(expr.test(fail));

        handle.close();
        assertFalse(registry.compileCondition("tier:legend").test(pass2));

        // Bare variable comparisons & precompiled MathEngine variable arithmetic
        ConditionExpr phaseCond = ConditionExpr.compile("oneblock_phase_order >= 1");
        assertFalse(phaseCond.test(EvalContext.of(null, null, Map.of("oneblock_phase_order", "0"))));
        assertTrue(phaseCond.test(EvalContext.of(null, null, Map.of("oneblock_phase_order", "2"))));

        ConditionExpr quotaCond = ConditionExpr.compile("daily_sell_income >= 50000 * oneblock_quota_mult");
        assertFalse(quotaCond.test(EvalContext.of(null, null, Map.of("daily_sell_income", "60000", "oneblock_quota_mult", "1.5"))));
        assertTrue(quotaCond.test(EvalContext.of(null, null, Map.of("daily_sell_income", "75000", "oneblock_quota_mult", "1.5"))));

        // Quoted strings remain strictly literal even if a same-named variable exists
        ConditionExpr quoted = ConditionExpr.compile("{role} == \"admin\"");
        assertTrue(quoted.test(EvalContext.of(null, null, Map.of("role", "admin", "admin", "override"))));
        assertFalse(quoted.test(EvalContext.of(null, null, Map.of("role", "override", "admin", "override"))));

        // Built-in chance:<prob> predicate (constant & dynamic)
        assertTrue(ConditionExpr.compile("chance:100%").test(EvalContext.of(null, null)));
        assertTrue(ConditionExpr.compile("chance:1.0").test(EvalContext.of(null, null)));
        assertFalse(ConditionExpr.compile("chance:0%").test(EvalContext.of(null, null)));
        assertTrue(ConditionExpr.compile("chance:{luck}%").test(EvalContext.of(null, null, Map.of("luck", "100"))));
        assertFalse(ConditionExpr.compile("chance:{luck}%").test(EvalContext.of(null, null, Map.of("luck", "0"))));
    }

    @Test
    void reactionPlanSupportsNestedConditionDenyReturnShortCircuitAndScopedRegistries() throws Exception {
        // Core registry is immutable (prevents global pollution!)
        assertThrows(UnsupportedOperationException.class,
                () -> Action.Registry.core().registerPrefix("leak", (ctx, p) -> {}));

        Action.Registry shopReg = Action.Registry.core().child();
        Action.Registry otherReg = Action.Registry.core().child();
        List<String> log = new ArrayList<>();
        try (AutoCloseable h = shopReg.registerPrefix("audit", (ctx, payload) -> log.add(payload))) {
            // Isolated: otherReg cannot see shopReg's 'audit:' prefix!
            assertEquals(Action.NOOP, otherReg.compile("audit: invisible"));

            // Nested condition/actions/deny + return short-circuit (zero string modifiers!)
            List<ReactionSpec> specs = ReactionSpec.parseObject(List.of(
                    Map.of(
                            "condition", "{amount} >= 64",
                            "actions", List.of("audit: tier_64_{name}", "return"),
                            "deny", List.of(Map.of(
                                    "condition", "{amount} >= 16 && chance:100%",
                                    "actions", List.of("audit: tier_16_{name}", "return"),
                                    "deny", List.of("audit: tier_base_{name}")
                            ))
                    ),
                    "audit: after_return_{name}"
            ));
            ReactionPlan plan = shopReg.compilePlan(specs);

            plan.execute(EvalContext.of(null, null, Map.of("amount", "64", "name", "Alex")));
            assertEquals(List.of("tier_64_Alex"), log);

            log.clear();
            plan.execute(EvalContext.of(null, null, Map.of("amount", "20", "name", "Bob")));
            assertEquals(List.of("tier_16_Bob"), log);

            log.clear();
            plan.execute(EvalContext.of(null, null, Map.of("amount", "3", "name", "Eve")));
            assertEquals(List.of("tier_base_Eve", "after_return_Eve"), log);

            // Confirm inline modifiers like [IF ...] / [CHANCE ...] / [REPEAT ...] are completely removed
            log.clear();
            shopReg.compile("[IF true] audit: should_not_trigger").execute(EvalContext.of(null, null));
            shopReg.compile("[CHANCE 1.0] audit: should_not_trigger").execute(EvalContext.of(null, null));
            shopReg.compile("[REPEAT 3] audit: should_not_trigger").execute(EvalContext.of(null, null));
            assertTrue(log.isEmpty());
        }
    }

    @Test
    void singlePassExpandAndLangResolverWorkAccurately() {
        var ctx = EvalContext.of(null, null, Map.of("a", "{b}", "b", "VAL", "qty", "64"));
        // Single-pass must not double-expand {a} -> {b} -> VAL, and keeps unknown {missing} intact
        assertEquals("{b} x64 {missing}", ctx.expand("{a} x{qty} {missing}"));
        assertEquals("plain text", ctx.expand("plain text"));

        var wrapped = EvalContext.withLangResolver(ctx, (key, res) -> Component.text("lang:" + key));
        assertEquals("64", wrapped.variable("qty"));
        assertNotNull(wrapped.resolveLangKey("shop.buy-success"));
    }
}
