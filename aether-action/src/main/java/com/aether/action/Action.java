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
import org.bukkit.Particle;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiConsumer;
import java.util.function.BiPredicate;
import java.util.function.Function;

/**
 * Unified startup-compiled action interface using clean {@code prefix: payload} syntax
 * (zero bracket/inline modifiers; conditional branching is handled structurally via {@link ReactionSpec}
 * and {@link ReactionPlan}).
 *
 * <p>Supports hierarchical scoped {@link Registry} instances ({@link Registry#core()} +
 * {@link Registry#child()}) so plugin-specific action prefixes stay strictly isolated.</p>
 */
@FunctionalInterface
public interface Action {

    Action NOOP = ctx -> ActionResult.CONTINUE;
    Action STOP = ctx -> ActionResult.STOP;

    ActionResult execute(EvalContext ctx);

    static void executeAll(@Nullable List<Action> actions, EvalContext ctx) {
        executeAllResult(actions, ctx);
    }

    static ActionResult executeAllResult(@Nullable List<Action> actions, EvalContext ctx) {
        if (actions == null || actions.isEmpty()) {
            return ActionResult.CONTINUE;
        }
        return executeSequence(actions, 0, ctx);
    }

    static ActionResult executeSequence(List<Action> actions, int startIndex, EvalContext ctx) {
        for (int i = startIndex; i < actions.size(); i++) {
            if (ReactionCancellation.isCancelled(ctx)) return ActionResult.STOP;
            Action action = actions.get(i);
            if (action == null) continue;
            ActionResult res = action.execute(ctx);
            if (res instanceof ActionResult.Stop || res instanceof ActionResult.Fail) {
                return res;
            }
            if (res instanceof ActionResult.Delay delay) {
                int nextIdx = i + 1;
                if (nextIdx >= actions.size()) {
                    return res;
                }
                scheduleResume(ctx, delay.ticks(), () -> executeSequence(actions, nextIdx, ctx));
                return res;
            }
        }
        return ActionResult.CONTINUE;
    }

    static void scheduleResume(EvalContext ctx, long ticks, Runnable resume) {
        Plugin plugin = ctx.plugin();
        ReactionCancellation token = ctx.attachment(ReactionCancellation.KEY);
        if (plugin == null || !plugin.isEnabled() || Bukkit.getServer() == null
                || (token != null && token.isCancelled())) {
            return;
        }
        long delay = Math.max(1L, ticks);
        Player player = ctx.player();
        io.papermc.paper.threadedregions.scheduler.ScheduledTask task;
        if (player != null) {
            task = player.getScheduler().runDelayed(plugin, scheduled -> {
                if (token != null) token.untrack(scheduled);
                if (player.isOnline() && (token == null || !token.isCancelled())) resume.run();
            }, null, delay);
        } else {
            task = Bukkit.getGlobalRegionScheduler().runDelayed(plugin, scheduled -> {
                if (token != null) token.untrack(scheduled);
                if (token == null || !token.isCancelled()) resume.run();
            }, delay);
        }
        if (token != null) {
            token.track(task);
        }
    }

    static Action compile(@Nullable String raw) {
        return Registry.core().compile(raw);
    }

    final class Registry {
        private static final Registry CORE = new Registry(null, true);

        private final @Nullable Registry parent;
        private final boolean immutable;
        private final Map<String, Function<String, Action>> prefixes = new ConcurrentHashMap<>();
        private final Map<String, BiPredicate<EvalContext, String>> conditionEvaluators = new ConcurrentHashMap<>();
        private volatile @Nullable TargetResolver targetResolver;

        /** Returns the immutable core registry containing only universal built-in primitives. */
        public static Registry core() {
            return CORE;
        }

        /** Creates a standalone mutable registry inheriting only built-in core primitives. */
        public Registry() {
            this(CORE, false);
        }

        private Registry(@Nullable Registry parent, boolean immutable) {
            this.parent = parent;
            this.immutable = immutable;
        }

        /** Creates an isolated child registry that inherits prefixes/conditions from this registry. */
        public Registry child() {
            return new Registry(this, false);
        }

        public AutoCloseable registerPrefix(String prefix, BiConsumer<EvalContext, String> handler) {
            Objects.requireNonNull(prefix, "prefix");
            Objects.requireNonNull(handler, "handler");
            return registerPrefixCompiler(prefix, payload -> {
                if (!hasDynamicToken(payload)) {
                    return ctx -> {
                        handler.accept(ctx, payload);
                        return ActionResult.CONTINUE;
                    };
                }
                return ctx -> {
                    handler.accept(ctx, ctx.expand(payload));
                    return ActionResult.CONTINUE;
                };
            });
        }

