package com.aether.config.paper.action;

import com.aether.config.paper.MessageBundle;
import com.aether.config.paper.RichMessageSpec;
import com.aether.config.paper.SoundSpec;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiConsumer;
import java.util.function.Function;

/**
 * GUI-independent declarative action DSL shared across NPCs, pets, minions, menus, and triggers.
 *
 * <p>Supports both colon syntax ({@code console: ...}, {@code command: ...}, {@code tell: ...},
 * {@code sound: ...}, {@code actionbar: ...}, {@code title: ...}, {@code bossbar: ...},
 * {@code delay: <ticks>}) and bracket syntax ({@code [CONSOLE] ...}, {@code [PLAYER] ...},
 * {@code [MESSAGE] ...}, {@code [MENU] ...}, {@code [SOUND] ...}, {@code [IF <cond>] <action>}),
 * plus custom prefix handlers registered via {@link Registry}.
 */
@FunctionalInterface
public interface ScriptAction {

    ScriptAction NOOP = ctx -> {};

    void execute(ActionContext ctx);

    record ActionContext(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            @Nullable MessageBundle messages
    ) {
        public ActionContext {
            variables = variables != null ? Map.copyOf(variables) : Map.of();
        }

        public String expand(@Nullable String input) {
            return expandTokens(input, player, variables);
        }
    }

    final class Registry {
        private final java.util.Map<String, Function<String, ScriptAction>> prefixes =
                new java.util.concurrent.ConcurrentHashMap<>();
        private final java.util.Map<String, java.util.function.BiPredicate<Player, String>> conditionEvaluators =
                new java.util.concurrent.ConcurrentHashMap<>();

        public Registry registerPrefix(String prefix, BiConsumer<ActionContext, String> handler) {
            if (prefix != null && !prefix.isBlank() && handler != null) {
                prefixes.put(prefix.trim().toLowerCase(Locale.ROOT), payload -> ctx -> handler.accept(ctx, ctx.expand(payload)));
            }
            return this;
        }

        public Registry registerCondition(String prefix, java.util.function.BiPredicate<Player, String> evaluator) {
            if (prefix != null && !prefix.isBlank() && evaluator != null) {
                conditionEvaluators.put(prefix.trim().toLowerCase(Locale.ROOT), evaluator);
            }
            return this;
        }

        public ScriptAction compile(@Nullable String raw) {
            return ScriptAction.compile(raw, this);
        }

        public List<ScriptAction> compileAll(@Nullable List<String> lines) {
            if (lines == null || lines.isEmpty()) {
                return List.of();
            }
            return lines.stream().map(this::compile).toList();
        }

        public void executeAll(@Nullable List<ScriptAction> actions, ActionContext ctx) {
            ScriptAction.executeSequence(actions, 0, ctx);
        }
    }

    static ScriptAction compile(@Nullable String raw) {
        return compile(raw, null);
    }

    static ScriptAction compile(@Nullable String raw, @Nullable Registry registry) {
        if (raw == null || raw.isBlank()) {
            return NOOP;
        }
        String trimmed = raw.trim();
        // Conditional prefix: [IF <expr>] <action>
        if (trimmed.regionMatches(true, 0, "[IF ", 0, 4)) {
            int close = trimmed.indexOf(']');
            if (close > 4 && close + 1 < trimmed.length()) {
                String condText = trimmed.substring(4, close).trim();
                String innerRaw = trimmed.substring(close + 1).trim();
                ConditionExpr cond = ConditionExpr.compile(
                        condText,
                        registry != null ? registry.conditionEvaluators : null,
                        null
                );
                ScriptAction inner = compile(innerRaw, registry);
                return ctx -> {
                    if (cond.test(ctx.player(), ctx.variables())) {
                        inner.execute(ctx);
                    }
                };
            }
        }

        // Bracket syntax: [TAG] payload
        if (trimmed.startsWith("[")) {
            int close = trimmed.indexOf(']');
            if (close > 1) {
                String tag = trimmed.substring(1, close).trim().toLowerCase(Locale.ROOT);
                String payload = trimmed.substring(close + 1).trim();
                return compileTyped(tag, payload, registry);
            }
        }

        int colon = trimmed.indexOf(':');
        if (colon > 0) {
            String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
            String payload = trimmed.substring(colon + 1).trim();
            return compileTyped(prefix, payload, registry);
        }

        // Bare line fallback: treat as player command
        return compileTyped("command", trimmed, registry);
    }

