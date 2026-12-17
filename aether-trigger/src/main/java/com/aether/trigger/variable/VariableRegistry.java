package com.aether.trigger.variable;

import com.aether.action.EvalContext;
import com.aether.registry.RegistrationHandle;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.TypeRegistry;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

public final class VariableRegistry {

    public record VariableNamespace(
            String namespace,
            VariableResolver resolver,
            String owner,
            Map<String, String> variables,
            SchemaDescriptor schema
    ) implements SchemaDescriptor.Described {
        public VariableNamespace {
            namespace = TypeRegistry.normalizeKey(namespace);
            resolver = Objects.requireNonNull(resolver, "resolver");
            owner = (owner == null || owner.isBlank()) ? "aether" : owner.trim().toLowerCase(Locale.ROOT);
            variables = variables == null ? Map.of() : Map.copyOf(variables);
            schema = schema != null ? schema : buildSchema(namespace, owner, variables);
        }

        private static SchemaDescriptor buildSchema(String namespace, String owner, Map<String, String> variables) {
            var builder = SchemaDescriptor.builder(namespace)
                    .category("variable_namespace")
                    .owner(owner);
            new TreeMap<>(variables).forEach((key, type) ->
                    builder.field(SchemaDescriptor.FieldDescriptor.of(key, mapParamKind(type), false)));
            return builder.build();
        }

        private static final Map<String, SchemaDescriptor.ParamKind> PARAM_KINDS = Map.of(
                "number", SchemaDescriptor.ParamKind.NUMBER,
                "double", SchemaDescriptor.ParamKind.NUMBER,
                "float", SchemaDescriptor.ParamKind.NUMBER,
                "integer", SchemaDescriptor.ParamKind.INTEGER,
                "int", SchemaDescriptor.ParamKind.INTEGER,
                "long", SchemaDescriptor.ParamKind.INTEGER,
                "boolean", SchemaDescriptor.ParamKind.BOOLEAN,
                "bool", SchemaDescriptor.ParamKind.BOOLEAN
        );

        private static SchemaDescriptor.ParamKind mapParamKind(@Nullable String rawType) {
            if (rawType == null) return SchemaDescriptor.ParamKind.STRING;
            return PARAM_KINDS.getOrDefault(rawType.trim().toLowerCase(Locale.ROOT), SchemaDescriptor.ParamKind.STRING);
        }
    }

    private final TypeRegistry<VariableNamespace> namespaces = new TypeRegistry<>();
    private final ConcurrentHashMap<String, Map<String, String>> descriptions = new ConcurrentHashMap<>();

    public AutoCloseable register(@Nullable Plugin owner, VariableResolver resolver) {
        Objects.requireNonNull(resolver, "resolver");
        return register(owner, resolver.namespace(), resolver, Map.of());
    }

    public AutoCloseable register(@Nullable Plugin owner, String namespace, VariableResolver resolver) {
        return register(owner, namespace, resolver, Map.of());
    }

    public AutoCloseable register(
            @Nullable Plugin owner,
            String namespace,
            VariableResolver resolver,
            @Nullable Map<String, String> variableDescriptions
    ) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(resolver, "resolver");
        String key = namespace.toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z][a-z0-9_-]*") || key.equals("target") || key.equals("var") || key.equals("random")) {
            throw new IllegalArgumentException("Invalid variable namespace: " + namespace);
        }
        String ownerName = owner == null ? "aether" : owner.getName().toLowerCase(Locale.ROOT);
        Map<String, String> descSnapshot = variableDescriptions == null ? Map.of() : Map.copyOf(variableDescriptions);
        var entry = new VariableNamespace(key, resolver, ownerName, descSnapshot, null);
        RegistrationHandle regHandle;
        synchronized (namespaces) {
            if (namespaces.contains(key)) {
                throw new IllegalArgumentException("Duplicate variable namespace: " + key);
            }
            regHandle = namespaces.register(key, entry, ownerName, TypeRegistry.DEFAULT_PRIORITY, List.of());
        }
        if (owner == null) {
            return regHandle;
        }
        var hub = AetherServiceHub.forPlugin(owner);
        AutoCloseable handle = new AutoCloseable() {
            @Override
            public void close() {
                regHandle.close();
                hub.forget(owner, this);
            }
        };
        try {
            return hub.track(owner, handle);
        } catch (RuntimeException error) {
            regHandle.close();
            throw error;
        }
    }

    public TypeRegistry<VariableNamespace> typeRegistry() {
        return namespaces;
    }

    public Set<String> namespaces() {
        return Collections.unmodifiableSet(new TreeSet<>(namespaces.primaryKeys()));
    }

    public AutoCloseable describeNamespace(@Nullable Plugin owner, String namespace, Map<String, String> variableDescriptions) {
        Objects.requireNonNull(namespace, "namespace");
        String key = namespace.toLowerCase(Locale.ROOT);
        Map<String, String> snapshot = variableDescriptions == null ? Map.of() : Map.copyOf(variableDescriptions);
        descriptions.put(key, snapshot);
        AutoCloseable handle = () -> descriptions.remove(key, snapshot);
        if (owner == null) return handle;
        var hub = AetherServiceHub.forPlugin(owner);
        AutoCloseable tracked = new AutoCloseable() {
            @Override
            public void close() throws Exception {
                handle.close();
                hub.forget(owner, this);
            }
        };
        try {
            return hub.track(owner, tracked);
        } catch (RuntimeException error) {
            descriptions.remove(key, snapshot);
            throw error;
        }
    }

    public Map<String, Map<String, String>> describedVariables() {
        var out = new TreeMap<String, Map<String, String>>();
        for (VariableNamespace ns : namespaces.values()) {
            Map<String, String> override = descriptions.get(ns.namespace());
            if (override != null && !override.isEmpty()) {
                var merged = new LinkedHashMap<>(ns.variables());
                merged.putAll(override);
                out.put(ns.namespace(), Map.copyOf(merged));
            } else {
                out.put(ns.namespace(), ns.variables());
            }
        }
        descriptions.forEach(out::putIfAbsent);
        return Collections.unmodifiableMap(out);
    }

    public @Nullable String resolve(EvalContext context, String token) {
        int colon = token.indexOf(':');
        if (colon <= 0) return null;
        var resolver = findResolver(token, colon);
        return resolver == null ? null : resolver.resolve(context, token.substring(colon + 1));
    }

    public @Nullable Object resolveRaw(EvalContext context, String token) {
        int colon = token.indexOf(':');
        if (colon <= 0) return null;
        var resolver = findResolver(token, colon);
        return resolver == null ? null : resolver.resolveRaw(context, token.substring(colon + 1));
    }

    private @Nullable VariableResolver findResolver(String token, int colon) {
        var found = namespaces.find(token.substring(0, colon));
        return found.map(VariableNamespace::resolver).orElse(null);
    }
}