        public AutoCloseable registerPrefixCompiler(String prefix, Function<String, Action> compiler) {
            if (immutable) {
                throw new UnsupportedOperationException("Cannot mutate Action.Registry.core(); use core().child() for scoped bindings");
            }
            String key = prefix.trim().toLowerCase(Locale.ROOT);
            Objects.requireNonNull(compiler, "compiler");
            prefixes.put(key, compiler);
            return () -> prefixes.remove(key, compiler);
        }

        public AutoCloseable registerCondition(String prefix, BiPredicate<EvalContext, String> evaluator) {
            if (immutable) {
                throw new UnsupportedOperationException("Cannot mutate Action.Registry.core(); use core().child() for scoped bindings");
            }
            String key = prefix.trim().toLowerCase(Locale.ROOT);
            Objects.requireNonNull(evaluator, "evaluator");
            conditionEvaluators.put(key, evaluator);
            return () -> conditionEvaluators.remove(key, evaluator);
        }

        public Map<String, BiPredicate<EvalContext, String>> conditionEvaluators() {
            if (parent == null) {
                return conditionEvaluators;
            }
            Map<String, BiPredicate<EvalContext, String>> merged = new LinkedHashMap<>(parent.conditionEvaluators());
            merged.putAll(conditionEvaluators);
            return merged;
        }

        public ConditionExpr compileCondition(@Nullable Object expression) {
            return ConditionExpr.compileObject(expression, conditionEvaluators());
        }

        public ReactionPlan compilePlan(@Nullable List<ReactionSpec> specs) {
            return ReactionPlan.compile(specs, this);
        }

        public void targetResolver(TargetResolver resolver) {
            if (immutable) throw new UnsupportedOperationException("Cannot mutate the core action registry");
            targetResolver = Objects.requireNonNull(resolver);
        }

        ActionResult dispatch(String selector, EvalContext source, java.util.function.Consumer<EvalContext> continuation) {
            var resolver = targetResolver;
            if (resolver == null) return parent == null ? TargetResolver.execute(selector, source, continuation)
                    : parent.dispatch(selector, source, continuation);
            return resolver.dispatchResult(selector, source, continuation);
        }

        public Action compile(@Nullable String raw) {
            if (raw == null || raw.isBlank()) {
                return NOOP;
            }
            String trimmed = raw.trim();
            String lower = trimmed.toLowerCase(Locale.ROOT);
            if ("return".equals(lower) || "break".equals(lower)) {
                return STOP;
            }

            int colon = trimmed.indexOf(':');
            if (colon > 0) {
                String prefix = trimmed.substring(0, colon).trim().toLowerCase(Locale.ROOT);
                String payload = trimmed.substring(colon + 1).trim();
                return compileTyped(prefix, payload);
            }

            Function<String, Action> bareCustom = findPrefixCompiler(lower);
            if (bareCustom != null) {
                Action compiled = bareCustom.apply("");
                return compiled != null ? compiled : NOOP;
            }
            if ("close".equals(lower) || "close-inv".equals(lower)) {
                return compileTyped("close", "");
            }
            return compileTyped("command", trimmed);
        }

        public List<Action> compileAll(@Nullable List<String> lines) {
            if (lines == null || lines.isEmpty()) {
                return List.of();
            }
            return lines.stream().map(this::compile).toList();
        }

