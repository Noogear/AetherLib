package com.aether.gui.trmenu;

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Map;

/**
 * Lightweight per-viewer session payload stored in Sparrow-UI {@code Window#data()} so a single
 * compiled {@link CompiledTrMenu} (and its shared {@code Structure}, {@code Pane}, and {@code Item}
 * graph) can be safely shared across all concurrent viewers with zero per-open component rebuilds.
 */
public record MenuSessionData(
        @Nullable String contextTag,
        TagResolver[] resolvers,
        Map<String, Object> attributes
) {
    public static final MenuSessionData EMPTY = new MenuSessionData(null, new TagResolver[0], Map.of());

    public MenuSessionData {
        resolvers = resolvers != null ? resolvers : new TagResolver[0];
        attributes = attributes != null ? Collections.unmodifiableMap(attributes) : Map.of();
    }

    public static MenuSessionData of(TagResolver... resolvers) {
        return new MenuSessionData(null, resolvers, Map.of());
    }

    public static MenuSessionData ofContext(@Nullable String contextTag, TagResolver... resolvers) {
        return new MenuSessionData(contextTag, resolvers, Map.of());
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T attribute(String key) {
        return (T) attributes.get(key);
    }
}
