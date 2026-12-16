package com.aether.action;

import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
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
import org.bukkit.World;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.HashSet;

public final class CoreActionTypes {
    private static final List<ActionType> ACTIONS = buildActions();
    private static final List<ConditionType> CONDITIONS = buildConditions();
    private static final Map<String, ConditionType> CONDITION_MAP = buildConditionMap();

    private CoreActionTypes() {}

    public static void registerAll(ActionRegistry registry) {
        for (ActionType type : ACTIONS) {
            registry.registerIdempotent(type);
        }
        for (ConditionType type : CONDITIONS) {
            registry.registerIdempotent(type);
        }
    }

    public static Map<String, ConditionType> defaultConditions() {
        return CONDITION_MAP;
    }

    private static Map<String, ConditionType> buildConditionMap() {
        var map = new LinkedHashMap<String, ConditionType>(CONDITIONS.size());
        for (ConditionType type : CONDITIONS) {
            map.put(type.name(), type);
        }
        return Map.copyOf(map);
    }

    private static List<ActionType> buildActions() {
        return List.of(
                ActionType.feedback(ActionKeys.aether("tell"), CoreActionTypes::compileTell,
                        ParamSpec.miniMessage("message", true)),
                ActionType.feedback(ActionKeys.aether("broadcast"), CoreActionTypes::compileBroadcast,
                        ParamSpec.miniMessage("message", true)),
                ActionType.feedback(ActionKeys.aether("actionbar"), CoreActionTypes::compileActionbar,
                        ParamSpec.miniMessage("message", true)),
                ActionType.feedback(ActionKeys.aether("title"), CoreActionTypes::compileTitle,
                        ParamSpec.miniMessage("main", true),
                        ParamSpec.miniMessage("sub", false),
                        ParamSpec.integer("fadeIn", false, 500, 0.0, 60000.0),
                        ParamSpec.integer("stay", false, 3000, 0.0, 60000.0),
                        ParamSpec.integer("fadeOut", false, 500, 0.0, 60000.0)
                ).withSeparator("|"),
                ActionType.feedback(ActionKeys.aether("bossbar"), CoreActionTypes::compileBossbar,
                        ParamSpec.miniMessage("text", true),
                        ParamSpec.select("color", false,
                                List.of("PINK", "BLUE", "RED", "GREEN", "YELLOW", "PURPLE", "WHITE"), "PURPLE"),
                        ParamSpec.select("overlay", false,
                                List.of("PROGRESS", "NOTCHED_6", "NOTCHED_10", "NOTCHED_12", "NOTCHED_20"), "PROGRESS"),
                        ParamSpec.integer("duration", false, 4000, 100.0, 120000.0)
                ).withSeparator("|"),
                ActionType.feedback(ActionKeys.aether("sound"), CoreActionTypes::compileSound,
                        ParamSpec.of("sound", ParamType.SOUND, true),
                        ParamSpec.decimal("volume", false, 1.0, 0.0, 10.0),
                        ParamSpec.decimal("pitch", false, 1.0, 0.5, 2.0)),
                ActionType.feedback(ActionKeys.aether("particle"), CoreActionTypes::compileParticle,
                        ParamSpec.of("particle", ParamType.PARTICLE, true),
                        ParamSpec.integer("count", false, 8, 1.0, 200.0)),
                ActionType.reward(ActionKeys.aether("console"), payload -> compileCommand(payload, true),
                        ParamSpec.of("command", ParamType.COMMAND, true)),
                ActionType.flow(ActionKeys.aether("command"), payload -> compileCommand(payload, false),
                        ParamSpec.of("command", ParamType.COMMAND, true)),
                ActionType.flow(ActionKeys.aether("delay"), CoreActionTypes::compileDelay,
                        ParamSpec.integer("ticks", true, 20, 1.0, 72000.0)),
                ActionType.noArg(ActionKeys.aether("return"), ActionRole.FLOW, Action.STOP),
                ActionType.noArg(ActionKeys.aether("close"), ActionRole.UI, ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    if (host != null) return host.close();
                    Player p = ctx.player();
                    if (p != null) p.closeInventory();
                    return ActionResult.CONTINUE;
                }),
                ActionType.ui(ActionKeys.aether("open"), payload -> ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.open(payload) : ActionResult.CONTINUE;
                }, ParamSpec.string("target", true)),
                ActionType.noArg(ActionKeys.aether("back"), ActionRole.UI, ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.back() : ActionResult.CONTINUE;
                }),
                ActionType.ui(ActionKeys.aether("page"), payload -> ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.page(payload) : ActionResult.CONTINUE;
                }, ParamSpec.string("page", true)),
                ActionType.noArg(ActionKeys.aether("refresh"), ActionRole.UI, ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.refresh() : ActionResult.CONTINUE;
                }),
                ActionType.ui(ActionKeys.aether("call"), payload -> ctx -> {
                    UiActionHost host = ctx.attachment(UiActionHost.KEY);
                    return host != null ? host.call(payload) : ActionResult.CONTINUE;
                }, ParamSpec.string("handler", true))
        );
    }

    private static List<ConditionType> buildConditions() {
        return List.of(
                ConditionType.compiled(ActionKeys.aether("perm"), "player", raw -> {
                    String arg = raw == null ? "" : raw.trim();
                    if (arg.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
                    boolean dynamic = ActionType.hasDynamicToken(arg);
                    return dynamic
                            ? ctx -> ctx.player() != null && ctx.player().hasPermission(ctx.expand(arg))
                            : ctx -> ctx.player() != null && ctx.player().hasPermission(arg);
                }, ParamSpec.string("node", true)),
                ConditionType.compiled(ActionKeys.aether("world"), "world", CoreActionTypes::compileWorld,
                        ParamSpec.of("world", ParamType.WORLD, true)),
                ConditionType.compiled(ActionKeys.aether("chance"), "general", ConditionExpr::compileChance,
                        ParamSpec.string("probability", true)),
                ConditionType.compiled(ActionKeys.aether("context"), "general", raw -> {
                    String norm = raw == null ? "" : raw.trim().toLowerCase(Locale.ROOT);
                    return norm.isEmpty() ? ConditionExpr.ALWAYS_FALSE : ctx -> ctx.hasContextTag(norm);
                }, ParamSpec.string("tag", true))
        );
    }

    private static ConditionExpr compileWorld(String raw) {
        String arg = raw == null ? "" : raw.trim();
        if (arg.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        if (ActionType.hasDynamicToken(arg)) {
            return ctx -> {
                String world = resolveWorldName(ctx);
                if (world == null) return false;
                String expected = ctx.expand(arg).trim();
                return matchesWorldList(world, expected);
            };
        }
        Set<String> allowed = parseLowerSet(arg);
        if (allowed.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        if (allowed.size() == 1) {
            String single = allowed.iterator().next();
            return ctx -> {
                String world = resolveWorldName(ctx);
                return world != null && world.equalsIgnoreCase(single);
            };
        }
        return ctx -> {
            String world = resolveWorldName(ctx);
            return world != null && allowed.contains(world.toLowerCase(Locale.ROOT));
        };
    }

    private static String resolveWorldName(EvalContext ctx) {
        Object rawWorld = ctx.rawVariable("world");
        if (rawWorld instanceof World w) return w.getName();
        if (rawWorld instanceof String s && !s.isBlank()) return s;
        Player p = ctx.player();
        return p != null ? p.getWorld().getName() : null;
    }

    private static Set<String> parseLowerSet(String raw) {
        var set = new HashSet<String>();
        for (String token : raw.split("[,;]")) {
            String trimmed = token.trim().toLowerCase(Locale.ROOT);
            if (!trimmed.isEmpty()) set.add(trimmed);
        }
        return Set.copyOf(set);
    }

    private static boolean matchesWorldList(String actual, String expectedCsv) {
        for (String token : expectedCsv.split("[,;]")) {
            if (actual.equalsIgnoreCase(token.trim())) return true;
        }
        return false;
    }

    private static Action compileTell(String payload) {
        boolean potentialKey = !payload.contains("<") && !payload.contains(" ") && !payload.contains("{");
        CompiledMessage compiled = CompiledMessage.compile(payload);
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            Component custom = ctx.renderComponent(payload);
            if (custom != null) {
                if (!custom.equals(Component.empty())) p.sendMessage(custom);
                return ActionResult.CONTINUE;
            }
            TagResolver res = ctx.tagResolver();
            if (potentialKey) {
                Component localized = ctx.resolveLangKey(payload, res);
                if (localized != null && !localized.equals(Component.empty())) {
                    p.sendMessage(localized);
                    return ActionResult.CONTINUE;
                }
            }
            Component rendered = compiled.renderWithPrefix(ctx.locale(), null, null, p, p, res);
            if (!rendered.equals(Component.empty())) p.sendMessage(rendered);
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileBroadcast(String payload) {
        CompiledMessage compiled = CompiledMessage.compile(payload);
        return ctx -> {
            if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
            Player p = ctx.player();
            Component custom = ctx.renderComponent(payload);
            Component msg = custom != null
                    ? custom
                    : compiled.renderWithPrefix(ctx.locale(), null, null, p, p, ctx.tagResolver());
            if (!msg.equals(Component.empty())) {
                for (Player online : Bukkit.getOnlinePlayers()) {
                    online.sendMessage(msg);
                }
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileActionbar(String payload) {
        CompiledMessage compiled = CompiledMessage.compile(payload);
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            Component custom = ctx.renderComponent(payload);
            Component rendered = custom != null
                    ? custom
                    : compiled.renderWithPrefix(ctx.locale(), null, null, p, p, ctx.tagResolver());
            p.sendActionBar(rendered);
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileTitle(String payload) {
        String[] parts = payload.split("\\|", -1);
        String mainRaw = parts[0];
        String subRaw = parts.length >= 2 ? parts[1] : "";
        CompiledMessage mainTpl = CompiledMessage.compile(mainRaw);
        CompiledMessage subTpl = subRaw.isEmpty() ? CompiledMessage.EMPTY : CompiledMessage.compile(subRaw);
        long fadeIn = parts.length >= 3 ? parseLong(parts[2], RichMessageSpec.DEFAULT_FADE_IN_MS) : RichMessageSpec.DEFAULT_FADE_IN_MS;
        long stay = parts.length >= 4 ? parseLong(parts[3], RichMessageSpec.DEFAULT_STAY_MS) : RichMessageSpec.DEFAULT_STAY_MS;
        long fadeOut = parts.length >= 5 ? parseLong(parts[4], RichMessageSpec.DEFAULT_FADE_OUT_MS) : RichMessageSpec.DEFAULT_FADE_OUT_MS;
        Title.Times times = Title.Times.times(Duration.ofMillis(fadeIn), Duration.ofMillis(stay), Duration.ofMillis(fadeOut));
        return ctx -> {
            Player p = ctx.player();
            if (p == null) return ActionResult.CONTINUE;
            TagResolver res = ctx.tagResolver();
            Component customMain = mainRaw.isEmpty() ? Component.empty() : ctx.renderComponent(mainRaw);
            Component customSub = subRaw.isEmpty() ? Component.empty() : ctx.renderComponent(subRaw);
            Component main = customMain != null ? customMain : mainTpl.renderWithPrefix(ctx.locale(), null, null, p, p, res);
            Component sub = customSub != null ? customSub : subTpl.renderWithPrefix(ctx.locale(), null, null, p, p, res);
            p.showTitle(Title.title(main, sub, times));
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileBossbar(String payload) {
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
        return ctx -> {
            Player p = ctx.player();
            if (p != null) {
                precompiled.deliver(p, ctx.locale(), null, ctx.tagResolver(), ctx.plugin(),
                        AetherText.externalPlaceholderBackend(), p, p);
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileSound(String payload) {
        SoundSpec spec = SoundSpec.parse(payload);
        return ctx -> {
            if (ctx.playSound(payload)) return ActionResult.CONTINUE;
            if (ctx.player() != null && !spec.isSilent()) {
                spec.play(ctx.player());
            }
            return ActionResult.CONTINUE;
        };
    }

    private static Action compileParticle(String payload) {
        if (!ActionType.hasDynamicToken(payload)) {
            String[] parts = payload.split("[: ,]+");
            Particle resolved = null;
            int count = 8;
            if (parts.length > 0) {
                try {
                    resolved = Particle.valueOf(parts[0].trim().toUpperCase(Locale.ROOT));
                    count = parts.length >= 2 ? (int) Math.max(1, parseLong(parts[1], 8)) : 8;
                } catch (IllegalArgumentException ignored) {}
            }
            if (resolved == null) return Action.NOOP;
            Particle finalParticle = resolved;
            int finalCount = count;
            return ctx -> {
                Player p = ctx.player();
                if (p != null) {
                    p.getWorld().spawnParticle(finalParticle, p.getLocation().add(0, 1.0, 0), finalCount, 0.35, 0.35, 0.35, 0.02);
                }
                return ActionResult.CONTINUE;
            };
        }
        return ctx -> {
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

    private static Action compileDelay(String payload) {
        long ticks = Math.max(1L, parseLong(payload, 20L));
        ActionResult delayResult = ActionResult.delay(ticks);
        return _ -> delayResult;
    }

    private static Action compileCommand(String payload, boolean console) {
        if (!ActionType.hasDynamicToken(payload)) {
            String cmd = stripLeadingSlash(payload);
            if (cmd.isEmpty()) return Action.NOOP;
            return ctx -> {
                ActionResult intercepted = ctx.dispatchCommand(payload, console);
                if (intercepted != null) return intercepted;
                return executeDefaultCommand(ctx, cmd, console);
            };
        }
        return ctx -> {
            ActionResult intercepted = ctx.dispatchCommand(payload, console);
            if (intercepted != null) return intercepted;
            String cmd = stripLeadingSlash(ctx.expand(payload));
            return cmd.isEmpty() ? ActionResult.CONTINUE : executeDefaultCommand(ctx, cmd, console);
        };
    }

    private static ActionResult executeDefaultCommand(EvalContext ctx, String cmd, boolean console) {
        if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
        if (!console) {
            Player p = ctx.player();
            if (p != null) p.performCommand(cmd);
            return ActionResult.CONTINUE;
        }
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