        private @Nullable Function<String, Action> findPrefixCompiler(String key) {
            for (Registry cur = this; cur != null; cur = cur.parent) {
                Function<String, Action> found = cur.prefixes.get(key);
                if (found != null) return found;
            }
            return null;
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
                case "close", "close-inv" -> "close";
                case "broadcast", "bc" -> "broadcast";
                case "give-exp", "give_exp", "exp" -> "give-exp";
                case "particle" -> "particle";
                case "return", "break" -> "return";
                default -> prefix;
            };
            Function<String, Action> custom = findPrefixCompiler(norm);
            if (custom != null) {
                Action compiled = custom.apply(payload);
                return compiled != null ? compiled : NOOP;
            }
            return switch (norm) {
                case "return" -> STOP;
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
                    ActionResult delayResult = ActionResult.delay(ticks);
                    yield ctx -> delayResult;
                }
                case "close" -> ctx -> {
                    Player p = ctx.player();
                    if (p != null) p.closeInventory();
                    return ActionResult.CONTINUE;
                };
                case "broadcast" -> {
                    CompiledMessage compiled = CompiledMessage.compile(payload);
                    yield ctx -> {
                        if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
                        Player p = ctx.player();
                        Component msg = compiled.renderWithPrefix(ctx.locale(), null, null, p, p, ctx.tagResolver());
                        if (!msg.equals(Component.empty())) {
                            for (Player online : Bukkit.getOnlinePlayers()) {
                                online.sendMessage(msg);
                            }
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "give-exp" -> {
                    if (!hasDynamicToken(payload)) {
                        int exp = (int) parseLong(payload, 0L);
                        yield exp == 0 ? NOOP : ctx -> {
                            Player p = ctx.player();
                            if (p != null) p.giveExp(exp);
                            return ActionResult.CONTINUE;
                        };
                    }
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p != null) {
                            int exp = (int) parseLong(ctx.expand(payload), 0L);
                            if (exp != 0) p.giveExp(exp);
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "particle" -> {
                    if (!hasDynamicToken(payload)) {
                        String[] parts = payload.split("[: ,]+");
                        Particle resolved = null;
                        int count = 8;
                        if (parts.length > 0) {
                            try {
                                resolved = Particle.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
                                count = parts.length >= 2 ? (int) Math.max(1, parseLong(parts[1], 8)) : 8;
                            } catch (IllegalArgumentException ignored) {}
                        }
                        if (resolved == null) yield NOOP;
                        Particle finalParticle = resolved;
                        int finalCount = count;
                        yield ctx -> {
                            Player p = ctx.player();
                            if (p != null) {
                                p.getWorld().spawnParticle(finalParticle, p.getLocation().add(0, 1.0, 0), finalCount, 0.35, 0.35, 0.35, 0.02);
                            }
                            return ActionResult.CONTINUE;
                        };
                    }
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p == null) return ActionResult.CONTINUE;
                        String[] parts = ctx.expand(payload).split("[: ,]+");
                        if (parts.length > 0) {
                            try {
                                Particle particle = Particle.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
                                int count = parts.length >= 2 ? (int) Math.max(1, parseLong(parts[1], 8)) : 8;
                                p.getWorld().spawnParticle(particle, p.getLocation().add(0, 1.0, 0), count, 0.35, 0.35, 0.35, 0.02);
                            } catch (IllegalArgumentException ignored) {}
                        }
                        return ActionResult.CONTINUE;
                    };
                }
                case "command" -> {
                    if (!hasDynamicToken(payload)) {
                        String cmd = stripLeadingSlash(payload);
                        yield cmd.isEmpty() ? NOOP : ctx -> {
                            Player p = ctx.player();
                            if (p != null && Bukkit.getServer() != null) p.performCommand(cmd);
                            return ActionResult.CONTINUE;
                        };
                    }
                    yield ctx -> {
                        Player p = ctx.player();
                        if (p == null || Bukkit.getServer() == null) return ActionResult.CONTINUE;
                        String cmd = stripLeadingSlash(ctx.expand(payload));
                        if (!cmd.isEmpty()) p.performCommand(cmd);
                        return ActionResult.CONTINUE;
                    };
                }
                case "console" -> {
                    if (!hasDynamicToken(payload)) {
                        String cmd = stripLeadingSlash(payload);
                        yield cmd.isEmpty() ? NOOP : ctx -> dispatchConsole(ctx, cmd);
                    }
                    yield ctx -> {
                        if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
                        String cmd = stripLeadingSlash(ctx.expand(payload));
                        return cmd.isEmpty() ? ActionResult.CONTINUE : dispatchConsole(ctx, cmd);
                    };
                }
                default -> NOOP;
            };
        }

        private static ActionResult dispatchConsole(EvalContext ctx, String cmd) {
            if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
            Plugin plugin = ctx.plugin();
            if (plugin == null || !plugin.isEnabled()) {
                plugin = Bukkit.getPluginManager().getPlugin("AetherLib");
            }
            if (plugin != null && plugin.isEnabled()) {
                Bukkit.getGlobalRegionScheduler().execute(plugin, () ->
                        Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd));
            } else if (Bukkit.isGlobalTickThread()) {
                Bukkit.dispatchCommand(Bukkit.getConsoleSender(), cmd);
            }
            return ActionResult.CONTINUE;
        }

        private static boolean hasDynamicToken(String s) {
            return s != null && (s.indexOf('{') >= 0 || s.indexOf('%') >= 0);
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
