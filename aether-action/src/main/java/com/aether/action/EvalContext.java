package com.aether.action;

import com.aether.runtime.TypedKey;
import com.aether.text.AetherText;
import com.aether.text.TagArgs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;

/**
 * Unified read-only context passed into compiled {@link ConditionExpr}s and {@link Action}s across
 * menus, commands, NPCs, pets, minions, and event triggers.
 */
public interface EvalContext {

    @Nullable Player player();

    default @Nullable Plugin plugin() {
        return AetherText.plugin();
    }

    default Locale locale() {
        Player p = player();
        return p != null ? p.locale() : Locale.US;
    }

    default @Nullable String variable(String key) {
        return null;
    }

    default @Nullable Object rawVariable(String key) {
        return variable(key);
    }

    default double numericVariable(String key) {
        return Double.NaN;
    }

    default @Nullable Boolean boolVariable(String key) {
        return null;
    }

    default Map<String, String> variables() {
        return Map.of();
    }

    default boolean hasContextTag(String tag) {
        return false;
    }

    default <T> @Nullable T attachment(TypedKey<T> key) {
        return null;
    }

    default Map<TypedKey<?>, Object> attachments() {
        return Map.of();
    }

    default TagResolver tagResolver() {
        Map<String, String> vars = variables();
        TagResolver base = vars.isEmpty() ? TagResolver.empty() : TagArgs.fromMap(vars);
        Player p = player();
        if (p == null) {
            return base;
        }
        TagResolver playerTag = TagArgs.of("player", p.getName(), "uuid", p.getUniqueId().toString());
        return base == TagResolver.empty() ? playerTag : TagResolver.resolver(playerTag, base);
    }

    default @Nullable Component resolveLangKey(String key, TagResolver... resolvers) {
        return null;
    }

    default @Nullable Component renderComponent(String raw) {
        return null;
    }

    default boolean playSound(String rawSpec) {
        return false;
    }

    default @Nullable ActionResult dispatchCommand(String rawPayload, boolean console) {
        return null;
    }

    default void scheduleReactionContinuation(long ticks, Runnable resume) {
        Action.scheduleResume(this, ticks, resume);
    }

    default boolean handleTrailingReactionDelay() { return false; }

    default void onDeferredReactionComplete(ActionResult result) {}

    /**
     * Single-pass expansion of {@code {player}}, {@code {uuid}}, context {@code {var}} tokens,
     * and external PlaceholderAPI tokens (zero O(|V| * |S|) intermediate string allocations).
     */
    default String expand(@Nullable String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String text = input;
        int brace = text.indexOf('{');
        if (brace >= 0) {
            Player p = player();
            int len = text.length();
            StringBuilder sb = null;
            int cursor = 0;
            while (brace >= 0) {
                int close = text.indexOf('}', brace + 1);
                if (close < 0) break;
                String key = text.substring(brace + 1, close);
                String val = resolveToken(key, p);
                if (val != null) {
                    if (sb == null) sb = new StringBuilder(len + 16);
                    sb.append(text, cursor, brace).append(val);
                    cursor = close + 1;
                    brace = text.indexOf('{', cursor);
                } else {
                    brace = text.indexOf('{', brace + 1);
                }
            }
            if (sb != null) {
                sb.append(text, cursor, len);
                text = sb.toString();
            }
        }
        if (text.indexOf('%') >= 0) {
            Player p = player();
            text = AetherText.applyExternalPlaceholders(p, p, text);
        }
        return text;
    }

    default @Nullable String resolveVariable(String key) {
        return resolveToken(key, player());
    }

    private @Nullable String resolveToken(String key, @Nullable Player p) {
        if (key.isEmpty()) return null;
        if (p != null) {
            if ("player".equals(key)) return p.getName();
            if ("uuid".equals(key)) return p.getUniqueId().toString();
        }
        if (key.startsWith("random:")) {
            int separator = key.indexOf("..", 7);
            if (separator < 0) return null;
            try {
                int min = Integer.parseInt(key, 7, separator, 10);
                int max = Integer.parseInt(key, separator + 2, key.length(), 10);
                if (max < min) return null;
                return Long.toString(java.util.concurrent.ThreadLocalRandom.current().nextLong(min, (long) max + 1));
            } catch (NumberFormatException invalid) {
                return null;
            }
        }
        return variable(key);
    }

