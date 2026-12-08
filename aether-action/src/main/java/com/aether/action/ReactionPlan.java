package com.aether.action;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Startup-compiled flat instruction table for {@link ReactionSpec} trees:
 * zero runtime YAML/string parsing, zero recursive stack overhead on deep {@code condition/actions/deny}
 * nesting, early-exit {@code return}, and Folia-safe {@code delay: <ticks>} continuation by exact PC.
 */
public final class ReactionPlan {

    public static final ReactionPlan EMPTY = new ReactionPlan(new Step[0]);

    sealed interface Step {
        record Execute(Action action) implements Step {}
        record Branch(ConditionExpr condition, int otherwise) implements Step {}
        record Jump(int target) implements Step {}
    }

    private final Step[] steps;

    private ReactionPlan(Step[] steps) {
        this.steps = steps;
    }

    public boolean isEmpty() {
        return steps.length == 0;
    }

    public int instructionCount() {
        return steps.length;
    }

    public static ReactionPlan compile(@Nullable List<ReactionSpec> specs, Action.Registry registry) {
        if (specs == null || specs.isEmpty()) {
            return EMPTY;
        }
        Objects.requireNonNull(registry, "registry");
        List<Step> code = new ArrayList<>(specs.size());
        emit(specs, registry, code);
        return code.isEmpty() ? EMPTY : new ReactionPlan(code.toArray(Step[]::new));
    }

    private static void emit(List<ReactionSpec> specs, Action.Registry registry, List<Step> code) {
        for (ReactionSpec spec : specs) {
            if (spec == null) continue;
            switch (spec) {
                case ReactionSpec.ActionLine line -> {
                    Action action = registry.compile(line.raw());
                    if (action != Action.NOOP) {
                        code.add(new Step.Execute(action));
                    }
                }
                case ReactionSpec.Conditional branch -> {
                    ConditionExpr cond = registry.compileCondition(branch.condition());
                    if (branch.deny().isEmpty()) {
                        int branchIndex = code.size();
                        code.add(null);
                        emit(branch.actions(), registry, code);
                        code.set(branchIndex, new Step.Branch(cond, code.size()));
                    } else {
                        int branchIndex = code.size();
                        code.add(null);
                        emit(branch.actions(), registry, code);
                        int jumpIndex = code.size();
                        code.add(null);
                        code.set(branchIndex, new Step.Branch(cond, code.size()));
                        emit(branch.deny(), registry, code);
                        code.set(jumpIndex, new Step.Jump(code.size()));
                    }
                }
            }
        }
    }

    public ActionResult execute(EvalContext ctx) {
        return steps.length == 0 ? ActionResult.CONTINUE : executeFrom(0, ctx);
    }

    public ReactionPlan prepare(EvalContext context, java.util.function.UnaryOperator<Action> prepare) {
        List<Step> selected = new ArrayList<>(steps.length);
        int pc = 0;
        while (pc < steps.length) {
            switch (steps[pc++]) {
                case Step.Branch branch -> {
                    if (!branch.condition().test(context)) pc = branch.otherwise();
                }
                case Step.Jump jump -> pc = jump.target();
                case Step.Execute step -> {
                    selected.add(new Step.Execute(prepare.apply(step.action())));
                    if (step.action() == Action.STOP) return new ReactionPlan(selected.toArray(Step[]::new));
                }
            }
        }
        return new ReactionPlan(selected.toArray(Step[]::new));
    }

    private ActionResult executeFrom(int startPc, EvalContext ctx) {
        int pc = startPc;
        while (pc < steps.length) {
            switch (steps[pc++]) {
                case Step.Branch branch -> {
                    if (!branch.condition().test(ctx)) {
                        pc = branch.otherwise();
                    }
                }
                case Step.Jump jump -> pc = jump.target();
                case Step.Execute step -> {
                    ActionResult res = step.action().execute(ctx);
                    if (res instanceof ActionResult.Stop || res instanceof ActionResult.Fail) {
                        return res;
                    }
                    if (res instanceof ActionResult.Pending pending) {
                        int resumePc = pc;
                        pending.completion().whenComplete((completion, error) -> {
                            var result = error != null ? ActionResult.fail("DEFERRED_ACTION_FAILED", null)
                                    : completion instanceof ActionResult.Continue ? executeFrom(resumePc, ctx) : completion;
                            if (!result.suspended()) ctx.onDeferredReactionComplete(result);
                        });
                        return res;
                    }
                    if (res instanceof ActionResult.Delay delay) {
                        if (pc < steps.length || ctx.handleTrailingReactionDelay()) {
                            int resumePc = pc;
                            ctx.scheduleReactionContinuation(delay.ticks(), () -> {
                                var result = executeFrom(resumePc, ctx);
                                if (!result.suspended()) ctx.onDeferredReactionComplete(result);
                            });
                        }
                        return res;
                    }
                }
            }
        }
        return ActionResult.CONTINUE;
    }
}
