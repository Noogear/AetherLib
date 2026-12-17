package com.aether.action;

import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.registry.SchemaDescriptor;
import org.bukkit.NamespacedKey;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

public record ActionType(
        NamespacedKey key,
        ActionRole role,
        List<ParamSpec> params,
        String separator,
        Function<String, Action> compiler
) implements SchemaDescriptor.Described {
    public ActionType {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(role, "role");
        params = params == null ? List.of() : List.copyOf(params);
        separator = separator == null || separator.isEmpty() ? " " : separator;
        Objects.requireNonNull(compiler, "compiler");
    }

    public String name() {
        return key.getKey();
    }

    public String ownerPlugin() {
        return key.getNamespace();
    }

    public String template() {
        if (params.isEmpty()) return name();
        String joined = params.stream()
                .map(p -> "{" + p.key() + "}")
                .collect(Collectors.joining(separator));
        return name() + ": " + joined;
    }

    public ActionType withSeparator(String sep) {
        return new ActionType(key, role, params, sep, compiler);
    }

    public static ActionType of(NamespacedKey key, ActionRole role, Function<String, Action> compiler, ParamSpec... params) {
        return new ActionType(key, role, List.of(params), " ", compiler);
    }

    public static ActionType of(NamespacedKey key, ActionRole role, Function<String, Action> compiler, List<ParamSpec> params) {
        return new ActionType(key, role, params, " ", compiler);
    }

    public static ActionType noArg(NamespacedKey key, ActionRole role, Action action) {
        Objects.requireNonNull(action, "action");
        return new ActionType(key, role, List.of(), " ", _ -> action);
    }

    public static ActionType simple(NamespacedKey key, ActionRole role, BiConsumer<EvalContext, String> handler, ParamSpec... params) {
        Objects.requireNonNull(handler, "handler");
        return new ActionType(key, role, List.of(params), " ", payload -> {
            if (!hasDynamicToken(payload)) {
                return ctx -> {
                    handler.accept(ctx, payload);
                    return ActionResult.CONTINUE;
                };
            }
            return ctx -> {
                handler.accept(ctx, ctx.expand(payload));
                return ActionResult.CONTINUE;
            };
        });
    }

    public static ActionType reward(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.REWARD, compiler, params);
    }

    public static ActionType feedback(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.FEEDBACK, compiler, params);
    }

    public static ActionType progress(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.PROGRESS, compiler, params);
    }

    public static ActionType state(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.STATE, compiler, params);
    }

    public static ActionType world(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.WORLD_ENTITY, compiler, params);
    }

    public static ActionType flow(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.FLOW, compiler, params);
    }

    public static ActionType ui(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.UI, compiler, params);
    }

    public static ActionType custom(NamespacedKey key, Function<String, Action> compiler, ParamSpec... params) {
        return of(key, ActionRole.CUSTOM, compiler, params);
    }

    @Override
    public SchemaDescriptor schema() {
        return SchemaDescriptor.builder(name())
                .category(role.name())
                .owner(ownerPlugin())
                .template(template())
                .fields(params.stream().map(ParamSpec::toFieldDescriptor).toList())
                .meta("key", key.asString())
                .meta("name", name())
                .meta("role", role.name())
                .meta("ownerPlugin", ownerPlugin())
                .meta("params", params.stream().map(ParamSpec::toManifestMap).toList())
                .build();
    }

    public Map<String, Object> toManifestMap() {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("key", key.asString());
        m.put("name", name());
        m.put("role", role.name());
        m.put("params", params.stream().map(ParamSpec::toManifestMap).toList());
        m.put("template", template());
        m.put("ownerPlugin", ownerPlugin());
        return m;
    }

    public static boolean hasDynamicToken(String s) {
        return s != null && (s.indexOf('{') >= 0 || s.indexOf('%') >= 0);
    }
}
