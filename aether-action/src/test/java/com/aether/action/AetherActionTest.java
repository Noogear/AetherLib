package com.aether.action;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AetherActionTest {

    @Test
    void conditionEvaluatesLogicComparisonsContextsAndCustomPredicates() throws Exception {
        Action.Registry registry = new Action.Registry();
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
        ConditionExpr afterClose = registry.compileCondition("tier:legend");
        assertFalse(afterClose.test(pass2));
    }

    @Test
    void actionRegistrySupportsConditionalGuardsCustomPrefixesAndTeardown() throws Exception {
        Action.Registry registry = new Action.Registry();
        List<String> log = new ArrayList<>();
        AutoCloseable handle = registry.registerPrefix("audit", (ctx, payload) -> log.add(payload));

        List<Action> compiled = registry.compileAll(List.of(
                "[IF {ok} == true] audit: hello {name}",
                "[IF {ok} == false] audit: skipped",
                "[AUDIT] bracket {name}"
        ));

        EvalContext ctx = EvalContext.of(null, null, Map.of("ok", "true", "name", "Alex"));
        Action.executeAll(compiled, ctx);

        assertEquals(List.of("hello Alex", "bracket Alex"), log);

        handle.close();
        Action.executeAll(List.of(registry.compile("audit: after-close")), ctx);
        assertEquals(2, log.size());
    }
}