    static EvalContext withLangResolver(
            EvalContext delegate,
            BiFunction<String, TagResolver[], @Nullable Component> resolver
    ) {
        Objects.requireNonNull(delegate, "delegate");
        Objects.requireNonNull(resolver, "resolver");
        return new EvalContext() {
            @Override public @Nullable Player player() { return delegate.player(); }
            @Override public @Nullable Plugin plugin() { return delegate.plugin(); }
            @Override public Locale locale() { return delegate.locale(); }
            @Override public @Nullable String variable(String key) { return delegate.variable(key); }
            @Override public @Nullable Object rawVariable(String key) { return delegate.rawVariable(key); }
            @Override public double numericVariable(String key) { return delegate.numericVariable(key); }
            @Override public @Nullable Boolean boolVariable(String key) { return delegate.boolVariable(key); }
            @Override public Map<String, String> variables() { return delegate.variables(); }
            @Override public boolean hasContextTag(String tag) { return delegate.hasContextTag(tag); }
            @Override public <T> @Nullable T attachment(TypedKey<T> key) { return delegate.attachment(key); }
            @Override public Map<TypedKey<?>, Object> attachments() { return delegate.attachments(); }
            @Override public TagResolver tagResolver() { return delegate.tagResolver(); }
            @Override public void scheduleReactionContinuation(long ticks, Runnable resume) {
                delegate.scheduleReactionContinuation(ticks, resume);
            }
            @Override public boolean handleTrailingReactionDelay() { return delegate.handleTrailingReactionDelay(); }
            @Override public void onDeferredReactionComplete(ActionResult result) {
                delegate.onDeferredReactionComplete(result);
            }
            @Override public @Nullable Component resolveLangKey(String key, TagResolver... resolvers) {
                return resolver.apply(key, resolvers);
            }
            @Override public @Nullable Component renderComponent(String raw) {
                return delegate.renderComponent(raw);
            }
            @Override public boolean playSound(String rawSpec) {
                return delegate.playSound(rawSpec);
            }
            @Override public @Nullable ActionResult dispatchCommand(String rawPayload, boolean console) {
                return delegate.dispatchCommand(rawPayload, console);
            }
        };
    }

    static Simple of(@Nullable Plugin plugin, @Nullable Player player) {
        return new Simple(plugin, player, Map.of(), Set.of(), null, Map.of());
    }

    static Simple of(@Nullable Plugin plugin, @Nullable Player player, Map<String, String> variables) {
        return new Simple(plugin, player, variables, Set.of(), null, Map.of());
    }

    static Simple of(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            Set<String> contextTags
    ) {
        return new Simple(plugin, player, variables, contextTags, null, Map.of());
    }

    static Simple of(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            Set<String> contextTags,
            Map<TypedKey<?>, Object> attachments
    ) {
        return new Simple(plugin, player, variables, contextTags, null, attachments);
    }

    record Simple(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            Set<String> contextTags,
            @Nullable Locale explicitLocale,
            Map<TypedKey<?>, Object> attachments
    ) implements EvalContext {
        public Simple(@Nullable Plugin plugin, @Nullable Player player, Map<String, String> variables,
                      Set<String> contextTags, @Nullable Locale explicitLocale) {
            this(plugin, player, variables, contextTags, explicitLocale, Map.of());
        }

        public Simple {
            variables = variables != null ? Map.copyOf(variables) : Map.of();
            contextTags = contextTags != null ? Set.copyOf(contextTags) : Set.of();
            attachments = attachments != null ? Map.copyOf(attachments) : Map.of();
        }

        public <T> Simple withAttachment(TypedKey<T> key, T value) {
            var copy = new java.util.HashMap<TypedKey<?>, Object>(attachments);
            copy.put(key, key.type().cast(value));
            return new Simple(plugin, player, variables, contextTags, explicitLocale, copy);
        }

        @Override
        public <T> @Nullable T attachment(TypedKey<T> key) {
            Object raw = attachments.get(key);
            return raw != null && key.type().isInstance(raw) ? key.type().cast(raw) : null;
        }

        @Override
        public @Nullable Plugin plugin() {
            return plugin != null ? plugin : AetherText.plugin();
        }

        @Override
        public Locale locale() {
            if (explicitLocale != null) {
                return explicitLocale;
            }
            return player != null ? player.locale() : Locale.US;
        }

        @Override
        public @Nullable String variable(String key) {
            return variables.get(key);
        }

        @Override
        public boolean hasContextTag(String tag) {
            if (tag == null) {
                return false;
            }
            return contextTags.contains(tag.trim().toLowerCase(Locale.ROOT));
        }
    }
}
