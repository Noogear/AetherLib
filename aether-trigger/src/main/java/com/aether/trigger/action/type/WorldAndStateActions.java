package com.aether.trigger.action.type;

import com.aether.action.Action;
import com.aether.action.ActionKeys;
import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.ActionType;
import com.aether.action.EvalContext;
import com.aether.action.meta.ActionRole;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.runtime.hub.AetherServices;
import com.aether.runtime.sandbox.BlockHighlightBridge;
import com.aether.runtime.sandbox.TempBlockBridge;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.action.TriggerActionCaches;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.action.TriggerFireworkSpec;
import com.aether.trigger.builtin.ExternalSignalChannel;
import com.aether.trigger.bus.EventMutation;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.state.ScopedStateStore;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.Supplier;

import static com.aether.trigger.action.TriggerActionCaches.parseStrictBoolean;
import static com.aether.trigger.action.TriggerActionCaches.stateKind;
import static com.aether.trigger.action.TriggerActionCaches.ttlMillis;
import static com.aether.trigger.action.type.PlayerAndRewardActions.failure;
import static com.aether.trigger.action.type.PlayerAndRewardActions.recipient;

/**
 * Registers world, sandbox, potion effect, teleport, firework, event-flow, and scoped-state
 * trigger actions into {@link ActionRegistry}.
 */
public final class WorldAndStateActions {

