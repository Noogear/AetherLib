package com.aether.action;

import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.runtime.TypedKey;
import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class AetherActionTest {
    @Test
    void weightedEntriesRunWithoutReplacementAndResumeTheOuterPlan() {
        var log = new ArrayList<String>();
        var queued = new ArrayList<Runnable>();
        var ctx = new EvalContext() {
            @Override public org.bukkit.entity.Player player() { return null; }
            @Override public void scheduleReactionContinuation(long ticks, Runnable resume) { queued.add(resume); }
        };
        var registry = ActionRegistry.createDefault();
        registry.register(ActionType.simple(ActionKeys.of("test", "audit"), ActionRole.CUSTOM, (_, text) -> log.add(text)));
        var specs = ReactionSpec.parseObject(List.of(Map.of("weighted-random", Map.of("picks", 2, "entries", List.of(
                Map.of("weight", 1, "actions", List.of("delay: 1", "audit: first")),
                Map.of("weight", 7, "actions", "audit: second")))), "audit: end"));
        assertInstanceOf(ActionResult.Delay.class, registry.compilePlan(specs).execute(ctx));
        assertEquals(1, queued.size());
        queued.getFirst().run();
        assertEquals(Set.of("first", "second"), Set.copyOf(log.subList(0, 2)));
        assertEquals(List.of("end"), log.subList(2, log.size()));
    }

    @Test
    void targetedFilterUsesTheResolvedAudienceContext() {
        var log = new ArrayList<String>();
        var registry = ActionRegistry.createDefault();
        registry.register(ActionType.simple(ActionKeys.of("test", "audit"), ActionRole.CUSTOM, (_, text) -> log.add(text)));
        registry.targetResolver((selector, source, receive) -> {
            assertEquals("team", selector);
            receive.accept(EvalContext.of(null, null, Map.of("role", "guest")));
            receive.accept(EvalContext.of(null, null, Map.of("role", "member")));
        });
        var raw = Map.of("target", "team", "filter", List.of("{role} == member"), "actions", "audit: {role}");
        registry.compilePlan(ReactionSpec.parseObject(raw)).execute(EvalContext.of(null, null));
        assertEquals(List.of("member"), log);
    }
    @Test
    void inlineRandomAndCancellationAreAppliedThroughCompiledPlans() {
        var token = new ReactionCancellation();
        var ctx = EvalContext.of(null, null).withAttachment(ReactionCancellation.KEY, token);
        assertEquals("-4", ctx.expand("{random:-4..-4}"));
        assertTrue(ConditionExpr.compile("{random:2..2} == 2").test(ctx));
        var registry = ActionRegistry.createDefault();
        registry.register(ActionType.simple(ActionKeys.of("test", "audit"), ActionRole.CUSTOM, (_, _) -> { throw new AssertionError("cancelled plan ran"); }));
        var plan = registry.compilePlan(ReactionSpec.parseObject("audit: cancelled"));
        token.close();
        assertEquals(ActionResult.STOP, plan.execute(ctx));
    }
    @Test
    void compilesStructuredConditionsAndShortCircuitsUnselectedClauses() {
        var registry = ActionRegistry.createDefault();
        registry.register(ConditionType.of(ActionKeys.of("test", "unreachable"), "test", (_, _) -> { throw new AssertionError("unreachable"); }));
        var context = EvalContext.of(null, null, Map.of("size", "100"));
        var raw = List.of("{size} >= 100", Map.of("any", List.of(
                Map.of("all", List.of(true, Map.of("not", false))), "unreachable: test")));
        assertTrue(registry.compileCondition(raw).test(context));
        assertFalse(ConditionExpr.compileObject(Map.of("any", List.of())).test(context));
        assertFalse(ConditionExpr.compileObject(List.of("false", "true")).test(context));
        assertThrows(IllegalArgumentException.class, () -> ConditionExpr.compileObject(Map.of("any", "true")));
    }

    @Test
    void conditionEvaluatesLogicBareVarsArithmeticChanceAndCustomPredicates() throws Exception {
        ActionRegistry registry = ActionRegistry.createDefault();
        AutoCloseable handle = registry.register(ConditionType.of(ActionKeys.of("test", "tier"), "test", (ctx, arg) -> arg.equals(ctx.variable("tier"))));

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
    void reactionPlanSupportsNestedConditionDenyReturnShortCircuitAndDuplicateGuards() throws Exception {
        ActionRegistry shopReg = ActionRegistry.createDefault();
        ActionRegistry otherReg = ActionRegistry.createDefault();
        List<String> log = new ArrayList<>();
        try (AutoCloseable h = shopReg.register(ActionType.simple(ActionKeys.of("shop", "audit"), ActionRole.CUSTOM, (ctx, payload) -> log.add(payload)))) {
            assertThrows(IllegalStateException.class, () -> shopReg.register(
                    ActionType.simple(ActionKeys.of("other", "audit"), ActionRole.CUSTOM, (_, _) -> {})));
            assertThrows(IllegalStateException.class, () -> shopReg.register(
                    ActionType.simple(ActionKeys.of("other", "tell"), ActionRole.FEEDBACK, (_, _) -> {})));
            assertEquals("shop", shopReg.action("audit").ownerPlugin());
            assertEquals(Action.NOOP, otherReg.compile("audit: invisible"));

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

            log.clear();
            shopReg.compile("[IF true] audit: should_not_trigger").execute(EvalContext.of(null, null));
            shopReg.compile("[CHANCE 1.0] audit: should_not_trigger").execute(EvalContext.of(null, null));
            shopReg.compile("[REPEAT 3] audit: should_not_trigger").execute(EvalContext.of(null, null));
            assertTrue(log.isEmpty());
        }

        var uiLog = new ArrayList<String>();
        var uiCtx = EvalContext.of(null, null).withAttachment(UiActionHost.KEY, new UiActionHost() {
            @Override public ActionResult open(String target) { uiLog.add("open:" + target); return ActionResult.CONTINUE; }
            @Override public ActionResult back() { uiLog.add("back"); return ActionResult.CONTINUE; }
            @Override public ActionResult close() { uiLog.add("close"); return ActionResult.CONTINUE; }
            @Override public ActionResult page(String arg) { uiLog.add("page:" + arg); return ActionResult.CONTINUE; }
            @Override public ActionResult refresh() { uiLog.add("refresh"); return ActionResult.CONTINUE; }
            @Override public ActionResult call(String payload) { uiLog.add("call:" + payload); return ActionResult.CONTINUE; }
        });
        shopReg.compilePlan(ReactionSpec.parseObject(List.of("open: homes", "page: next", "refresh", "call: go 1", "back", "close"))).execute(uiCtx);
        assertEquals(List.of("open:homes", "page:next", "refresh", "call:go 1", "back", "close"), uiLog);

        shopReg.register(ActionType.reward(ActionKeys.of("sky", "sky_bank"), _ -> Action.NOOP,
                ParamSpec.decimal("amount", true, 100.0, 0.01, null)));
        shopReg.register(ConditionType.flag(ActionKeys.of("sky", "sky_flag"), "sky", _ -> true));
        assertThrows(IllegalStateException.class, () -> shopReg.register(
                ConditionType.flag(ActionKeys.of("other", "sky_flag"), "other", _ -> false)));
        assertEquals("sky_bank: {amount}", shopReg.action("sky_bank").template());
        shopReg.unregisterNamespace("sky");
        assertNull(shopReg.action("sky_bank"));
        assertNull(shopReg.condition("sky_flag"));

        assertTrue(shopReg.compileCondition("world: world, world_nether").test(EvalContext.of(null, null, Map.of("world", "world_nether"))));
        assertFalse(shopReg.compileCondition("world: world").test(EvalContext.of(null, null, Map.of("world", "world_the_end"))));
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

    @Test
    void bareCustomConditionsTypedFastPathsNumericTrackAndZeroAllocHelpers() {
        var registry = ActionRegistry.createDefault();
        var seenArgs = new ArrayList<String>();
        registry.register(ConditionType.of(ActionKeys.of("sky", "sky_own_island"), "sky", (_, arg) -> {
            seenArgs.add(arg);
            return true;
        }));
        registry.register(ConditionType.of(ActionKeys.of("test", "riding"), "test", (_, arg) -> arg.isEmpty()));
        assertTrue(registry.compileCondition("sky_own_island && riding").test(EvalContext.of(null, null)));
        assertFalse(registry.compileCondition("!sky_own_island").test(EvalContext.of(null, null)));
        assertEquals(List.of(""), seenArgs.subList(0, 1));

        var stringFallbackCalls = new java.util.concurrent.atomic.AtomicInteger();
        var typedCtx = new EvalContext() {
            @Override public org.bukkit.entity.Player player() { return null; }
            @Override public String variable(String key) {
                stringFallbackCalls.incrementAndGet();
                return switch (key) {
                    case "msg" -> "Hello Aether World";
                    case "truthy" -> "  YES ";
                    case "falsy_false" -> " FaLsE ";
                    case "falsy_zero" -> "0";
                    case "falsy_no" -> "no";
                    case "falsy_off" -> "OFF";
                    case "falsy_null" -> "null";
                    default -> null;
                };
            }
            @Override public Object rawVariable(String key) {
                return switch (key) {
                    case "block" -> org.bukkit.Material.DIAMOND_ORE;
                    case "role" -> "admin";
                    default -> null;
                };
            }
            @Override public double numericVariable(String key) {
                return switch (key) {
                    case "sky:island_level" -> 125.0;
                    case "target:sky:island_level" -> 50.0;
                    default -> Double.NaN;
                };
            }
            @Override public Boolean boolVariable(String key) {
                return "is_mature".equals(key) ? Boolean.TRUE : null;
            }
        };

        assertTrue(ConditionExpr.compile("{sky:island_level} >= 100 && {sky:island_level} > {target:sky:island_level}").test(typedCtx));
        assertTrue(ConditionExpr.compile("{block} == minecraft:diamond_ore").test(typedCtx));
        assertTrue(ConditionExpr.compile("{block} in [minecraft:stone, minecraft:diamond_ore]").test(typedCtx));
        assertTrue(ConditionExpr.compile("{role} in [owner, admin]").test(typedCtx));
        assertTrue(ConditionExpr.compile("{is_mature}").test(typedCtx));
        assertEquals(0, stringFallbackCalls.get(), "Typed/numeric/bool fast paths must not call variable(String)");

        assertTrue(ConditionExpr.compile("{msg} contains 'aether'").test(typedCtx));
        assertFalse(ConditionExpr.compile("{msg} contains 'missing'").test(typedCtx));
        assertTrue(ConditionExpr.compile("{truthy}").test(typedCtx));
        assertFalse(ConditionExpr.compile("{falsy_false} || {falsy_zero} || {falsy_no} || {falsy_off} || {falsy_null}").test(typedCtx));

        // withLangResolver forwards all three-track and continuation methods
        var deferredSeen = new ArrayList<ActionResult>();
        var scheduledTicks = new ArrayList<Long>();
        var base = new EvalContext() {
            @Override public org.bukkit.entity.Player player() { return null; }
            @Override public Object rawVariable(String key) { return org.bukkit.Material.STONE; }
            @Override public double numericVariable(String key) { return 42.0; }
            @Override public Boolean boolVariable(String key) { return Boolean.TRUE; }
            @Override public void scheduleReactionContinuation(long ticks, Runnable resume) { scheduledTicks.add(ticks); }
            @Override public boolean handleTrailingReactionDelay() { return true; }
            @Override public void onDeferredReactionComplete(ActionResult result) { deferredSeen.add(result); }
        };
        var wrapped = EvalContext.withLangResolver(base, (k, _) -> Component.text(k));
        assertEquals(org.bukkit.Material.STONE, wrapped.rawVariable("x"));
        assertEquals(42.0, wrapped.numericVariable("x"));
        assertEquals(Boolean.TRUE, wrapped.boolVariable("x"));
        assertTrue(wrapped.handleTrailingReactionDelay());
        wrapped.scheduleReactionContinuation(7L, () -> {});
        wrapped.onDeferredReactionComplete(ActionResult.STOP);
        assertEquals(List.of(7L), scheduledTicks);
        assertEquals(List.of(ActionResult.STOP), deferredSeen);
    }

    @Test
    void reactionSpecParsesParameterizedTargetShorthandAndEnforcesMutualExclusion() {
        var playerSpec = (ReactionSpec.Targeted) ReactionSpec.parseObject("to_player:Alex: tell: hi: there").getFirst();
        assertEquals("player:Alex", playerSpec.selector());
        assertEquals(List.of(new ReactionSpec.ActionLine("tell: hi: there")), playerSpec.actions());

        var worldSpec = (ReactionSpec.Targeted) ReactionSpec.parseObject("to_world:world_nether: tell: hot").getFirst();
        assertEquals("world:world_nether", worldSpec.selector());

        var rangeSpec = (ReactionSpec.Targeted) ReactionSpec.parseObject("to_range:12.5,false: tell: nearby").getFirst();
        assertEquals("range:12.5,false", rangeSpec.selector());

        assertEquals(List.of(new ReactionSpec.ActionLine("tell: hello: world")), ReactionSpec.parseObject("tell: hello: world"));
        assertEquals(List.of(new ReactionSpec.ActionLine("console: say hi: all")), ReactionSpec.parseObject("console: say hi: all"));
        assertThrows(NullPointerException.class, () -> new ReactionSpec.Targeted(null, null, List.of()));
        assertThrows(IllegalArgumentException.class, () -> ReactionSpec.parseObject(
                Map.of("target", "all", "condition", "true", "actions", List.of("tell: hi"))));
        assertThrows(IllegalArgumentException.class, () -> ReactionSpec.parseObject(
                Map.of("weighted-random", Map.of(), "target", "all")));
        assertThrows(IllegalArgumentException.class, () -> ReactionSpec.parseObject("to_player: missing_second_colon"));
    }

    @Test
    void reactionCancellationCancelsTrackedTasksAndHaltsSyncAndPendingSteps() {
        var cancelledCount = new java.util.concurrent.atomic.AtomicInteger();
        var task1 = fakeTask(cancelledCount);
        var task2 = fakeTask(cancelledCount);
        var token = new ReactionCancellation();
        token.track(task1);
        token.cancel();
        assertEquals(1, cancelledCount.get());
        // Tracking after cancel immediately cancels the task.
        token.track(task2);
        assertEquals(2, cancelledCount.get());

        // Mid-chain synchronous cancellation halts Action.executeSequence and ReactionPlan.execute.
        var midToken = new ReactionCancellation();
        var ctx = EvalContext.of(null, null).withAttachment(ReactionCancellation.KEY, midToken);
        var log = new ArrayList<String>();
        var seqResult = Action.executeAllResult(List.of(
                _ -> { log.add("one"); midToken.cancel(); return ActionResult.CONTINUE; },
                _ -> { log.add("two"); return ActionResult.CONTINUE; }
        ), ctx);
        assertEquals(ActionResult.STOP, seqResult);
        assertEquals(List.of("one"), log);

        var planToken = new ReactionCancellation();
        var pending = new java.util.concurrent.CompletableFuture<ActionResult>();
        var finalOutcome = new ArrayList<ActionResult>();
        var planCtx = new EvalContext() {
            @Override public org.bukkit.entity.Player player() { return null; }
            @Override public <T> T attachment(TypedKey<T> key) {
                return key == ReactionCancellation.KEY ? key.type().cast(planToken) : null;
            }
            @Override public void onDeferredReactionComplete(ActionResult result) { finalOutcome.add(result); }
        };
        var registry = ActionRegistry.createDefault();
        registry.register(ActionType.custom(ActionKeys.of("test", "wait_async"), _ -> _ -> new ActionResult.Pending(pending)));
        registry.register(ActionType.simple(ActionKeys.of("test", "after"), ActionRole.CUSTOM, (_, _) -> { throw new AssertionError("must not resume after cancel"); }));
        var plan = registry.compilePlan(ReactionSpec.parseObject(List.of("wait_async: x", "after: y")));
        assertInstanceOf(ActionResult.Pending.class, plan.execute(planCtx));
        planToken.cancel();
        pending.complete(ActionResult.CONTINUE);
        assertEquals(List.of(ActionResult.STOP), finalOutcome);

        var reg = new ReactionCancellation.Registry();
        var owner = java.util.UUID.randomUUID();
        var first = reg.register(owner, "quest", new ReactionCancellation());
        var second = reg.register(owner, "quest", new ReactionCancellation());
        assertTrue(first.isCancelled());
        assertFalse(second.isCancelled());
        var third = reg.register(owner, "other", new ReactionCancellation());
        reg.cancelAll(owner);
        assertTrue(second.isCancelled());
        assertTrue(third.isCancelled());
    }

    private static io.papermc.paper.threadedregions.scheduler.ScheduledTask fakeTask(
            java.util.concurrent.atomic.AtomicInteger counter) {
        return (io.papermc.paper.threadedregions.scheduler.ScheduledTask) java.lang.reflect.Proxy.newProxyInstance(
                io.papermc.paper.threadedregions.scheduler.ScheduledTask.class.getClassLoader(),
                new Class<?>[]{io.papermc.paper.threadedregions.scheduler.ScheduledTask.class},
                (_, method, _) -> {
                    if ("cancel".equals(method.getName())) {
                        counter.incrementAndGet();
                        return io.papermc.paper.threadedregions.scheduler.ScheduledTask.CancelledState.CANCELLED_BY_CALLER;
                    }
                    return null;
                });
    }
}