    private static ScriptAction compileTyped(String prefix, String payload, @Nullable Registry registry) {
        String normPrefix = switch (prefix) {
            case "message", "msg", "tell" -> "tell";
            case "player", "cmd", "command" -> "command";
            case "console" -> "console";
            case "sound" -> "sound";
            case "actionbar" -> "actionbar";
            case "title" -> "title";
            case "bossbar" -> "bossbar";
            default -> prefix;
        };
        if (registry != null) {
            var custom = registry.prefixes.get(normPrefix);
            if (custom != null) {
                return custom.apply(payload);
            }
        }
        return switch (normPrefix) {
            case "sound" -> {
                SoundSpec spec = SoundSpec.parse(payload);
                yield ctx -> {
                    if (ctx.player() != null && !spec.isSilent()) {
                        spec.play(ctx.player());
                    }
                };
            }
            case "tell" -> ctx -> {
                if (ctx.player() == null) return;
                String text = ctx.expand(payload);
                if (ctx.messages() != null && !text.contains("<") && !text.contains(" ") && ctx.messages().hasKey(ctx.player().locale(), text)) {
                    ctx.messages().send(ctx.player(), text);
                } else {
                    ctx.player().sendMessage(MiniMessage.miniMessage().deserialize(text));
                }
            };
            case "actionbar" -> ctx -> {
                if (ctx.player() == null) return;
                ctx.player().sendActionBar(MiniMessage.miniMessage().deserialize(ctx.expand(payload)));
            };
            case "title" -> ctx -> {
                if (ctx.player() == null) return;
                String expanded = ctx.expand(payload);
                String[] parts = expanded.split("\\|", -1);
                Component main = MiniMessage.miniMessage().deserialize(parts[0]);
                Component sub = parts.length >= 2 ? MiniMessage.miniMessage().deserialize(parts[1]) : Component.empty();
                long fadeIn = parts.length >= 3 ? parseLong(parts[2], 250L) : 250L;
                long stay = parts.length >= 4 ? parseLong(parts[3], 2000L) : 2000L;
                long fadeOut = parts.length >= 5 ? parseLong(parts[4], 500L) : 500L;
                ctx.player().showTitle(Title.title(main, sub,
                        Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut))));
            };
            case "bossbar" -> ctx -> {
                if (ctx.player() == null) return;
                String expanded = ctx.expand(payload);
                String[] parts = expanded.split("\\|", -1);
                String text = parts[0];
                BossBar.Color color = parts.length >= 2 ? RichMessageSpec.parseBossBarColor(parts[1], BossBar.Color.PURPLE) : BossBar.Color.PURPLE;
                BossBar.Overlay overlay = parts.length >= 3 ? RichMessageSpec.parseBossBarOverlay(parts[2], BossBar.Overlay.PROGRESS) : BossBar.Overlay.PROGRESS;
                long durationMs = parts.length >= 4 ? parseLong(parts[3], RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS) : RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS;
                new RichMessageSpec(null, null, null, null, 0, 0, 0, null, text, color, overlay, 1.0f, durationMs)
                        .deliver(ctx.player(), "", net.kyori.adventure.text.minimessage.tag.resolver.TagResolver.empty(), ctx.plugin());
            };
            case "command" -> ctx -> {
                if (ctx.player() == null || Bukkit.getServer() == null) return;
                String cmd = stripLeadingSlash(ctx.expand(payload));
                if (!cmd.isEmpty()) {
                    ctx.player().performCommand(cmd);
                }
            };
            case "console" -> ctx -> {
                if (Bukkit.getServer() == null) return;
                String cmd = stripLeadingSlash(ctx.expand(payload));
                if (cmd.isEmpty()) return;
                if (ctx.plugin() != null) {
                    Bukkit.getGlobalRegionScheduler().execute(ctx.plugin(), () ->
                            Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
                } else {
                    Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                }
            };
            default -> NOOP;
        };
    }

    static void executeSequence(@Nullable List<ScriptAction> actions, int index, ActionContext ctx) {
        if (actions == null || index >= actions.size()) {
            return;
        }
        for (int i = index; i < actions.size(); i++) {
            ScriptAction action = actions.get(i);
            if (action instanceof DelayAction(long ticks)) {
                int nextIdx = i + 1;
                if (nextIdx >= actions.size()) {
                    return;
                }
                if (ctx.plugin() != null && ctx.player() != null && Bukkit.getServer() != null) {
                    ctx.player().getScheduler().runDelayed(ctx.plugin(), t -> executeSequence(actions, nextIdx, ctx), null, Math.max(1L, ticks));
                    return;
                }
                continue;
            }
            if (action != null) {
                action.execute(ctx);
            }
        }
    }

    static ScriptAction delay(long ticks) {
        return new DelayAction(Math.max(1L, ticks));
    }

    record DelayAction(long ticks) implements ScriptAction {
        @Override
        public void execute(ActionContext ctx) {
        }
    }

    static String expandTokens(@Nullable String input, @Nullable Player player, Map<String, String> variables) {
        if (input == null || input.isEmpty()) {
            return "";
        }
        String out = input;
        if (player != null) {
            out = out.replace("{player}", player.getName())
                    .replace("<player>", player.getName())
                    .replace("{uuid}", player.getUniqueId().toString())
                    .replace("<uuid>", player.getUniqueId().toString());
            Location loc = player.getLocation();
            if (loc.getWorld() != null) {
                out = out.replace("{world}", loc.getWorld().getName())
                        .replace("{x}", String.valueOf(loc.getBlockX()))
                        .replace("{y}", String.valueOf(loc.getBlockY()))
                        .replace("{z}", String.valueOf(loc.getBlockZ()));
            }
        }
        for (Map.Entry<String, String> entry : variables.entrySet()) {
            String k = entry.getKey();
            String v = entry.getValue() != null ? entry.getValue() : "";
            out = out.replace("{" + k + "}", v).replace("<" + k + ">", v);
        }
        return out;
    }

    private static String stripLeadingSlash(String cmd) {
        String t = cmd.trim();
        return t.startsWith("/") ? t.substring(1).trim() : t;
    }

    private static long parseLong(String s, long fallback) {
        try {
            return Long.parseLong(s.trim());
        } catch (NumberFormatException ex) {
            return fallback;
        }
    }
}
