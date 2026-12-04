package com.aether.text;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.ComponentLike;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Concise, type-aware placeholder resolver factory eliminating verbose
 * {@code TagResolver.builder().resolver(Placeholder.unparsed(...))} boilerplate.
 *
 * <p>Values passed into {@link #of(Object...)} or {@link #fromMap(Map)} are dispatched automatically:
 * <ul>
 *   <li>{@link ComponentLike} / {@link Component} &rarr; {@link Placeholder#component}</li>
 *   <li>{@link ParsedValue} (via {@link #parsed(String, String)}) &rarr; {@link Placeholder#parsed}</li>
 *   <li>{@link TagResolver} &rarr; included directly</li>
 *   <li>Everything else ({@link String}, {@link Number}, etc.) &rarr; safe {@link Placeholder#unparsed}</li>
 * </ul>
 */
public final class TagArgs {

    public record ParsedValue(String key, String miniMessage) {
        public ParsedValue {
            Objects.requireNonNull(key, "key");
            miniMessage = miniMessage != null ? miniMessage : "";
        }
    }

    private TagArgs() {
    }

    public static ParsedValue parsed(String key, @Nullable String miniMessage) {
        return new ParsedValue(key, miniMessage != null ? miniMessage : "");
    }

    public static TagResolver unparsed(String key, @Nullable Object value) {
        return Placeholder.unparsed(normalizeKey(key), value != null ? String.valueOf(value) : "");
    }

    public static TagResolver component(String key, @Nullable ComponentLike value) {
        return Placeholder.component(normalizeKey(key), value != null ? value.asComponent() : Component.empty());
    }

    public static TagResolver of(Object... keyValues) {
        if (keyValues == null || keyValues.length == 0) {
            return TagResolver.empty();
        }
        if (keyValues.length == 1 && keyValues[0] instanceof TagResolver single) {
            return single;
        }
        TagResolver.Builder builder = TagResolver.builder();
        int i = 0;
        while (i < keyValues.length) {
            Object item = keyValues[i];
            if (item instanceof TagResolver tr) {
                builder.resolver(tr);
                i++;
                continue;
            }
            if (item instanceof ParsedValue pv) {
                builder.resolver(Placeholder.parsed(normalizeKey(pv.key()), pv.miniMessage()));
                i++;
                continue;
            }
            if (i + 1 >= keyValues.length) {
                throw new IllegalArgumentException("Unpaired placeholder key: " + item);
            }
            String key = normalizeKey(Objects.requireNonNull(item, "placeholder key").toString());
            Object val = keyValues[i + 1];
            appendTyped(builder, key, val);
            i += 2;
        }
        return builder.build();
    }

    public static TagResolver fromMap(@Nullable Map<String, ?> map) {
        if (map == null || map.isEmpty()) {
            return TagResolver.empty();
        }
        TagResolver.Builder builder = TagResolver.builder();
        for (Map.Entry<String, ?> entry : map.entrySet()) {
            if (entry.getKey() == null) {
                continue;
            }
            appendTyped(builder, normalizeKey(entry.getKey()), entry.getValue());
        }
        return builder.build();
    }

    public static TagResolver combine(@Nullable TagResolver... resolvers) {
        if (resolvers == null || resolvers.length == 0) {
            return TagResolver.empty();
        }
        if (resolvers.length == 1) {
            return resolvers[0] != null ? resolvers[0] : TagResolver.empty();
        }
        TagResolver.Builder b = TagResolver.builder();
        for (TagResolver r : resolvers) {
            if (r != null && r != TagResolver.empty()) {
                b.resolver(r);
            }
        }
        return b.build();
    }

    private static void appendTyped(TagResolver.Builder builder, String key, @Nullable Object val) {
        if (val instanceof ComponentLike comp) {
            builder.resolver(Placeholder.component(key, comp.asComponent()));
        } else if (val instanceof ParsedValue pv) {
            builder.resolver(Placeholder.parsed(key, pv.miniMessage()));
        } else {
            builder.resolver(Placeholder.unparsed(key, val != null ? String.valueOf(val) : ""));
        }
    }

    public static String normalizeKey(String key) {
        return key.trim().toLowerCase(Locale.ROOT);
    }
}
