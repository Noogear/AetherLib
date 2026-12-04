package com.aether.action;

import com.aether.text.AetherText;
import com.aether.text.TagArgs;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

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

    default Map<String, String> variables() {
        return Map.of();
    }

    default boolean hasContextTag(String tag) {
        return false;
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

    /**
     * Expands {@code {player}}, {@code {uuid}}, context {@code {var}} tokens, and external
     * PlaceholderAPI tokens into a plain string (for commands, comparisons, and custom prefixes).
     */
    default String expand(@Nullable String input) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String text = input;
        Player p = player();
        if (p != null && text.indexOf('{') >= 0) {
            if (text.contains("{player}")) {
                text = text.replace("{player}", p.getName());
            }
            if (text.contains("{uuid}")) {
                text = text.replace("{uuid}", p.getUniqueId().toString());
            }
        }
        if (text.indexOf('{') >= 0) {
            Map<String, String> vars = variables();
            if (!vars.isEmpty()) {
                for (Map.Entry<String, String> e : vars.entrySet()) {
                    String token = "{" + e.getKey() + "}";
                    if (text.contains(token)) {
                        text = text.replace(token, e.getValue() != null ? e.getValue() : "");
                    }
                }
            }
        }
        if (text.indexOf('%') >= 0) {
            text = AetherText.applyExternalPlaceholders(p, p, text);
        }
        return text;
    }

    static Simple of(@Nullable Plugin plugin, @Nullable Player player) {
        return new Simple(plugin, player, Map.of(), Set.of(), null);
    }

    static Simple of(@Nullable Plugin plugin, @Nullable Player player, Map<String, String> variables) {
        return new Simple(plugin, player, variables, Set.of(), null);
    }

    static Simple of(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            Set<String> contextTags
    ) {
        return new Simple(plugin, player, variables, contextTags, null);
    }

    record Simple(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            Set<String> contextTags,
            @Nullable Locale explicitLocale
    ) implements EvalContext {
        public Simple {
            variables = variables != null ? Map.copyOf(variables) : Map.of();
            contextTags = contextTags != null ? Set.copyOf(contextTags) : Set.of();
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
