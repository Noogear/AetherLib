package com.aether.action;

import com.aether.registry.RegistrationHandle;
import com.aether.registry.TypeBuilder;
import com.aether.registry.TypeRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Thin open-closed facade composing {@link TypeBuilder}{@code <String, Action>} and
 * {@link TypeBuilder}{@code <String, ConditionExpr>} backed by {@link TypeRegistry}.
 */
public final class ActionRegistry {

    private final TypeRegistry<ActionType> actionTypes = new TypeRegistry<>();
    private final TypeRegistry<ConditionType> conditionTypes = new TypeRegistry<>();
    private final TypeBuilder<String, Action> actionBuilder = new TypeBuilder<>();
    private final TypeBuilder<String, ConditionExpr> conditionBuilder = new TypeBuilder<>();
    private volatile @Nullable TargetResolver targetResolver;

    private ActionRegistry() {}

    public static ActionRegistry sharedOrLocal(@Nullable Plugin owner) {
        if (owner == null || Bukkit.getServer() == null) {
            return createDefault();
        }
        return AetherServiceHub.forPlugin(owner).engine(ActionRegistry.class, _ -> createDefault());
    }

    public static ActionRegistry createDefault() {
        var registry = new ActionRegistry();
        CoreActionTypes.registerAll(registry);
        return registry;
    }

    public TypeBuilder<String, Action> actionBuilder() {
        return actionBuilder;
    }

    public TypeBuilder<String, ConditionExpr> conditionBuilder() {
        return conditionBuilder;
    }

    public RegistrationHandle register(ActionType type) {
        Objects.requireNonNull(type, "type");
        String name = type.name();
        ActionType existing = actionTypes.find(name).orElse(null);
        if (existing != null) {
            throw new IllegalStateException(
                    "Duplicate action name '" + name + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return registerEntry(type);
    }

    public RegistrationHandle registerIdempotent(ActionType type) {
        Objects.requireNonNull(type, "type");
        ActionType existing = actionTypes.find(type.name()).orElse(null);
        if (existing != null) {
            if (existing.key().equals(type.key())) return RegistrationHandle.NOOP;
            throw new IllegalStateException(
                    "Duplicate action name '" + type.name() + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return registerEntry(type);
    }

    public RegistrationHandle register(ConditionType type) {
        Objects.requireNonNull(type, "type");
        ConditionType existing = conditionTypes.find(type.name()).orElse(null);
        if (existing != null) {
            throw new IllegalStateException(
                    "Duplicate condition name '" + type.name() + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return registerEntry(type);
    }

    public RegistrationHandle registerIdempotent(ConditionType type) {
        Objects.requireNonNull(type, "type");
        ConditionType existing = conditionTypes.find(type.name()).orElse(null);
        if (existing != null) {
            if (existing.key().equals(type.key())) return RegistrationHandle.NOOP;
            throw new IllegalStateException(
                    "Duplicate condition name '" + type.name() + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return registerEntry(type);
    }

    private RegistrationHandle registerEntry(ActionType type) {
        RegistrationHandle metaHandle = actionTypes.register(type.name(), type, type.ownerPlugin(), TypeRegistry.DEFAULT_PRIORITY, List.of());
        RegistrationHandle builderHandle = actionBuilder.register(
                TypeBuilder.TypeEntry.of(type.name(), type.compiler(), type.schema()),
                type.ownerPlugin(),
                TypeRegistry.DEFAULT_PRIORITY);
        return RegistrationHandle.composite(metaHandle, builderHandle);
    }

    private RegistrationHandle registerEntry(ConditionType type) {
        RegistrationHandle metaHandle = conditionTypes.register(type.name(), type, type.ownerPlugin(), TypeRegistry.DEFAULT_PRIORITY, List.of());
        RegistrationHandle builderHandle = conditionBuilder.register(
                TypeBuilder.TypeEntry.of(type.name(), type.compiler(), type.schema()),
                type.ownerPlugin(),
                TypeRegistry.DEFAULT_PRIORITY);
        return RegistrationHandle.composite(metaHandle, builderHandle);
    }

    public void unregisterAll(Plugin owner) {
        Objects.requireNonNull(owner, "owner");
        unregisterNamespace(ActionKeys.normalizeNamespace(owner.getName()));
    }

    public void unregisterNamespace(String namespace) {
        String norm = ActionKeys.normalizeNamespace(namespace);
        actionTypes.unregisterOwner(norm);
        actionBuilder.unregisterOwner(norm);
        conditionTypes.unregisterOwner(norm);
        conditionBuilder.unregisterOwner(norm);
    }

    public @Nullable ActionType action(@Nullable String name) {
        return actionTypes.find(name).orElse(null);
    }

    public @Nullable ConditionType condition(@Nullable String name) {
        return conditionTypes.find(name).orElse(null);
    }

    public boolean hasAction(@Nullable String name) {
        return actionTypes.contains(name);
    }

    public boolean hasCondition(@Nullable String name) {
        return conditionTypes.contains(name);
    }

    public Map<String, ActionType> actions() {
        return actionTypes.asMap();
    }

    public Map<String, ConditionType> conditions() {
        return conditionTypes.asMap();
    }

    public void targetResolver(TargetResolver resolver) {
        this.targetResolver = Objects.requireNonNull(resolver, "resolver");
    }

    ActionResult dispatch(String selector, EvalContext source, Consumer<EvalContext> continuation) {
        var resolver = targetResolver;
        if (resolver == null) {
            return TargetResolver.execute(selector, source, continuation);
        }
        return resolver.dispatchResult(selector, source, continuation);
    }

    public Action compile(@Nullable String raw) {
        if (raw == null || raw.isBlank()) return Action.NOOP;
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            String name = trimmed.substring(0, colon).trim();
            String payload = trimmed.substring(colon + 1).trim();
            Action compiled = actionBuilder.build(name, payload).orElse(null);
            return compiled != null ? compiled : Action.NOOP;
        }
        Action bare = actionBuilder.build(trimmed, "").orElse(null);
        return bare != null ? bare : Action.NOOP;
    }

    public List<Action> compileAll(@Nullable List<String> lines) {
        if (lines == null || lines.isEmpty()) return List.of();
        return lines.stream().map(this::compile).toList();
    }

    public ConditionExpr compileCondition(@Nullable Object expression) {
        return ConditionExpr.compileObject(expression, conditionTypes.asMap());
    }

    public ReactionPlan compilePlan(@Nullable List<ReactionSpec> specs) {
        return ReactionPlan.compile(specs, this);
    }
}
