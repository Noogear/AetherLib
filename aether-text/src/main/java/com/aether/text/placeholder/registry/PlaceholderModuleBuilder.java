package com.aether.text.placeholder.registry;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;

public final class PlaceholderModuleBuilder {
    @FunctionalInterface
    public interface Resolver {
        @Nullable String resolve(PlaceholderContext context, ParsedArgs args);
    }

    private final CompiledExpansion expansion;
    private final String namespace;
    private final String owner;
    private final List<Definition> definitions = new ArrayList<>();
    private String defaultTag;
    private Consumer<CompiledExpansion.Module> onRegister = ignored -> {};

    PlaceholderModuleBuilder(CompiledExpansion expansion, String namespace, String owner) {
        this.expansion = expansion;
        this.namespace = CompiledExpansion.normalize(namespace);
        this.owner = Objects.requireNonNull(owner);
        this.defaultTag = this.namespace;
    }

    public PlaceholderModuleBuilder defaultTag(String tag) {
        defaultTag = CompiledExpansion.normalize(Objects.requireNonNull(tag));
        return this;
    }

    public PlaceholderModuleBuilder onRegister(Consumer<CompiledExpansion.Module> callback) {
        onRegister = Objects.requireNonNull(callback);
        return this;
    }

    public PlaceholderModuleBuilder global(String key, CachePolicy cache, Function<PlaceholderContext, String> resolver) {
        return exact(key, forScope(cache, CachePolicy.Scope.GLOBAL), null, defaultTag, false, resolver);
    }

    public PlaceholderModuleBuilder player(String key, CachePolicy cache, Function<PlaceholderContext, String> resolver) {
        return exact(key, forScope(cache, CachePolicy.Scope.PLAYER), null, defaultTag, false, resolver);
    }

    public PlaceholderModuleBuilder player(String key, ContextKey<?> group, CachePolicy cache,
                                           Function<PlaceholderContext, String> resolver) {
        return exact(key, forScope(cache, CachePolicy.Scope.PLAYER), group, defaultTag, false, resolver);
    }

    public PlaceholderModuleBuilder scoped(String key, ContextKey<?> group, CachePolicy cache,
                                           Function<PlaceholderContext, String> resolver) {
        return exact(key, forScope(cache, CachePolicy.Scope.GROUP), group, defaultTag, false, resolver);
    }

    public PlaceholderModuleBuilder relational(String key, CachePolicy cache, Function<PlaceholderContext, String> resolver) {
        return exact(key, cache, null, defaultTag, true, resolver);
    }

    public PlaceholderModuleBuilder relational(String key, ContextKey<?> group, CachePolicy cache,
                                               Function<PlaceholderContext, String> resolver) {
        return exact(key, cache, group, defaultTag, true, resolver);
    }

    public PlaceholderModuleBuilder pattern(String key, CachePolicy cache, Resolver resolver) {
        return pattern(key, null, cache, defaultTag, resolver);
    }

    public PlaceholderModuleBuilder pattern(String key, @Nullable ContextKey<?> group, CachePolicy cache,
                                            String tag, Resolver resolver) {
        String fullKey = fullKey(key);
        definitions.add(new Definition(fullKey, new PrefixPattern(fullKey), false, checked(cache, group, false),
                group, CompiledExpansion.normalize(Objects.requireNonNull(tag)), resolver));
        return this;
    }

    private PlaceholderModuleBuilder exact(String key, CachePolicy cache, @Nullable ContextKey<?> group,
                                           String tag, boolean relational, Function<PlaceholderContext, String> resolver) {
        String fullKey = fullKey(key);
        if (fullKey.indexOf('{') >= 0 || fullKey.indexOf('}') >= 0) {
            throw new IllegalArgumentException("Use pattern() for parameterized placeholders: " + fullKey);
        }
        definitions.add(new Definition(fullKey, null, relational, checked(cache, group, relational), group, tag,
                (context, args) -> resolver.apply(context)));
        return this;
    }

    private String fullKey(String key) {
        String normalized = CompiledExpansion.normalize(key);
        if (normalized.isEmpty()) {
            throw new IllegalArgumentException("Empty placeholder key");
        }
        return namespace.isEmpty() ? normalized : namespace + "_" + normalized;
    }

    private static CachePolicy forScope(CachePolicy policy, CachePolicy.Scope expected) {
        if (policy.scope() != CachePolicy.Scope.NONE && policy.scope() != expected) {
            throw new IllegalArgumentException("Expected " + expected + " placeholder cache, got " + policy.scope());
        }
        return policy;
    }

    private static CachePolicy checked(CachePolicy policy, @Nullable ContextKey<?> group, boolean relational) {
        if (policy.scope() == CachePolicy.Scope.GROUP && group == null
                || policy.scope() == CachePolicy.Scope.GLOBAL && group != null
                || (policy.scope() != CachePolicy.Scope.NONE
                && (policy.scope() == CachePolicy.Scope.RELATIONAL) != relational)) {
            throw new IllegalArgumentException("Invalid placeholder cache scope: " + policy.scope());
        }
        return policy;
    }

    public CompiledExpansion.Module register() {
        var module = expansion.register(namespace, owner, List.copyOf(definitions));
        try {
            onRegister.accept(module);
            return module;
        } catch (RuntimeException | Error failure) {
            module.close();
            throw failure;
        }
    }

    record Definition(String key, @Nullable PrefixPattern pattern, boolean relational, CachePolicy cache,
                      @Nullable ContextKey<?> group, String tag, Resolver resolver) { }
}
