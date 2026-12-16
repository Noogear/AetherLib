package com.aether.action;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;

public final class ActionRegistry {
    private final ConcurrentHashMap<String, ActionType> actions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, ConditionType> conditions = new ConcurrentHashMap<>();
    private volatile @Nullable TargetResolver targetResolver;

    private ActionRegistry() {}

    public static ActionRegistry sharedOrLocal(@Nullable Plugin owner) {
        if (owner == null) {
            return createDefault();
        }
        try {
            var hub = AetherServiceHub.forPlugin(owner);
            return hub.engine(ActionRegistry.class, _ -> createDefault());
        } catch (NullPointerException | ClassCastException headlessProxy) {
            if (org.bukkit.Bukkit.getServer() == null) {
                return createDefault();
            }
            throw headlessProxy;
        }
    }

    public static ActionRegistry createDefault() {
        var registry = new ActionRegistry();
        CoreActionTypes.registerAll(registry);
        return registry;
    }

    public AutoCloseable register(ActionType type) {
        Objects.requireNonNull(type, "type");
        String name = type.name();
        ActionType existing = actions.putIfAbsent(name, type);
        if (existing != null) {
            throw new IllegalStateException(
                    "Duplicate action name '" + name + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return () -> actions.remove(name, type);
    }

    public AutoCloseable registerIdempotent(ActionType type) {
        Objects.requireNonNull(type, "type");
        String name = type.name();
        ActionType existing = actions.putIfAbsent(name, type);
        if (existing != null) {
            if (existing.key().equals(type.key())) {
                return () -> {};
            }
            throw new IllegalStateException(
                    "Duplicate action name '" + name + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return () -> actions.remove(name, type);
    }

    public AutoCloseable register(ConditionType type) {
        Objects.requireNonNull(type, "type");
        String name = type.name();
        ConditionType existing = conditions.putIfAbsent(name, type);
        if (existing != null) {
            throw new IllegalStateException(
                    "Duplicate condition name '" + name + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return () -> conditions.remove(name, type);
    }

    public AutoCloseable registerIdempotent(ConditionType type) {
        Objects.requireNonNull(type, "type");
        String name = type.name();
        ConditionType existing = conditions.putIfAbsent(name, type);
        if (existing != null) {
            if (existing.key().equals(type.key())) {
                return () -> {};
            }
            throw new IllegalStateException(
                    "Duplicate condition name '" + name + "': already registered by " + existing.key() + ", conflicting " + type.key());
        }
        return () -> conditions.remove(name, type);
    }

    public void unregisterAll(Plugin owner) {
        Objects.requireNonNull(owner, "owner");
        unregisterNamespace(ActionKeys.normalizeNamespace(owner.getName()));
    }

    public void unregisterNamespace(String namespace) {
        String norm = ActionKeys.normalizeNamespace(namespace);
        actions.entrySet().removeIf(e -> e.getValue().ownerPlugin().equals(norm));
        conditions.entrySet().removeIf(e -> e.getValue().ownerPlugin().equals(norm));
    }

    public @Nullable ActionType action(String name) {
        if (name == null || name.isBlank()) return null;
        return actions.get(name.trim().toLowerCase(Locale.ROOT));
    }

    public @Nullable ConditionType condition(String name) {
        if (name == null || name.isBlank()) return null;
        return conditions.get(name.trim().toLowerCase(Locale.ROOT));
    }

    public boolean hasAction(String name) {
        return action(name) != null;
    }

    public boolean hasCondition(String name) {
        return condition(name) != null;
    }

    public Map<String, ActionType> actions() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(actions));
    }

    public Map<String, ConditionType> conditions() {
        return Collections.unmodifiableMap(new LinkedHashMap<>(conditions));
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
        if (raw == null || raw.isBlank()) {
            return Action.NOOP;
        }
        String trimmed = raw.trim();
        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            String name = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String payload = trimmed.substring(colon + 1).trim();
            ActionType type = actions.get(name);
            if (type == null) return Action.NOOP;
            Action compiled = type.compiler().apply(payload);
            return compiled != null ? compiled : Action.NOOP;
        }
        ActionType bare = actions.get(trimmed.toLowerCase(Locale.ROOT));
        if (bare != null) {
            Action compiled = bare.compiler().apply("");
            return compiled != null ? compiled : Action.NOOP;
        }
        return Action.NOOP;
    }

    public List<Action> compileAll(@Nullable List<String> lines) {
        if (lines == null || lines.isEmpty()) {
            return List.of();
        }
        return lines.stream().map(this::compile).toList();
    }

    public ConditionExpr compileCondition(@Nullable Object expression) {
        return ConditionExpr.compileObject(expression, conditions);
    }

    public ReactionPlan compilePlan(@Nullable List<ReactionSpec> specs) {
        return ReactionPlan.compile(specs, this);
    }
}
