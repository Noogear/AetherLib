package com.aether.trigger.target;

import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.action.TargetResolver;
import com.aether.runtime.TypedKey;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.bus.EventMutation;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.World;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;

public final class TargetSelector implements TargetResolver {
    public static final TypedKey<LivingEntity> RECIPIENT = TypedKey.of("trigger.recipient", LivingEntity.class);

    private final @Nullable Plugin host;
    private final ScopeRegistry scopes;
    private final TriggerActionLibrary actions;
    private final @Nullable AetherScheduler scheduler;

    public TargetSelector(@Nullable Plugin host, ScopeRegistry scopes, TriggerActionLibrary actions) {
        this.host = host;
        this.scopes = Objects.requireNonNull(scopes, "scopes");
        this.actions = Objects.requireNonNull(actions, "actions");
        this.scheduler = host != null ? new AetherScheduler(host) : null;
    }

    @FunctionalInterface
    private interface SelectorHandler {
        ActionResult handle(TargetSelector self, String argument, EvalContext source, Consumer<EvalContext> action);
    }

    private static final Set<String> NO_ARG_SELECTORS = Set.of("self", "target", "team", "island", "all");
    private static final Set<String> REQUIRED_ARG_SELECTORS = Set.of("player", "world");
    private static final Map<String, SelectorHandler> HANDLERS = Map.of(
            "self", TargetSelector::handleSelf,
            "target", TargetSelector::handleTarget,
            "player", TargetSelector::handlePlayer,
            "team", (s, arg, src, act) -> s.handleScope(ScopeType.TEAM, arg, src, act),
            "island", (s, arg, src, act) -> s.handleScope(ScopeType.ISLAND, arg, src, act),
            "world", TargetSelector::handleWorld,
            "range", TargetSelector::handleRange,
            "all", TargetSelector::handleAll
    );

    /** Validates a static selector string (containing no runtime {@code {}}/{@code %%} placeholders). */
    public static void validateStatic(String selector) {
        if (selector == null || selector.isBlank()) {
            throw new IllegalArgumentException("Expected target selector");
        }
        String trimmed = selector.trim();
        if (trimmed.indexOf('{') >= 0 || trimmed.indexOf('%') >= 0) return;
        int separator = trimmed.indexOf(':');
        String id = (separator < 0 ? trimmed : trimmed.substring(0, separator)).trim().toLowerCase(Locale.ROOT);
        String arg = separator < 0 ? "" : trimmed.substring(separator + 1).trim();
        if (NO_ARG_SELECTORS.contains(id)) {
            if (!arg.isEmpty()) throw new IllegalArgumentException("Selector does not accept an argument: " + selector);
        } else if (REQUIRED_ARG_SELECTORS.contains(id)) {
            if (arg.isEmpty()) throw new IllegalArgumentException("Selector requires an argument: " + selector);
        } else if ("range".equals(id)) {
            if (parseRange(arg) == null) throw new IllegalArgumentException("Invalid range selector: " + selector);
        } else {
            throw new IllegalArgumentException("Unknown target selector: " + selector);
        }
    }

    @Override
    public void dispatch(String selector, EvalContext source, Consumer<EvalContext> action) {
        dispatchResult(selector, source, action);
    }

    @Override
    public ActionResult dispatchResult(String selector, EvalContext source, Consumer<EvalContext> action) {
        if (selector == null || selector.isBlank()) {
            return ActionResult.fail("INVALID_TARGET", null);
        }
        String resolved = (selector.indexOf('{') >= 0 || selector.indexOf('%') >= 0)
                ? source.expand(selector).trim() : selector.trim();
        int separator = resolved.indexOf(':');
        String id = (separator < 0 ? resolved : resolved.substring(0, separator)).trim().toLowerCase(Locale.ROOT);
        String argument = separator < 0 ? "" : resolved.substring(separator + 1).trim();
        SelectorHandler handler = HANDLERS.get(id);
        return handler == null
                ? ActionResult.fail("INVALID_TARGET", null)
                : handler.handle(this, argument, source, action);
    }

    private ActionResult handleSelf(String argument, EvalContext source, Consumer<EvalContext> action) {
        if (!argument.isEmpty()) return ActionResult.fail("INVALID_TARGET", null);
        action.accept(source);
        return ActionResult.CONTINUE;
    }

    private ActionResult handleTarget(String argument, EvalContext source, Consumer<EvalContext> action) {
        if (!argument.isEmpty()) return ActionResult.fail("INVALID_TARGET", null);
        var target = source.attachment(TriggerSignal.TARGET);
        if (target != null) route(target, snapshot(source), action, _ -> true);
        return ActionResult.CONTINUE;
    }

