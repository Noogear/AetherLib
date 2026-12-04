package com.aether.text;

import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable result of sanitizing and parsing player-supplied MiniMessage input via
 * {@link SafeMiniMessage}, carrying the normalized raw markup, visible plain text, and parsed
 * Adventure {@link Component}.
 */
public record SanitizedText(
        String raw,
        String plain,
        Component component
) {
    public static final SanitizedText EMPTY = new SanitizedText("", "", Component.empty());

    public SanitizedText {
        raw = raw != null ? raw : "";
        plain = plain != null ? plain : "";
        component = component != null ? component : Component.empty();
    }

    public static SanitizedText plainOf(@Nullable String text) {
        if (text == null || text.isEmpty()) {
            return EMPTY;
        }
        return new SanitizedText(text, text, Component.text(text));
    }

    public int visibleLength() {
        return plain.length();
    }

    public boolean isEmpty() {
        return plain.isEmpty();
    }

    public static SanitizedText of(String raw, String plain, Component component) {
        Objects.requireNonNull(component, "component");
        return new SanitizedText(raw, plain, component);
    }
}
