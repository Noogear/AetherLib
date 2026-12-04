package com.aether.text.placeholder;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.jetbrains.annotations.Nullable;

/**
 * Zero-regex converter turning arbitrary external placeholder return strings into safe Adventure
 * {@link Component}s while preventing MiniMessage tag injection.
 */
public final class LegacyTextConverter {

    private static final LegacyComponentSerializer LEGACY_SECTION = LegacyComponentSerializer.builder()
            .character('§')
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private static final LegacyComponentSerializer LEGACY_AMPERSAND = LegacyComponentSerializer.builder()
            .character('&')
            .hexColors()
            .useUnusualXRepeatedCharacterHexFormat()
            .build();

    private LegacyTextConverter() {
    }

    public static Component toSafeComponent(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return Component.empty();
        }
        boolean hasSection = false;
        boolean hasAmpCode = false;
        int len = value.length();
        for (int i = 0; i < len - 1; i++) {
            char c = value.charAt(i);
            if (c == '§') {
                hasSection = true;
            } else if (c == '&' && isLegacyCodeChar(value.charAt(i + 1))) {
                hasAmpCode = true;
            }
        }
        if (!hasSection && !hasAmpCode) {
            return Component.text(value);
        }
        if (hasSection && !hasAmpCode) {
            return LEGACY_SECTION.deserialize(value);
        }
        if (!hasSection) {
            return LEGACY_AMPERSAND.deserialize(value);
        }
        StringBuilder normalized = new StringBuilder(len);
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c == '&' && i + 1 < len && isLegacyCodeChar(value.charAt(i + 1))) {
                normalized.append('§');
            } else {
                normalized.append(c);
            }
        }
        return LEGACY_SECTION.deserialize(normalized.toString());
    }

    public static String escapeMiniMessageAttribute(@Nullable String value) {
        if (value == null || value.isEmpty()) {
            return "";
        }
        int len = value.length();
        StringBuilder sb = null;
        for (int i = 0; i < len; i++) {
            char c = value.charAt(i);
            if (c == '\\' || c == '\'' || c == '"' || c == '<' || c == '>') {
                if (sb == null) {
                    sb = new StringBuilder(len + 8);
                    sb.append(value, 0, i);
                }
                sb.append('\\').append(c);
            } else if (sb != null) {
                sb.append(c);
            }
        }
        return sb != null ? sb.toString() : value;
    }

    private static boolean isLegacyCodeChar(char c) {
        return (c >= '0' && c <= '9')
                || (c >= 'a' && c <= 'f')
                || (c >= 'A' && c <= 'F')
                || (c >= 'k' && c <= 'o')
                || (c >= 'K' && c <= 'O')
                || c == 'r' || c == 'R'
                || c == 'x' || c == 'X'
                || c == '#';
    }
}