    private ActionResult handlePlayer(String argument, EvalContext source, Consumer<EvalContext> action) {
        if (argument.isEmpty()) return ActionResult.fail("INVALID_TARGET", null);
        if (Bukkit.getServer() == null) return ActionResult.CONTINUE;
        var target = Bukkit.getPlayerExact(argument);
        if (target != null) route(target, snapshot(source), action, _ -> true);
        return ActionResult.CONTINUE;
    }

    private ActionResult handleScope(ScopeType scopeType, String argument, EvalContext source, Consumer<EvalContext> action) {
        if (!argument.isEmpty()) return ActionResult.fail("INVALID_TARGET", null);
        Player actor = source.player();
        if (actor == null || Bukkit.getServer() == null) return ActionResult.CONTINUE;
        Object scopeKey = scopes.resolveScopeKey(scopeType, actor.getUniqueId());
        if (scopeKey == null) return ActionResult.CONTINUE;
        var snap = snapshot(source);
        for (UUID member : scopes.onlineMembers(scopeType, scopeKey)) {
            Player target = Bukkit.getPlayer(member);
            if (target != null) route(target, snap, action, _ -> true);
        }
        return ActionResult.CONTINUE;
    }

    private ActionResult handleWorld(String argument, EvalContext source, Consumer<EvalContext> action) {
        if (argument.isEmpty()) return ActionResult.fail("INVALID_TARGET", null);
        audience(source, action, target -> target.getWorld().getName().equalsIgnoreCase(argument));
        return ActionResult.CONTINUE;
    }

    private ActionResult handleRange(String argument, EvalContext source, Consumer<EvalContext> action) {
        RangeSpec range = parseRange(argument);
        if (range == null) return ActionResult.fail("INVALID_TARGET", null);
        Player actor = source.player();
        if (actor == null || Bukkit.getServer() == null || !Bukkit.isOwnedByCurrentRegion(actor)) {
            return ActionResult.CONTINUE;
        }
        World originWorld = actor.getWorld();
        double ox = actor.getX(), oy = actor.getY(), oz = actor.getZ();
        UUID selfId = actor.getUniqueId();
        double squared = range.radius * range.radius;
        boolean includeSelf = range.includeSelf;
        audience(source, action, target -> {
            if (!includeSelf && target.getUniqueId().equals(selfId)) return false;
            if (!target.getWorld().equals(originWorld)) return false;
            double dx = target.getX() - ox, dy = target.getY() - oy, dz = target.getZ() - oz;
            return dx * dx + dy * dy + dz * dz <= squared;
        });
        return ActionResult.CONTINUE;
    }

    private ActionResult handleAll(String argument, EvalContext source, Consumer<EvalContext> action) {
        if (!argument.isEmpty()) return ActionResult.fail("INVALID_TARGET", null);
        audience(source, action, _ -> true);
        return ActionResult.CONTINUE;
    }

    private record RangeSpec(double radius, boolean includeSelf) {}

    private static @Nullable RangeSpec parseRange(String argument) {
        if (argument.isEmpty()) return null;
        int comma = argument.indexOf(',');
        String radiusPart = comma < 0 ? argument : argument.substring(0, comma).trim();
        boolean includeSelf = true;
        if (comma >= 0) {
            String flagPart = argument.substring(comma + 1).trim();
            if ("true".equalsIgnoreCase(flagPart)) includeSelf = true;
            else if ("false".equalsIgnoreCase(flagPart)) includeSelf = false;
            else return null;
        }
        try {
            double radius = Double.parseDouble(radiusPart);
            if (!Double.isFinite(radius) || radius <= 0.0 || !Double.isFinite(radius * radius)) return null;
            return new RangeSpec(radius, includeSelf);
        } catch (NumberFormatException invalid) {
            return null;
        }
    }

    private void audience(EvalContext source, Consumer<EvalContext> action, Predicate<LivingEntity> filter) {
        if (scheduler == null || Bukkit.getServer() == null) return;
        SnapshotContext context = snapshot(source);
        scheduler.runGlobal(() -> {
            for (Player target : Bukkit.getOnlinePlayers()) {
                route(target, context, action, filter);
            }
        });
    }

