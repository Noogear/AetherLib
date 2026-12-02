package com.aether.hook.skin;

import org.jetbrains.annotations.Nullable;

import java.util.Locale;

/**
 * Declarative skin resolution source shared by virtual player entities and skull heads.
 */
public sealed interface SkinSource permits SkinSource.Mirror, SkinSource.Named, SkinSource.Texture {

    Mirror MIRROR = new Mirror();

    record Mirror() implements SkinSource {
    }

    record Named(String identifier) implements SkinSource {
    }

    record Texture(String value, @Nullable String signature) implements SkinSource {
    }

    static @Nullable SkinSource parse(@Nullable String raw) {
        if (raw == null || raw.isBlank()) {
            return null;
        }
        String trimmed = raw.trim();
        String lower = trimmed.toLowerCase(Locale.ROOT);
        if ("mirror".equals(lower) || "owner".equals(lower) || "player".equals(lower)) {
            return MIRROR;
        }
        if (lower.startsWith("base64:") || lower.startsWith("texture:")) {
            int colon = trimmed.indexOf(':');
            String body = trimmed.substring(colon + 1).trim();
            int split = body.indexOf('|');
            if (split >= 0) {
                return new Texture(body.substring(0, split).trim(), body.substring(split + 1).trim());
            }
            return new Texture(body, null);
        }
        if (trimmed.length() > 64 && !trimmed.contains("://")) {
            return new Texture(trimmed, null);
        }
        return new Named(trimmed);
    }
}
