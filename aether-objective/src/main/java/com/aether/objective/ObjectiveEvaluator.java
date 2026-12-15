package com.aether.objective;

import com.aether.action.EvalContext;
import com.aether.trigger.bus.TriggerSignal;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.IntFunction;

/**
 * Single evaluation engine for passive and stateful {@link ObjectiveSpec} progression,
 * shared across Achievements, Challenges, and Quests.
 */
public final class ObjectiveEvaluator {
    private ObjectiveEvaluator() {}

    /**
     * Evaluates {@code signal} against a single {@code objective} at {@code current} progress.
     *
     * @return the clamped next value in {@code [0, target]} if progress changed, or {@link Double#NaN} if unchanged/unmatched.
     */
    public static double evaluateSignal(
            ObjectiveSpec objective,
            double current,
            TriggerSignal signal,
            EvalContext context,
            @Nullable Player player
    ) {
        if (!objective.triggerId().equals(signal.triggerId())) return Double.NaN;
        boolean replace = objective.mode() == ObjectiveMode.STATEFUL_VALUE;
        if (!replace && current >= objective.target()) return Double.NaN;
        if (!ObjectiveMatcher.matches(objective, signal, context)) return Double.NaN;

        double after = switch (objective.mode()) {
            case INCREMENTAL -> current + signal.amount();
            case STATEFUL_BOOL -> objective.triggerId().equals(PapiObjective.ID)
                    ? objective.target()
                    : (signal.amount() > 0.0 ? objective.target() : Double.NaN);
            case STATEFUL_VALUE -> sampleValue(objective, signal, player);
        };
        if (!Double.isFinite(after)) return Double.NaN;
        after = Math.min(objective.target(), Math.max(0.0, after));
        return after == current ? Double.NaN : after;
    }

    /**
     * Evaluates {@code signal} across all objectives in a node/stage/challenge.
     * When {@code signal} carries {@link TriggerSignal#OBJECTIVE} (e.g. spatial triggers),
     * only the matching objective index (via {@code objectiveIdProvider}) is considered.
     *
     * @return updated criteria list if at least one objective changed, or {@code null} otherwise.
     */
    public static @Nullable List<Double> advanceAll(
            List<ObjectiveSpec> objectives,
            List<Double> progress,
            TriggerSignal signal,
            EvalContext context,
            @Nullable Player player,
            @Nullable IntFunction<String> objectiveIdProvider
    ) {
        String targetObjective = signal.variable(TriggerSignal.OBJECTIVE);
        ArrayList<Double> changed = null;
        for (int index = 0; index < objectives.size(); index++) {
            if (targetObjective != null && objectiveIdProvider != null
                    && !targetObjective.equals(objectiveIdProvider.apply(index))) {
                continue;
            }
            ObjectiveSpec objective = objectives.get(index);
            double before = index < progress.size() ? progress.get(index) : 0.0;
            double after = evaluateSignal(objective, before, signal, context, player);
            if (!Double.isFinite(after)) continue;
            if (changed == null) {
                changed = new ArrayList<>(objectives.size());
                for (int i = 0; i < objectives.size(); i++) {
                    changed.add(i < progress.size() ? progress.get(i) : 0.0);
                }
            }
            changed.set(index, after);
        }
        return changed;
    }

    /**
     * Samples a stateful objective ({@code builtin:papi} or a registered {@link StatefulSampler})
     * into a synthetic {@link TriggerSignal}, or returns {@code null} when no sample applies.
     */
    public static @Nullable TriggerSignal sampleStateful(
            ObjectiveSpec objective,
            Player player,
            @Nullable ObjectiveRegistry registry
    ) {
        if (!objective.stateful()) return null;
        String trigger = objective.triggerId();
        if (PapiObjective.ID.equals(trigger)) {
            return TriggerSignal.of(trigger, player, Map.of(), 0.0);
        }
        if (registry == null) return null;
        StatefulSampler sampler = registry.findStateful(trigger).orElse(null);
        if (sampler == null) return null;
        SampleResult sample = sampler.sample(player, objective.params());
        if (sample == null) return null;
        if (objective.mode() == ObjectiveMode.STATEFUL_BOOL && sample.value() <= 0.0) return null;
        return TriggerSignal.of(trigger, player, sample.facts(), sample.value());
    }

    public static double sampleValue(ObjectiveSpec objective, TriggerSignal signal, @Nullable Player player) {
        if (objective.triggerId().equals(PapiObjective.ID) && player != null) {
            if (objective.params().get("placeholder") instanceof String placeholder) {
                return PapiObjective.sampleNumeric(player, placeholder);
            }
            return Double.NaN;
        }
        if (objective.params().get("value-var") instanceof String key) {
            double num = signal.numericVariable(key);
            if (Double.isFinite(num)) return num;
            String value = signal.variable(key);
            if (value == null) return Double.NaN;
            try {
                return Double.parseDouble(value.trim());
            } catch (NumberFormatException invalid) {
                return Double.NaN;
            }
        }
        return signal.amount();
    }

    public static int satisfiedCount(List<ObjectiveSpec> objectives, List<Double> progress) {
        int count = 0;
        int limit = Math.min(objectives.size(), progress.size());
        for (int index = 0; index < limit; index++) {
            if (progress.get(index) >= objectives.get(index).target()) count++;
        }
        return count;
    }

    public static boolean goalsMet(List<ObjectiveSpec> objectives, List<Double> progress,
                                   ObjectiveGroup mode, int minObjectives) {
        int needed = switch (mode) {
            case ALL -> objectives.size();
            case ANY -> 1;
            case MIN -> Math.max(1, minObjectives);
        };
        return satisfiedCount(objectives, progress) >= needed;
    }

    public static double sumCriteria(List<ObjectiveSpec> objectives, List<Double> progress) {
        double sum = 0.0;
        for (int i = 0; i < objectives.size(); i++) {
            double value = i < progress.size() ? progress.get(i) : 0.0;
            sum += Math.min(value, objectives.get(i).target());
        }
        return sum;
    }
}
