package com.aether.action;

import com.aether.text.AetherText;
import com.aether.text.CompiledMessage;
import com.aether.text.RichMessageSpec;
import com.aether.text.SoundSpec;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * Unified startup-compiled action interface backed by {@code aether-text}'s {@link CompiledMessage},
 * {@link RichMessageSpec}, and {@link SoundSpec}. Supports colon syntax ({@code tell: ...}),
 * bracket syntax ({@code [MESSAGE] ...}), conditional guards ({@code [IF <expr>] <action>}),
 * Folia-safe {@code delay: <ticks>}, and custom prefix handlers with {@link AutoCloseable} teardown.
 */
@FunctionalInterface
public interface Action {

    Action NOOP = ctx -> ActionResult.CONTINUE;

    ActionResult execute(EvalContext ctx);

    static void executeAll(@Nullable List<Action> actions, EvalContext ctx) {
        if (actions == null || actions.isEmpty()) {
            return;
        }
        executeSequence(actions, 0, ctx);
    }

    static void executeSequence(List<Action> actions, int startIndex, EvalContext ctx) {
        for (int i = startIndex; i < actions.size(); i++) {
            Action action = actions.get(i);
            if (action == null) {
                continue;
            }
            ActionResult res = action.execute(ctx);
            if (res instanceof ActionResult.Stop) {
                return;
            }
            if (res instanceof ActionResult.Delay delay) {
                int nextIdx = i + 1;
                if (nextIdx >= actions.size()) {
                    return;
                }
                Plugin plugin = ctx.plugin();
                if (plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null) {
                    continue;
                }
                Player player = ctx.player();
                if (player != null) {
                    player.getScheduler().runDelayed(plugin, t -> {
                        if (player.isOnline()) {
                            executeSequence(actions, nextIdx, ctx);
                        }
                    }, null, delay.ticks());
                } else {
                    Bukkit.getGlobalRegionScheduler().runDelayed(plugin, t ->
                            executeSequence(actions, nextIdx, ctx), delay.ticks());
                }
                return;
            }
        }
    }

    static Action compile(@Nullable String raw) {
        return DEFAULT_REGISTRY.compile(raw);
    }

    Registry DEFAULT_REGISTRY = new Registry();

    final class Registry {
        private final Map<String, Function<String, Action>> prefixes = new ConcurrentHashMap<>();
        private final Map<String, BiPredicate<EvalContext, String>> conditionEvaluators = new ConcurrentHashMap<>();

        public AutoCloseable registerPrefix(String prefix, BiConsumer<EvalContext, String> handler) {
            Objects.requireNonNull(prefix, "prefix");
            Objects.requireNonNull(handler, "handler");
            return registerPrefixCompiler(prefix, payload -> ctx -> {
                handler.accept(ctx, ctx.expand(payload));
                return ActionResult.CONTINUE;
            });
        }

        public AutoCloseable registerPrefixCompiler(String prefix, Function<String, Action> compiler) {
            String key = prefix.trim().toLowerCase(Locale.ROOT);
            Objects.requireNonNull(compiler, "compiler");
            prefixes.put(key, compiler);
            return () -> prefixes.remove(key, compiler);
        }

        public AutoCloseable registerCondition(String prefix, BiPredicate<EvalContext, String> evaluator) {
            String key = prefix.trim().toLowerCase(Locale.ROOT);
            Objects.requireNonNull(evaluator, "evaluator");
            conditionEvaluators.put(key, evaluator);
            return () -> conditionEvaluators.remove(key, evaluator);
        }

        public Map<String, BiPredicate<EvalContext, String>> conditionEvaluators() {
            return conditionEvaluators;
        }

        public ConditionExpr compileCondition(@Nullable String expression) {
            return ConditionExpr.compile(expression, conditionEvaluators);
        }

        public Action compile(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return NOOP;
            }
            String trimmed = raw.trim();
            if (trimmed.regionMatches(true, 0, "[IF ", 0, 4)) {
                int close = trimmed.indexOf(']');
                if (close > 4 && close + 1 < trimmed.length()) {
                    String condText = trimmed.substring(4, close).trim();
                    String innerRaw = trimmed.substring(close + 1).trim();
                    ConditionExpr cond = compileCondition(condText);
                    Action inner = compile(innerRaw);
                    return ctx -> cond.test(ctx) ? inner.execute(ctx) : ActionResult.CONTINUE;
                }
            }

            if (trimmed.startsWith("[")) {
                int close = trimmed.indexOf(']');
                if (close > 1) {
                    String tag = trimmed.substring(1, close).trim().toLowerCase(Locale.ROOT);
                    String payload = trimmed.substring(close + 1).trim();
                    return compileTyped(tag, payload);
                }
            }

            int colon = trimmed.indexOf(':');
            if (colon > 0) {
                String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String payload = trimmed.substring(colon + 1).trim();
                return compileTyped(prefix, payload);
            }

            Function<String, Action> bareCustom = prefixes.get(trimmed.toLowerCase(Locale.ROOT));
            if (bareCustom != null) {
                Action compiled = bareCustom.apply("");
                return compiled != null ? compiled : NOOP;
            }
            return compileTyped("command", trimmed);
        }

        public List<Action> compileAll(@Nullable List<String> lines) {
            if (lines == null || lines.isEmpty()) {
                return List.of();
            }
            return lines.stream().map(this::compile).toList();
        }

