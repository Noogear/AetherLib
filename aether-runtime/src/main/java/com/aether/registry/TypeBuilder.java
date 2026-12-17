package com.aether.registry;

import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Function;

/**
 * BetterGUI-style open-closed functional builder ({@code FunctionalMassBuilder<I, O>} equivalent).
 * Maps primary type keys and aliases to factory functions with optional self-describing
 * {@link SchemaDescriptor} metadata.
 */
public class TypeBuilder<I, O> {

    public record TypeEntry<I, O>(
            String primaryKey,
            List<String> aliases,
            Function<I, O> factory,
            @Nullable SchemaDescriptor schema
    ) implements SchemaDescriptor.Described {

        public TypeEntry {
            primaryKey = TypeRegistry.normalizeKey(primaryKey);
            aliases = aliases == null ? List.of() : List.copyOf(aliases);
            factory = Objects.requireNonNull(factory, "factory");
        }

        public static <I, O> TypeEntry<I, O> of(
                String primaryKey,
                Function<I, O> factory,
                @Nullable SchemaDescriptor schema,
                String... aliases
        ) {
            return new TypeEntry<>(primaryKey, aliases == null ? List.of() : List.of(aliases), factory, schema);
        }

        @Override
        public SchemaDescriptor schema() {
            return schema != null ? schema : SchemaDescriptor.minimal(primaryKey, aliases);
        }
    }

    private final TypeRegistry<TypeEntry<I, O>> registry = new TypeRegistry<>();

    public RegistrationHandle register(Function<I, O> factory, String primaryKey, String... aliases) {
        Objects.requireNonNull(factory, "factory");
        List<String> aliasList = aliases == null ? List.of() : List.of(aliases);
        return register(new TypeEntry<>(primaryKey, aliasList, factory, null));
    }

    public RegistrationHandle register(
            Function<I, O> factory,
            @Nullable SchemaDescriptor schema,
            String primaryKey,
            String... aliases
    ) {
        Objects.requireNonNull(factory, "factory");
        List<String> aliasList = aliases == null ? List.of() : List.of(aliases);
        return register(new TypeEntry<>(primaryKey, aliasList, factory, schema));
    }

    public RegistrationHandle register(TypeEntry<I, O> entry) {
        String owner = entry.schema != null ? entry.schema.owner() : "aether";
        return register(entry, owner, TypeRegistry.DEFAULT_PRIORITY);
    }

    public RegistrationHandle register(TypeEntry<I, O> entry, String owner, int priority) {
        Objects.requireNonNull(entry, "entry");
        return registry.register(entry.primaryKey(), entry, owner, priority, entry.aliases());
    }

    public Optional<O> build(@Nullable String typeKey, I input) {
        return registry.find(typeKey).map(entry -> entry.factory().apply(input));
    }

    public O buildOrDefault(@Nullable String typeKey, I input, Function<I, O> fallback) {
        Objects.requireNonNull(fallback, "fallback");
        return registry.find(typeKey)
                .map(entry -> entry.factory().apply(input))
                .orElseGet(() -> fallback.apply(input));
    }

    public Optional<TypeEntry<I, O>> findEntry(@Nullable String typeKey) {
        return registry.find(typeKey);
    }

    public boolean contains(@Nullable String typeKey) {
        return registry.contains(typeKey);
    }

    public Collection<TypeEntry<I, O>> entries() {
        return registry.values();
    }

    public List<SchemaDescriptor> schemas() {
        List<SchemaDescriptor> out = new ArrayList<>();
        for (TypeEntry<I, O> entry : registry.values()) {
            out.add(entry.schema());
        }
        return List.copyOf(out);
    }

    public int unregisterOwner(@Nullable String owner) {
        return registry.unregisterOwner(owner);
    }

    public TypeRegistry<TypeEntry<I, O>> registry() {
        return registry;
    }

    public void clear() {
        registry.clear();
    }
}
