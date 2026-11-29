package com.aether.gui.menu;

import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.Map;

/**
 * Lightweight per-viewer session payload attached to a window so a single {@link CompiledMenu}
 * can be safely shared across concurrent viewers.
 */
public record MenuSession(
        @Nullable String contextTag,
        TagResolver[] resolvers,
        Map<String, Object> attributes
) {
    public static final MenuSession EMPTY = new MenuSession(null, new TagResolver[0], Map.of());

    public MenuSession {
        resolvers = resolvers != null ? resolvers : new TagResolver[0];
        attributes = attributes != null ? Collections.unmodifiableMap(attributes) : Map.of();
    }

    public static MenuSession of(TagResolver... resolvers) {
        return new MenuSession(null, resolvers, Map.of());
    }

    public static MenuSession ofContext(@Nullable String contextTag, TagResolver... resolvers) {
        return new MenuSession(contextTag, resolvers, Map.of());
    }

    @SuppressWarnings("unchecked")
    public <T> @Nullable T attribute(String key) {
        return (T) attributes.get(key);
    }
}
