package com.aether.advancement.objective;

import com.aether.action.ConditionExpr;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.filter.AntiAbusePolicy;
import com.aether.trigger.filter.TriggerFilterCompiler;
import org.bukkit.Material;
import org.bukkit.entity.EntityType;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

public final class ObjectiveSpec {
    private final String triggerId;
    private final TriggerFilterCompiler.CompiledFilter compiledFilter;
    private final double target;
    private final ObjectiveMode mode;
    private final Map<String, Object> params;
    private final AntiAbusePolicy antiAbuse;

    public ObjectiveSpec(String triggerId, TriggerFilterCompiler.CompiledFilter compiledFilter, double target,
                         ObjectiveMode mode, Map<String, ?> params, AntiAbusePolicy antiAbuse) {
        TriggerBus.validateId(triggerId);
        if (!Double.isFinite(target) || target <= 0) {
            throw new IllegalArgumentException("Objective target must be positive and finite");
        }
        this.triggerId = triggerId;
        this.compiledFilter = Objects.requireNonNull(compiledFilter, "compiledFilter");
        this.target = target;
        this.mode = Objects.requireNonNull(mode, "mode");
        this.params = copyParams(params);
        this.antiAbuse = Objects.requireNonNull(antiAbuse, "antiAbuse");
    }

    public ObjectiveSpec(String triggerId, ConditionExpr conditionExpr, double target,
                         ObjectiveMode mode, Map<String, ?> params, AntiAbusePolicy antiAbuse) {
        this(triggerId,
                conditionExpr instanceof TriggerFilterCompiler.CompiledFilter cf
                        ? cf
                        : new TriggerFilterCompiler.CompiledFilter(Objects.requireNonNull(conditionExpr, "conditionExpr"), null, null),
                target, mode, params, antiAbuse);
    }

    private static Map<String, Object> copyParams(@Nullable Map<String, ?> raw) {
        if (raw == null || raw.isEmpty()) return Map.of();
        var copy = new LinkedHashMap<String, Object>(raw.size());
        raw.forEach((k, v) -> {
            if (k != null && v != null) copy.put(k, v);
        });
        return Collections.unmodifiableMap(copy);
    }

    public String triggerId() { return triggerId; }
    public TriggerFilterCompiler.CompiledFilter compiledFilter() { return compiledFilter; }
    public ConditionExpr conditionExpr() { return compiledFilter.condition(); }
    public @Nullable Set<Material> primaryMaterials() { return compiledFilter.primaryMaterials(); }
    public @Nullable Set<EntityType> primaryEntities() { return compiledFilter.primaryEntities(); }
    public double target() { return target; }
    public ObjectiveMode mode() { return mode; }
    public Map<String, Object> params() { return params; }
    public AntiAbusePolicy antiAbuse() { return antiAbuse; }

    public boolean stateful() {
        return mode != ObjectiveMode.INCREMENTAL;
    }

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof ObjectiveSpec that)) return false;
        return Double.compare(target, that.target) == 0
                && triggerId.equals(that.triggerId)
                && compiledFilter.equals(that.compiledFilter)
                && mode == that.mode
                && params.equals(that.params)
                && antiAbuse.equals(that.antiAbuse);
    }

    @Override
    public int hashCode() {
        return Objects.hash(triggerId, target, mode, params);
    }

    @Override
    public String toString() {
        return "ObjectiveSpec[triggerId=" + triggerId + ", target=" + target + ", mode=" + mode + "]";
    }
}