    private record HighlightBlockArgs(int x, int y, int z, long ticks) {
        static HighlightBlockArgs parse(String text) {
            String[] parts = text.trim().split("\\s+");
            if (parts.length != 4) throw new IllegalArgumentException("Expected <x> <y> <z> <duration>");
            long ticks = Long.parseLong(parts[3]);
            if (ticks <= 0L) throw new IllegalArgumentException("Duration must be positive");
            return new HighlightBlockArgs(Integer.parseInt(parts[0]), Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]), ticks);
        }
    }

    private record TempBlockArgs(Material material, int x, int y, int z, long ticks) {
        static TempBlockArgs parse(String text) {
            String[] parts = text.trim().split("\\s+");
            if (parts.length != 5) throw new IllegalArgumentException("Expected <material> <x> <y> <z> <duration>");
            Material material = Material.matchMaterial(parts[0]);
            if (material == null || (Bukkit.getServer() != null && !material.isBlock())) {
                throw new IllegalArgumentException("Invalid block material: " + parts[0]);
            }
            long ticks = Long.parseLong(parts[4]);
            if (ticks <= 0L) throw new IllegalArgumentException("Duration must be positive");
            return new TempBlockArgs(material, Integer.parseInt(parts[1]), Integer.parseInt(parts[2]),
                    Integer.parseInt(parts[3]), ticks);
        }
    }

    private final ActionRegistry registry;
    private final @Nullable Plugin host;
    private final @Nullable AetherScheduler scheduler;
    private final @Nullable TriggerBus bus;
    private final ScopeRegistry scopes;
    private final Supplier<@Nullable ScopedStateStore> state;
    private final TriggerActionCaches caches;

    public WorldAndStateActions(
            ActionRegistry registry,
            @Nullable Plugin host,
            @Nullable AetherScheduler scheduler,
            @Nullable TriggerBus bus,
            ScopeRegistry scopes,
            Supplier<@Nullable ScopedStateStore> state,
            TriggerActionCaches caches
    ) {
        this.registry = registry;
        this.host = host;
        this.scheduler = scheduler;
        this.bus = bus;
        this.scopes = scopes;
        this.state = state;
        this.caches = caches;
    }

    public void registerAll() {
        registerParsed("highlight_block", ActionRole.FEEDBACK, HighlightBlockArgs::parse, (args, ctx) -> {
            Player player = ctx.player();
            if (player == null) return failure("PLAYER_REQUIRED");
            var bridge = host == null ? null : AetherServices.find(host, BlockHighlightBridge.class);
            if (bridge == null) return failure("BLOCK_HIGHLIGHT_UNAVAILABLE");
            bridge.highlightBlock(player, args.x(), args.y(), args.z(), args.ticks());
            return ActionResult.CONTINUE;
        }, ParamSpec.string("args", true));
        registerParsed("temp_block", ActionRole.FEEDBACK, TempBlockArgs::parse, (args, ctx) -> {
            Player player = ctx.player();
            if (player == null) return failure("PLAYER_REQUIRED");
            var bridge = host == null ? null : AetherServices.find(host, TempBlockBridge.class);
            if (bridge == null) return failure("TEMP_BLOCK_UNAVAILABLE");
            if (player.getWorld() == null) return failure("TEMP_BLOCK_FAILED");
            var loc = new Location(player.getWorld(), args.x(), args.y(), args.z());
            return bridge.place(player, loc, args.material(), args.ticks(), true)
                    ? ActionResult.CONTINUE : failure("TEMP_BLOCK_FAILED");
        }, ParamSpec.string("args", true));

        registry.registerIdempotent(ActionType.world(ActionKeys.aether("effect"), this::compileEffectAction,
                ParamSpec.of("effect", ParamType.POTION_EFFECT, true),
                ParamSpec.duration("duration", true, "30s"),
                ParamSpec.integer("amplifier", false, 0, 0.0, 255.0)));
        registry.registerIdempotent(ActionType.world(ActionKeys.aether("clear_effect"), this::compileClearEffectAction,
                ParamSpec.of("effect", ParamType.POTION_EFFECT, false)));
        registerDynamic("teleport", ActionRole.WORLD_ENTITY, this::teleport, ParamSpec.string("location", true));
        registry.registerIdempotent(ActionType.feedback(ActionKeys.aether("firework"), this::compileFireworkAction,
                ParamSpec.string("spec", false)));
        registry.registerIdempotent(ActionType.noArg(ActionKeys.aether("lightning_effect"), ActionRole.FEEDBACK, ctx -> {
            var target = recipient(ctx);
            if (target == null) return failure("ENTITY_REQUIRED");
            target.getWorld().strikeLightningEffect(target.getLocation());
            return ActionResult.CONTINUE;
        }));
        registry.registerIdempotent(ActionType.flow(ActionKeys.aether("cancel_event"), arg -> {
            boolean cancel = arg.isBlank() || arg.equalsIgnoreCase("true");
            if (!cancel && !arg.equalsIgnoreCase("false")) {
                throw new IllegalArgumentException("cancel_event expects true or false");
            }
            return cancel ? ctx -> {
                var mutation = ctx.attachment(EventMutation.KEY);
                return mutation != null && mutation.cancel() ? ActionResult.CONTINUE : failure("EVENT_MUTATION_UNAVAILABLE");
            } : Action.NOOP;
        }, ParamSpec.bool("cancel", true)));

        registry.registerIdempotent(ActionType.state(ActionKeys.aether("clear_flag"), raw -> compileClearStateAction(raw, true),
                ParamSpec.of("key", ParamType.STATE_KEY, true)));
        registry.registerIdempotent(ActionType.state(ActionKeys.aether("clear_var"), raw -> compileClearStateAction(raw, false),
                ParamSpec.of("key", ParamType.STATE_KEY, true)));
        registry.registerIdempotent(ActionType.state(ActionKeys.aether("set_flag"), raw -> compileChangeStateAction(raw, ScopedStateStore.Kind.FLAG, false),
                ParamSpec.of("key", ParamType.STATE_KEY, true), ParamSpec.duration("ttl", false, null)));
        registry.registerIdempotent(ActionType.state(ActionKeys.aether("set_var"), raw -> compileChangeStateAction(raw, null, false),
                ParamSpec.of("key", ParamType.STATE_KEY, true), ParamSpec.string("value", true), ParamSpec.duration("ttl", false, null)));
        registry.registerIdempotent(ActionType.state(ActionKeys.aether("add_var"), raw -> compileChangeStateAction(raw, ScopedStateStore.Kind.NUMBER, true),
                ParamSpec.of("key", ParamType.STATE_KEY, true), ParamSpec.decimal("delta", true, 1.0, null, null), ParamSpec.duration("ttl", false, null)));
        registerDynamic("emit_trigger", ActionRole.FLOW, (ctx, arg) -> {
            String[] parts = arg.trim().split("\\s+", 2);
            if (bus == null || ctx.player() == null || parts[0].isBlank()) return failure("SIGNAL_INVALID");
            ExternalSignalChannel.emit(bus, ctx.player(), parts[0], TriggerActionLibrary.signalVariables(parts.length == 2 ? parts[1] : ""));
            return ActionResult.CONTINUE;
        }, ParamSpec.string("signal", true), ParamSpec.string("vars", false));
    }

    private Action compileEffectAction(String raw) {
        if (!ActionType.hasDynamicToken(raw) && Bukkit.getServer() != null) {
            try {
                PotionEffect compiled = parsePotionEffect(raw);
                return ctx -> {
                    LivingEntity target = recipient(ctx);
                    if (target == null) return failure("ENTITY_REQUIRED");
                    target.addPotionEffect(compiled);
                    return ActionResult.CONTINUE;
                };
            } catch (IllegalArgumentException invalid) {
                return _ -> failure("INVALID_ACTION_ARGUMENT");
            }
        }
        return ctx -> {
            LivingEntity target = recipient(ctx);
            if (target == null) return failure("ENTITY_REQUIRED");
            try {
                target.addPotionEffect(parsePotionEffect(ctx.expand(raw)));
                return ActionResult.CONTINUE;
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
        };
    }

    private Action compileClearEffectAction(String raw) {
        if (!ActionType.hasDynamicToken(raw) && Bukkit.getServer() != null) {
            PotionEffectType type = caches.cachedEffectType(raw);
            if (type == null) return _ -> failure("INVALID_ACTION_ARGUMENT");
            return ctx -> {
                LivingEntity target = recipient(ctx);
                if (target == null) return failure("ENTITY_REQUIRED");
                target.removePotionEffect(type);
                return ActionResult.CONTINUE;
            };
        }
        return ctx -> {
            LivingEntity target = recipient(ctx);
            if (target == null) return failure("ENTITY_REQUIRED");
            PotionEffectType type = caches.cachedEffectType(ctx.expand(raw));
            if (type == null) return failure("INVALID_ACTION_ARGUMENT");
            target.removePotionEffect(type);
            return ActionResult.CONTINUE;
        };
    }

    private PotionEffect parsePotionEffect(String arg) {
        String trimmed = arg.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Missing potion effect");
        String[] tokens = trimmed.split("\\s+");
        PotionEffectType type = caches.cachedEffectType(tokens[0]);
        if (type == null) throw new IllegalArgumentException("Unknown potion effect: " + tokens[0]);
        long ticks = 100L;
        int level = 1;
        boolean ambient = false, particles = true, icon = true;
        int positional = 0;
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i];
            int eq = token.indexOf('=');
            if (eq > 0) {
                String k = token.substring(0, eq).toLowerCase(Locale.ROOT);
                String v = token.substring(eq + 1);
                if ("duration".equals(k)) ticks = Math.max(1L, ttlMillis(v) / 50L);
                else if ("level".equals(k) || "amplifier".equals(k)) level = Integer.parseInt(v);
                else if ("ambient".equals(k)) ambient = parseStrictBoolean(v);
                else if ("particles".equals(k)) particles = parseStrictBoolean(v);
                else if ("icon".equals(k)) icon = parseStrictBoolean(v);
                else throw new IllegalArgumentException("Unknown effect option: " + k);
            } else {
                if (positional == 0) ticks = Math.max(1L, ttlMillis(token) / 50L);
                else if (positional == 1) level = Integer.parseInt(token);
                else throw new IllegalArgumentException("Unexpected effect token: " + token);
                positional++;
            }
        }
        if (level < 1 || level > 256 || ticks > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Effect duration or level out of bounds");
        }
        return new PotionEffect(type, (int) ticks, level - 1, ambient, particles, icon);
    }

    private ActionResult teleport(EvalContext ctx, String arg) {
        var target = recipient(ctx);
        if (target == null) return failure("ENTITY_REQUIRED");
        if (scheduler == null || Bukkit.getServer() == null) return failure("WORLD_UNAVAILABLE");
        String trimmed = arg.trim();
        if (trimmed.isEmpty()) return failure("INVALID_ACTION_ARGUMENT");
        String[] parts = trimmed.split("\\s+");
        String worldName = null;
        Double x = null, y = null, z = null;
        Float yaw = null, pitch = null;
        if (parts[0].indexOf('=') > 0) {
            for (String token : parts) {
                int eq = token.indexOf('=');
                if (eq <= 0) return failure("INVALID_ACTION_ARGUMENT");
                String k = token.substring(0, eq).toLowerCase(Locale.ROOT);
                String v = token.substring(eq + 1);
                if ("world".equals(k)) worldName = v;
                else if ("x".equals(k)) x = Double.parseDouble(v);
                else if ("y".equals(k)) y = Double.parseDouble(v);
                else if ("z".equals(k)) z = Double.parseDouble(v);
                else if ("yaw".equals(k)) yaw = Float.parseFloat(v);
                else if ("pitch".equals(k)) pitch = Float.parseFloat(v);
                else return failure("INVALID_ACTION_ARGUMENT");
            }
            if (worldName == null || x == null || y == null || z == null) return failure("INVALID_ACTION_ARGUMENT");
        } else {
            if (parts.length != 4 && parts.length != 6) return failure("INVALID_ACTION_ARGUMENT");
            worldName = parts[0];
            x = Double.parseDouble(parts[1]);
            y = Double.parseDouble(parts[2]);
            z = Double.parseDouble(parts[3]);
            if (parts.length == 6) { yaw = Float.parseFloat(parts[4]); pitch = Float.parseFloat(parts[5]); }
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || (yaw != null && !Float.isFinite(yaw)) || (pitch != null && !Float.isFinite(pitch))) {
            return failure("INVALID_ACTION_ARGUMENT");
        }
        var world = Bukkit.getWorld(worldName);
        if (world == null) return failure("WORLD_UNAVAILABLE");
        Location loc = yaw != null && pitch != null
                ? new Location(world, x, y, z, yaw, pitch)
                : new Location(world, x, y, z, target.getYaw(), target.getPitch());
        var stage = new CompletableFuture<ActionResult>();
        target.teleportAsync(loc).whenComplete((success, error) -> {
            if (error != null) stage.complete(failure("TELEPORT_FAILED"));
            else scheduler.runHereOrForEntity(target,
                    () -> stage.complete(Boolean.TRUE.equals(success) ? ActionResult.CONTINUE : failure("TELEPORT_FAILED")),
                    () -> stage.complete(failure("TELEPORT_FAILED")));
        });
        return new ActionResult.Pending(stage);
    }

    private Action compileFireworkAction(String raw) {
        if (!ActionType.hasDynamicToken(raw)) {
            TriggerFireworkSpec spec;
            try { spec = TriggerFireworkSpec.parse(raw); }
            catch (IllegalArgumentException invalid) { return _ -> failure("INVALID_ACTION_ARGUMENT"); }
            return ctx -> {
                LivingEntity target = recipient(ctx);
                if (target == null) return failure("ENTITY_REQUIRED");
                spec.spawn(target);
                return ActionResult.CONTINUE;
            };
        }
        return ctx -> {
            LivingEntity target = recipient(ctx);
            if (target == null) return failure("ENTITY_REQUIRED");
            try { TriggerFireworkSpec.parse(ctx.expand(raw)).spawn(target); return ActionResult.CONTINUE; }
            catch (IllegalArgumentException invalid) { return failure("INVALID_ACTION_ARGUMENT"); }
        };
    }

    private Action compileClearStateAction(String raw, boolean flagOnly) {
        if (!ActionType.hasDynamicToken(raw)) {
            TriggerActionCaches.ParsedStateKey parsed;
            try { parsed = TriggerActionCaches.ParsedStateKey.parse(raw); }
            catch (IllegalArgumentException invalid) { return _ -> failure("INVALID_ACTION_ARGUMENT"); }
            return ctx -> executeClear(ctx, parsed, flagOnly);
        }
        return ctx -> {
            try { return executeClear(ctx, TriggerActionCaches.ParsedStateKey.parse(ctx.expand(raw)), flagOnly); }
            catch (IllegalArgumentException invalid) { return failure("INVALID_ACTION_ARGUMENT"); }
        };
    }

    private ActionResult executeClear(EvalContext ctx, TriggerActionCaches.ParsedStateKey parsed, boolean flagOnly) {
        ScopedStateStore store = state.get();
        if (store == null) return failure("STATE_UNAVAILABLE");
        try {
            var addr = parsed.resolve(ctx.player(), scopes);
            if (flagOnly) store.clearIfKind(addr, ScopedStateStore.Kind.FLAG);
            else store.clearUnlessKind(addr, ScopedStateStore.Kind.FLAG);
            return ActionResult.CONTINUE;
        } catch (IllegalArgumentException invalid) {
            return failure("INVALID_ACTION_ARGUMENT");
        }
    }

    private Action compileChangeStateAction(String raw, @Nullable ScopedStateStore.Kind kind, boolean add) {
        if (!ActionType.hasDynamicToken(raw)) {
            String[] tokens = raw.trim().split("\\s+");
            if (tokens.length > 3 || (tokens.length < 2 && kind != ScopedStateStore.Kind.FLAG) || tokens[0].isEmpty()) {
                return _ -> failure("INVALID_STATE_ARGUMENT");
            }
            try {
                var parsed = TriggerActionCaches.ParsedStateKey.parse(tokens[0]);
                String value = tokens.length >= 2 ? tokens[1] : "true";
                long ttl = tokens.length == 3 ? ttlMillis(tokens[2]) : 0L;
                var effectiveKind = kind == null ? stateKind(value) : kind;
                double delta = 0.0;
                if (add) delta = Double.parseDouble(value);
                else if (effectiveKind == ScopedStateStore.Kind.FLAG
                        && !value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
                    throw new IllegalArgumentException("Flag must be true or false");
                } else if (effectiveKind == ScopedStateStore.Kind.NUMBER) {
                    Double.parseDouble(value);
                }
                double finalDelta = delta;
                return ctx -> applyStateChange(ctx, parsed, effectiveKind, value, finalDelta, ttl, add);
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                return _ -> failure("INVALID_ACTION_ARGUMENT");
            }
        }
        return ctx -> {
            try {
                String[] tokens = ctx.expand(raw).trim().split("\\s+");
                if (tokens.length > 3 || (tokens.length < 2 && kind != ScopedStateStore.Kind.FLAG) || tokens[0].isEmpty()) {
                    return failure("INVALID_STATE_ARGUMENT");
                }
                var parsed = TriggerActionCaches.ParsedStateKey.parse(tokens[0]);
                String value = tokens.length >= 2 ? tokens[1] : "true";
                long ttl = tokens.length == 3 ? ttlMillis(tokens[2]) : 0L;
                var effectiveKind = kind == null ? stateKind(value) : kind;
                double delta = add ? Double.parseDouble(value) : 0.0;
                return applyStateChange(ctx, parsed, effectiveKind, value, delta, ttl, add);
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
        };
    }

    private ActionResult applyStateChange(EvalContext ctx, TriggerActionCaches.ParsedStateKey parsed,
                                          ScopedStateStore.Kind kind, String value, double delta, long ttl, boolean add) {
        ScopedStateStore store = state.get();
        if (store == null) return failure("STATE_UNAVAILABLE");
        try {
            var addr = parsed.resolve(ctx.player(), scopes);
            if (add) store.add(addr, delta, ttl);
            else store.set(addr, kind, value, ttl);
            return ActionResult.CONTINUE;
        } catch (IllegalArgumentException | ArithmeticException invalid) {
            return failure("INVALID_ACTION_ARGUMENT");
        }
    }

    private void registerDynamic(String id, ActionRole role, BiFunction<EvalContext, String, ActionResult> execute, ParamSpec... params) {
        registry.registerIdempotent(ActionType.of(ActionKeys.aether(id), role, raw -> {
            boolean dynamic = ActionType.hasDynamicToken(raw);
            return ctx -> {
                try { return execute.apply(ctx, dynamic ? ctx.expand(raw) : raw); }
                catch (IllegalArgumentException | ArithmeticException error) { return failure("INVALID_ACTION_ARGUMENT"); }
            };
        }, params));
    }

    private <A> void registerParsed(String id, ActionRole role, Function<String, A> parser,
                                    BiFunction<A, EvalContext, ActionResult> body, ParamSpec... params) {
        registry.registerIdempotent(ActionType.of(ActionKeys.aether(id), role, raw -> {
            if (!ActionType.hasDynamicToken(raw)) {
                final A fixed;
                try { fixed = parser.apply(raw); }
                catch (IllegalArgumentException | ArithmeticException error) { return _ -> failure("INVALID_ACTION_ARGUMENT"); }
                return ctx -> body.apply(fixed, ctx);
            }
            return ctx -> {
                try { return body.apply(parser.apply(ctx.expand(raw)), ctx); }
                catch (IllegalArgumentException | ArithmeticException error) { return failure("INVALID_ACTION_ARGUMENT"); }
            };
        }, params));
    }
}
