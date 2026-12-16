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
        if (lower.startsWith("head:")) {
            trimmed = trimmed.substring("head:".length()).trim();
            if (trimmed.isEmpty()) return null;
            lower = trimmed.toLowerCase(Locale.ROOT);
        }
        if ("mirror".equals(lower) || "owner".equals(lower) || "player".equals(lower) || "viewer".equals(lower)) {
            return MIRROR;
        }
        if (lower.startsWith("base64:") || lower.startsWith("texture:")) {
            int colon = trimmed.indexOf(':');
            String body = trimmed.substring(colon + 1).trim();
            if (body.isEmpty()) return null;
            int split = body.indexOf('|');
            if (split >= 0) {
                return new Texture(body.substring(0, split).trim(), body.substring(split + 1).trim());
            }
            return new Texture(body, null);
        }
        if (lower.startsWith("name:")) {
            String stripped = trimmed.substring(5).trim();
            return stripped.isEmpty() ? null : new Named(stripped);
        }
        if (lower.startsWith("player:")) {
            String stripped = trimmed.substring("player:".length()).trim();
            return stripped.isEmpty() ? null : new Named(stripped);
        }
        if (looksLikeRawBase64(trimmed)) {
            return new Texture(trimmed, null);
        }
        return new Named(trimmed);
    }

    private static boolean looksLikeRawBase64(String s) {
        if (s.length() <= 32) {
            return false;
        }
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            boolean ok = (c >= 'A' && c <= 'Z') || (c >= 'a' && c <= 'z')
                    || (c >= '0' && c <= '9') || c == '+' || c == '/' || c == '=';
            if (!ok) {
                return false;
            }
        }
        return true;
    }

    static String encode(SkinSource source) {
        return switch (source) {
            case Mirror ignored -> "mirror";
            case Named named -> named.identifier();
            case Texture tex -> tex.signature() != null && !tex.signature().isBlank()
                    ? "base64:" + tex.value() + "|" + tex.signature()
                    : "base64:" + tex.value();
        };
    }

    default String encode() {
        return encode(this);
    }
}
