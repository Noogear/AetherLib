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
        record Draw(ReactionSpec.WeightedRandom random, List<ReactionPlan> entries) implements Step {}
    }

    private record Resume(ReactionPlan plan, int start, @Nullable Resume next) {}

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
                case ReactionSpec.Targeted target -> {
                    var filter = registry.compileCondition(target.filter());
                    var plan = compile(target.actions(), registry);
                    code.add(new Step.Execute(source -> registry.dispatch(target.selector(), source, recipient -> {
                        if (filter.test(recipient)) plan.execute(recipient);
                    })));
                }
                case ReactionSpec.WeightedRandom random -> code.add(new Step.Draw(random,
                        random.entries().stream().map(entry -> compile(entry.actions(), registry)).toList()));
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
        return steps.length == 0 ? ActionResult.CONTINUE : executeFrom(this, 0, ctx, null);
    }

    public ReactionPlan prepare(EvalContext context, java.util.function.UnaryOperator<Action> prepare) {
        List<Step> selected = new ArrayList<>(steps.length);
        prepareInto(context, prepare, selected);
        return new ReactionPlan(selected.toArray(Step[]::new));
    }

    private boolean prepareInto(EvalContext context, java.util.function.UnaryOperator<Action> prepare, List<Step> selected) {
        int pc = 0;
        while (pc < steps.length) {
            switch (steps[pc++]) {
                case Step.Branch branch -> {
                    if (!branch.condition().test(context)) pc = branch.otherwise();
                }
                case Step.Jump jump -> pc = jump.target();
                case Step.Draw draw -> {
                    for (int index : draw.random().select()) {
                        if (draw.entries().get(index).prepareInto(context, prepare, selected)) return true;
                    }
                }
                case Step.Execute step -> {
                    selected.add(new Step.Execute(prepare.apply(step.action())));
                    if (step.action() == Action.STOP) return true;
                }
            }
        }
        return false;
    }

    private static ActionResult executeFrom(ReactionPlan plan, int pc, EvalContext ctx, @Nullable Resume next) {
        while (true) {
            if (ReactionCancellation.isCancelled(ctx)) return ActionResult.STOP;
            if (pc == plan.steps.length) {
                if (next == null) return ActionResult.CONTINUE;
                plan = next.plan();
                pc = next.start();
                next = next.next();
                continue;
            }
            switch (plan.steps[pc++]) {
                case Step.Branch branch -> {
                    if (!branch.condition().test(ctx)) {
                        pc = branch.otherwise();
                    }
                }
                case Step.Jump jump -> pc = jump.target();
                case Step.Draw draw -> {
                    int[] picks = draw.random().select();
                    if (pc < plan.steps.length) next = new Resume(plan, pc, next);
                    for (int index = picks.length - 1; index > 0; index--) {
                        next = new Resume(draw.entries().get(picks[index]), 0, next);
                    }
                    plan = draw.entries().get(picks[0]);
                    pc = 0;
                }
                case Step.Execute step -> {
                    ActionResult res = step.action().execute(ctx);
                    if (res instanceof ActionResult.Stop || res instanceof ActionResult.Fail) {
                        return res;
                    }
                    if (res instanceof ActionResult.Pending pending) {
                        var resume = new Resume(plan, pc, next);
                        pending.completion().whenComplete((completion, error) -> {
                            ActionResult result;
                            if (ReactionCancellation.isCancelled(ctx)) {
                                result = ActionResult.STOP;
                            } else if (error != null) {
                                result = ActionResult.fail("DEFERRED_ACTION_FAILED", null);
                            } else if (completion instanceof ActionResult.Continue) {
                                result = executeFrom(resume.plan(), resume.start(), ctx, resume.next());
                            } else {
                                result = completion;
                            }
                            if (!result.suspended()) ctx.onDeferredReactionComplete(result);
                        });
                        return res;
                    }
                    if (res instanceof ActionResult.Delay delay) {
                        if (pc < plan.steps.length || next != null || ctx.handleTrailingReactionDelay()) {
                            var resume = new Resume(plan, pc, next);
                            ctx.scheduleReactionContinuation(delay.ticks(), () -> {
                                var result = executeFrom(resume.plan(), resume.start(), ctx, resume.next());
                                if (!result.suspended()) ctx.onDeferredReactionComplete(result);
                            });
                        }
                        return res;
                    }
                }
            }
        }
    }
}
