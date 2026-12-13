package com.aether.trigger.variable;

import com.aether.action.EvalContext;
import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

public final class VariableRegistry {
    private final ConcurrentHashMap<String, VariableResolver> resolvers = new ConcurrentHashMap<>();

    public AutoCloseable register(@Nullable Plugin owner, VariableResolver resolver) {
        Objects.requireNonNull(resolver, "resolver");
        return register(owner, resolver.namespace(), resolver);
    }

    public AutoCloseable register(@Nullable Plugin owner, String namespace, VariableResolver resolver) {
        Objects.requireNonNull(namespace, "namespace");
        Objects.requireNonNull(resolver, "resolver");
        String key = namespace.toLowerCase(Locale.ROOT);
        if (!key.matches("[a-z][a-z0-9_-]*") || key.equals("target") || key.equals("var") || key.equals("random")) {
            throw new IllegalArgumentException("Invalid variable namespace: " + namespace);
        }
        if (resolvers.putIfAbsent(key, resolver) != null) {
            throw new IllegalArgumentException("Duplicate variable namespace: " + key);
        }
        if (owner == null) {
            return () -> resolvers.remove(key, resolver);
        }
        var hub = AetherServiceHub.forPlugin(owner);
        AutoCloseable handle = new AutoCloseable() {
            @Override
            public void close() {
                resolvers.remove(key, resolver);
                hub.forget(owner, this);
            }
        };
        try {
            return hub.track(owner, handle);
        } catch (RuntimeException error) {
            resolvers.remove(key, resolver);
            throw error;
        }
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
        String ns = token.substring(0, colon);
        for (int i = 0; i < colon; i++) {
            char c = ns.charAt(i);
            if (c >= 'A' && c <= 'Z') {
                ns = ns.toLowerCase(Locale.ROOT);
                break;
            }
        }
        return resolvers.get(ns);
    }
}