    SnapshotContext snapshot(EvalContext source) {
        if (source instanceof SnapshotContext existing) return existing;
        Map<String, String> vars = Map.copyOf(source.variables());
        Map<String, Object> rawVars = new HashMap<>(vars.size());
        Map<String, Double> numVars = new HashMap<>();
        Map<String, Boolean> boolVars = new HashMap<>();
        for (String key : vars.keySet()) {
            Object raw = source.rawVariable(key);
            if (raw != null) rawVars.put(key, raw);
            double num = source.numericVariable(key);
            if (!Double.isNaN(num)) numVars.put(key, num);
            Boolean bool = source.boolVariable(key);
            if (bool != null) boolVars.put(key, bool);
        }
        Set<String> tags = switch (source) {
            case TriggerSignal signal -> Set.copyOf(signal.contextTags());
            case EvalContext.Simple simple -> Set.copyOf(simple.contextTags());
            default -> Set.of();
        };
        Map<TypedKey<?>, Object> safeAttachments = copyAttachments(source.attachments());
        Plugin effectivePlugin = source.plugin() != null ? source.plugin() : host;
        return new SnapshotContext(
                effectivePlugin,
                source.player(),
                vars,
                Map.copyOf(rawVars),
                Map.copyOf(numVars),
                Map.copyOf(boolVars),
                tags,
                source.locale(),
                safeAttachments,
                source.tagResolver(),
                source::resolveLangKey
        );
    }

    private static Map<TypedKey<?>, Object> copyAttachments(Map<TypedKey<?>, Object> source) {
        if (source.isEmpty()) return Map.of();
        var copy = new HashMap<TypedKey<?>, Object>(source.size());
        for (var entry : source.entrySet()) {
            TypedKey<?> key = entry.getKey();
            if (key == EventMutation.KEY) continue;
            Object value = entry.getValue();
            if (key == TriggerSignal.ITEM && value instanceof ItemStack stack) {
                copy.put(key, stack.clone());
            } else if (value != null) {
                copy.put(key, value);
            }
        }
        return Map.copyOf(copy);
    }

    private void route(LivingEntity target, SnapshotContext context, Consumer<EvalContext> action, Predicate<LivingEntity> filter) {
        if (scheduler == null || Bukkit.getServer() == null) return;
        SnapshotContext recipient = context.forRecipient(target);
        scheduler.runForEntity(target, () -> {
            if (!filter.test(target)) return;
            action.accept(actions.enrich(recipient));
        }, null);
    }

    record SnapshotContext(
            @Nullable Plugin plugin,
            @Nullable Player player,
            Map<String, String> variables,
            Map<String, Object> rawVariables,
            Map<String, Double> numericVariables,
            Map<String, Boolean> boolVariables,
            Set<String> contextTags,
            Locale explicitLocale,
            Map<TypedKey<?>, Object> attachments,
            TagResolver tagResolver,
            BiFunction<String, TagResolver[], @Nullable Component> langResolver
    ) implements EvalContext {
        SnapshotContext forRecipient(LivingEntity target) {
            var copy = new HashMap<TypedKey<?>, Object>(attachments.size() + 1);
            for (var entry : attachments.entrySet()) {
                if (entry.getKey() == TriggerSignal.ITEM && entry.getValue() instanceof ItemStack stack) {
                    copy.put(TriggerSignal.ITEM, stack.clone());
                } else {
                    copy.put(entry.getKey(), entry.getValue());
                }
            }
            copy.put(RECIPIENT, target);
            return new SnapshotContext(
                    plugin,
                    target instanceof Player p ? p : null,
                    variables,
                    rawVariables,
                    numericVariables,
                    boolVariables,
                    contextTags,
                    explicitLocale,
                    Map.copyOf(copy),
                    tagResolver,
                    langResolver
            );
        }

        @Override public Locale locale() { return explicitLocale; }
        @Override public @Nullable String variable(String key) { return variables.get(key); }
        @Override public @Nullable Object rawVariable(String key) { return rawVariables.getOrDefault(key, variables.get(key)); }
        @Override public double numericVariable(String key) { return numericVariables.getOrDefault(key, Double.NaN); }
        @Override public @Nullable Boolean boolVariable(String key) { return boolVariables.get(key); }

        @Override
        public boolean hasContextTag(String tag) {
            return tag != null && contextTags.contains(tag.trim().toLowerCase(Locale.ROOT));
        }

        @Override
        public <T> @Nullable T attachment(TypedKey<T> key) {
            Object raw = attachments.get(key);
            return raw != null && key.type().isInstance(raw) ? key.type().cast(raw) : null;
        }

        @Override
        public @Nullable Component resolveLangKey(String key, TagResolver... resolvers) {
            return langResolver.apply(key, resolvers);
        }
    }
}