        private Action compileTyped(String prefix, String payload) {
            String norm = switch (prefix) {
                case "message", "msg", "tell" -> "tell";
                case "player", "cmd", "command" -> "command";
                case "console" -> "console";
                case "sound" -> "sound";
                case "actionbar" -> "actionbar";
                case "title" -> "title";
                case "bossbar" -> "bossbar";
                case "delay", "wait" -> "delay";
                default -> prefix;
            };
            Function<String, Action> custom = prefixes.get(norm);
            if (custom != null) {
                Action compiled = custom.apply(payload);
                return compiled != null ? compiled : NOOP;
            }
            return switch (norm) {
                case "sound" -> {
                    SoundSpec spec = SoundSpec.parse(payload);
                    yield ctx -> {
                        if (ctx.player() != null && !spec.isSilent()) {
                            spec.play(ctx.player());
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "tell" -> {
                    boolean potentialKey = !payload.contains("<") && !payload.contains(" ") && !payload.contains("{");
                    CompiledMessage compiled = CompiledMessage.compile(payload);
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p == null) return ActionResult.CONTINUE;
                        TagResolver res = ctx.tagResolver();
                        if (potentialKey) {
                            Component localized = ctx.resolveLangKey(payload, res);
                            if (localized != null && !localized.equals(Component.empty())) {
                                p.sendMessage(localized);
                                return ActionResult.CONTINUE;
                            }
                        }
                        Component rendered = compiled.renderWithPrefix(ctx.locale(), null, null, p, p, res);
                        if (!rendered.equals(Component.empty())) {
                            p.sendMessage(rendered);
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "actionbar" -> {
                    CompiledMessage compiled = CompiledMessage.compile(payload);
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p != null) {
                            p.sendActionBar(compiled.renderWithPrefix(ctx.locale(), null, null, p, p, ctx.tagResolver()));
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "title" -> {
                    String[] parts = payload.split("\\|", -1);
                    CompiledMessage mainTpl = CompiledMessage.compile(parts[0]);
                    CompiledMessage subTpl = parts.length >= 2 ? CompiledMessage.compile(parts[1]) : CompiledMessage.EMPTY;
                    long fadeIn = parts.length >= 3 ? parseLong(parts[2], RichMessageSpec.DEFAULT_FADE_IN_MS) : RichMessageSpec.DEFAULT_FADE_IN_MS;
                    long stay = parts.length >= 4 ? parseLong(parts[3], RichMessageSpec.DEFAULT_STAY_MS) : RichMessageSpec.DEFAULT_STAY_MS;
                    long fadeOut = parts.length >= 5 ? parseLong(parts[4], RichMessageSpec.DEFAULT_FADE_OUT_MS) : RichMessageSpec.DEFAULT_FADE_OUT_MS;
                    Title.Times times = Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut));
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p != null) {
                            TagResolver res = ctx.tagResolver();
                            Component main = mainTpl.renderWithPrefix(ctx.locale(), null, null, p, p, res);
                            Component sub = subTpl.renderWithPrefix(ctx.locale(), null, null, p, p, res);
                            p.showTitle(Title.title(main, sub, times));
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "bossbar" -> {
                    String[] parts = payload.split("\\|", -1);
                    String text = parts[0];
                    BossBar.Color color = parts.length >= 2
                            ? RichMessageSpec.parseBossBarColor(parts[1], BossBar.Color.PURPLE) : BossBar.Color.PURPLE;
                    BossBar.Overlay overlay = parts.length >= 3
                            ? RichMessageSpec.parseBossBarOverlay(parts[2], BossBar.Overlay.PROGRESS) : BossBar.Overlay.PROGRESS;
                    long durationMs = parts.length >= 4
                            ? parseLong(parts[3], RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS) : RichMessageSpec.DEFAULT_BOSSBAR_DURATION_MS;
                    RichMessageSpec precompiled = new RichMessageSpec(
                            null, null, null, null, 0L, 0L, 0L, null, text, color, overlay, 1.0f, durationMs);
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p != null) {
                            precompiled.deliver(p, ctx.locale(), null, ctx.tagResolver(), ctx.plugin(),
                                    AetherText.externalPlaceholderBackend(), p, p);
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "delay" -> {
                    long ticks = Math.max(1L, parseLong(payload, 20L));
                    yield ctx -> ActionResult.delay(ticks);
                }
                case "command" -> ctx -> {
                    Player p = ctx.player();
                    if (p == null || Bukkit.getServer() == null) return ActionResult.CONTINUE;
                    String cmd = stripLeadingSlash(ctx.expand(payload));
                    if (!cmd.isEmpty()) {
                        p.performCommand(cmd);
                    }
                    return ActionResult.CONTINUE;
                };
                case "console" -> ctx -> {
                    if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
                    String cmd = stripLeadingSlash(ctx.expand(payload));
                    if (cmd.isEmpty()) return ActionResult.CONTINUE;
                    Plugin plugin = ctx.plugin();
                    if (plugin != null && plugin.isEnabled()) {
                        Bukkit.getGlobalRegionScheduler().execute(plugin, () ->
                                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
                    } else {
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
                    }
                    return ActionResult.CONTINUE;
                };
                default -> NOOP;
            };
        }

        private static long parseLong(String s, long fallback) {
            try {
                return Long.parseLong(s.trim());
            } catch (NumberFormatException ex) {
                return fallback;
            }
        }

        private static String stripLeadingSlash(String s) {
            String trimmed = s.trim();
            return trimmed.startsWith("/") ? trimmed.substring(1).trim() : trimmed;
        }
    }
}
