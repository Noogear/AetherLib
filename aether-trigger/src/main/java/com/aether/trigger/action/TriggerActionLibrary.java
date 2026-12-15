package com.aether.trigger.action;

import com.aether.action.Action;
import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.action.delivery.RewardDisplay;
import com.aether.runtime.TypedKey;
import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.runtime.hub.AetherServices;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.builtin.ExternalSignalChannel;
import com.aether.trigger.bus.EventMutation;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.bus.TriggerSignal;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import com.aether.trigger.target.TargetSelector;
import com.aether.trigger.variable.VariableRegistry;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.world.MoonPhase;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.FireworkEffect;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.attribute.Attribute;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Firework;
import org.bukkit.entity.LivingEntity;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.FireworkMeta;
import org.bukkit.plugin.Plugin;
import org.bukkit.potion.PotionEffect;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.Nullable;

import java.math.BigDecimal;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.BiFunction;
import java.util.function.BiPredicate;
import java.util.function.DoublePredicate;
import java.util.function.Function;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;

public final class TriggerActionLibrary {
    public static final TypedKey<UUID> TRANSACTION = new TypedKey<>("aether.reward_transaction", UUID.class);
    private static final boolean ECONOMY_PRESENT = isClassPresent("com.aether.economy.ledger.EconomyLedgerService");
    private static final int COMPILE_CACHE_LIMIT = 2_048;

    private final Action.Registry registry = Action.Registry.core().child();
    private final @Nullable Plugin host;
    private final @Nullable AetherScheduler scheduler;
    private final @Nullable TriggerBus bus;
    private final ScopeRegistry scopes;
    private final Supplier<@Nullable ScopedStateStore> state;
    private final VariableRegistry variables;
    private final TriggerBus.ContextBridge contextBridge;

    private final Cache<String, ItemMatcher> itemMatcherCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<PotionEffectType>> effectTypeCache = Caffeine.newBuilder().maximumSize(512).build();
    private final Cache<String, Optional<ParsedStateKey>> stateKeyCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<DoublePredicate>> numericCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<DoublePredicate>> nonNegNumericCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();
    private final Cache<String, Optional<LongPredicate>> timeCache = Caffeine.newBuilder().maximumSize(512).build();
    private final Cache<String, Optional<Predicate<MoonPhase>>> moonPhaseCache = Caffeine.newBuilder().maximumSize(64).build();
    private final Cache<String, Optional<NamespacedKey>> keyCache = Caffeine.newBuilder().maximumSize(COMPILE_CACHE_LIMIT).build();

    private record ParsedStateKey(@Nullable ScopeType explicitScope, String key) {
        static ParsedStateKey parse(String raw) {
            String trimmed = raw.trim();
            int separator = trimmed.indexOf(':');
            if (separator > 0) {
                String prefix = trimmed.substring(0, separator).toLowerCase(Locale.ROOT);
                ScopeType explicit = switch (prefix) {
                    case "server" -> ScopeType.SERVER;
                    case "player" -> ScopeType.PLAYER;
                    case "island" -> ScopeType.ISLAND;
                    case "team" -> ScopeType.TEAM;
                    default -> null;
                };
                if (explicit != null) {
                    return new ParsedStateKey(explicit, normalizeStateKey(trimmed.substring(separator + 1)));
                }
            }
            return new ParsedStateKey(null, normalizeStateKey(trimmed));
        }

        ScopedStateStore.Address resolve(@Nullable Player player, ScopeRegistry scopes) {
            ScopeType scope = explicitScope != null ? explicitScope : (player == null ? ScopeType.SERVER : ScopeType.PLAYER);
            Object owner = switch (scope) {
                case SERVER -> ScopedStateStore.SERVER_SCOPE_KEY;
                case PLAYER -> player == null ? null : player.getUniqueId();
                case ISLAND, TEAM -> player == null ? null : scopes.resolveScopeKey(scope, player.getUniqueId());
            };
            if (owner == null) throw new IllegalArgumentException("No membership for " + scope);
            return new ScopedStateStore.Address(scope, owner, key);
        }

        private static String normalizeStateKey(String key) {
            String lower = key.toLowerCase(Locale.ROOT);
            int len = lower.length();
            if (len == 0 || len > 96) throw new IllegalArgumentException("Invalid state key: " + key);
            for (int i = 0; i < len; i++) {
                char c = lower.charAt(i);
                if (!((c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '_' || c == '.' || c == ':' || c == '/' || c == '-')) {
                    throw new IllegalArgumentException("Invalid state key: " + key);
                }
            }
            return lower;
        }
    }

    public TriggerActionLibrary(
            @Nullable Plugin host,
            @Nullable TriggerBus bus,
            ScopeRegistry scopes,
            Supplier<@Nullable ScopedStateStore> state,
            VariableRegistry variables
    ) {
        this.host = host;
        this.scheduler = host != null ? new AetherScheduler(host) : null;
        this.bus = bus;
        this.scopes = scopes;
        this.state = state;
        this.variables = variables;
        this.contextBridge = new LibraryContextBridge();

        playerCondition("biome", (player, arg) -> {
            var biome = player.getWorld().getBiome(
                    (int) Math.floor(player.getX()),
                    (int) Math.floor(player.getY()),
                    (int) Math.floor(player.getZ()));
            String full = RegistryKeys.biome(biome);
            if (full.equalsIgnoreCase(arg)) return true;
            int colon = full.indexOf(':');
            return colon > 0 && full.regionMatches(true, colon + 1, arg, 0, arg.length())
                    && full.length() - (colon + 1) == arg.length();
        });
        playerCondition("dimension", (player, arg) -> player.getWorld().getEnvironment().name().equalsIgnoreCase(arg));
        playerCondition("time", (player, arg) -> {
            var pred = cachedTime(arg);
            return pred != null && pred.test(player.getWorld().getTime());
        });
        playerCondition("weather", (player, arg) -> {
            var world = player.getWorld();
            return arg.equalsIgnoreCase(world.isThundering() ? "thunder" : world.hasStorm() ? "rain" : "clear");
        });
        playerCondition("gamemode", (player, arg) -> player.getGameMode().name().equalsIgnoreCase(arg));
        playerCondition("holding", (player, arg) -> cachedMatcher(arg).matches(player.getInventory().getItemInMainHand()));
        playerCondition("offhand", (player, arg) -> cachedMatcher(arg).matches(player.getInventory().getItemInOffHand()));
        playerCondition("wearing", (player, arg) -> {
            ItemMatcher matcher = cachedMatcher(arg);
            for (ItemStack stack : player.getInventory().getArmorContents()) {
                if (matcher.matches(stack)) return true;
            }
            return false;
        });
        playerCondition("empty_slots", (player, arg) -> {
            int required = nonNegative(arg);
            for (ItemStack stack : player.getInventory().getStorageContents()) {
                if ((stack == null || stack.isEmpty()) && --required <= 0) return true;
            }
            return required == 0;
        });
        playerCondition("height", (player, arg) -> {
            var pred = cachedNumeric(arg, false);
            return pred != null && pred.test(player.getY());
        });
        playerCondition("health", (player, arg) -> {
            var pred = cachedNumeric(arg, false);
            return pred != null && pred.test(player.getHealth());
        });
        playerCondition("hunger", (player, arg) -> {
            var pred = cachedNumeric(arg, true);
            return pred != null && pred.test(player.getFoodLevel());
        });
        playerCondition("riding", (player, arg) -> {
            Entity vehicle = player.getVehicle();
            if (vehicle == null) return false;
            if (arg.isBlank()) return true;
            String expected = arg.trim();
            String full = RegistryKeys.entityType(vehicle.getType());
            if (full.equalsIgnoreCase(expected)) return true;
            return expected.indexOf(':') < 0 && vehicle.getType().name().equalsIgnoreCase(expected);
        });
        playerCondition("moon_phase", (player, arg) -> {
            var pred = cachedMoonPhase(arg);
            return pred != null && pred.test(player.getWorld().getMoonPhase());
        });
        playerCondition("vanilla_adv", (player, arg) -> {
            if (Bukkit.getServer() == null) return false;
            NamespacedKey key = cachedKey(arg);
            if (key == null) return false;
            Advancement adv = Bukkit.getAdvancement(key);
            return adv != null && player.getAdvancementProgress(adv).isDone();
        });
        playerCondition("effect", (player, arg) -> {
            PotionEffectType type = cachedEffectType(arg);
            return type != null && player.hasPotionEffect(type);
        });
        playerCondition("has_item", (player, arg) -> {
            var item = ItemAmount.parse(arg);
            return InventoryOps.count(player.getInventory(), cachedMatcher(item.id), item.amount) == item.amount;
        });
        playerCondition("level_gte", (player, arg) -> player.getLevel() >= Integer.parseInt(arg.trim()));
        playerCondition("money_gte", this::hasMoney);
        safeCondition("flag", (ctx, arg) -> {
            var store = state.get();
            if (store == null) return false;
            var parsed = cachedStateKey(arg);
            if (parsed == null) return false;
            Boolean flag = store.getFlag(parsed.resolve(ctx.player(), scopes));
            return Boolean.TRUE.equals(flag);
        });
        safeCondition("var", (ctx, arg) -> {
            var store = state.get();
            if (store == null) return false;
            var parsed = cachedStateKey(arg);
            return parsed != null && store.get(parsed.resolve(ctx.player(), scopes)) != null;
        });

        registry.registerPrefixCompiler("give_item", GiveItem::new);
        action("take_item", (ctx, arg) -> {
            var item = ItemAmount.parse(arg);
            return ctx.player() != null && InventoryOps.take(ctx.player().getInventory(), cachedMatcher(item.id), item.amount)
                    ? ActionResult.CONTINUE : failure("ITEMS_MISSING");
        });
        registerParsedDisplayableAction("money", "currency",
                raw -> new MoneyArgs(raw, TriggerEconomyBridge.CurrencyAmount.parse(raw)),
                (args, ctx) -> money(ctx, args.amount()),
                args -> new RewardDisplay("currency", args.raw(), args.raw()));
        registerParsedDisplayableAction("give_level", "level",
                TriggerActionLibrary::nonNegative,
                (delta, ctx) -> changeLevel(ctx, delta),
                delta -> new RewardDisplay("level", Integer.toString(delta), "+" + delta + " LVL"));
        registerParsedDisplayableAction("give_exp", "exp",
                TriggerActionLibrary::nonNegative,
                (xp, ctx) -> {
                    Player player = ctx.player();
                    if (player == null) return failure("PLAYER_REQUIRED");
                    player.giveExp(xp);
                    return ActionResult.CONTINUE;
                },
                xp -> new RewardDisplay("exp", Integer.toString(xp), "+" + xp + " XP"));
        action("take_level", (ctx, arg) -> changeLevel(ctx, -nonNegative(arg)));
        action("take_exp", (ctx, arg) -> {
            Player player = ctx.player();
            if (player == null) return failure("PLAYER_REQUIRED");
            player.setExperienceLevelAndProgress(Math.max(0, player.calculateTotalExperiencePoints() - nonNegative(arg)));
            return ActionResult.CONTINUE;
        });
        action("heal", (ctx, arg) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            var health = actor.getAttribute(Attribute.MAX_HEALTH);
            if (health == null) return failure("HEALTH_UNAVAILABLE");
            double amount = arg.isBlank() ? health.getValue() : Double.parseDouble(arg.trim());
            if (!Double.isFinite(amount) || amount < 0) return failure("INVALID_ACTION_ARGUMENT");
            actor.setHealth(Math.min(health.getValue(), actor.getHealth() + amount));
            return ActionResult.CONTINUE;
        });
        action("feed", (ctx, arg) -> {
            if (ctx.player() == null) return failure("PLAYER_REQUIRED");
            int food = arg.isBlank() ? 20 : nonNegative(arg);
            ctx.player().setFoodLevel(Math.clamp((long) ctx.player().getFoodLevel() + food, 0, 20));
            return ActionResult.CONTINUE;
        });
        registerParsedAction("damage", TriggerActionLibrary::parsePositiveDouble, (amount, ctx) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            actor.damage(amount);
            return ActionResult.CONTINUE;
        });
        registerParsedAction("velocity", TriggerActionLibrary::parseVector3, (vector, ctx) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            actor.setVelocity(new org.bukkit.util.Vector(vector[0], vector[1], vector[2]));
            return ActionResult.CONTINUE;
        });
        registerParsedAction("launch", TriggerActionLibrary::parseLaunch, (launch, ctx) -> {
            var actor = recipient(ctx);
            if (actor == null) return failure("ENTITY_REQUIRED");
            var direction = actor.getLocation().getDirection();
            direction.setY(0.0);
            if (direction.lengthSquared() > 1e-6) {
                direction.normalize().multiply(launch.forward());
            } else {
                direction.zero();
            }
            direction.setY(launch.up());
            actor.setVelocity(direction);
            return ActionResult.CONTINUE;
        });
        registerParsedAction("highlight_block", HighlightBlockArgs::parse, (args, ctx) -> {
            Player player = ctx.player();
            if (player == null) return failure("PLAYER_REQUIRED");
            var bridge = host == null ? null : AetherServices.find(host, com.aether.runtime.sandbox.BlockHighlightBridge.class);
            if (bridge == null) return failure("BLOCK_HIGHLIGHT_UNAVAILABLE");
            bridge.highlightBlock(player, args.x(), args.y(), args.z(), args.ticks());
            return ActionResult.CONTINUE;
        });
        registerParsedAction("temp_block", TempBlockArgs::parse, (args, ctx) -> {
            Player player = ctx.player();
            if (player == null) return failure("PLAYER_REQUIRED");
            var bridge = host == null ? null : AetherServices.find(host, com.aether.runtime.sandbox.TempBlockBridge.class);
            if (bridge == null) return failure("TEMP_BLOCK_UNAVAILABLE");
            if (player.getWorld() == null) return failure("TEMP_BLOCK_FAILED");
            var loc = new Location(player.getWorld(), args.x(), args.y(), args.z());
            return bridge.place(player, loc, args.material(), args.ticks(), true)
                    ? ActionResult.CONTINUE : failure("TEMP_BLOCK_FAILED");
        });
        registry.registerPrefixCompiler("effect", this::compileEffectAction);
        registry.registerPrefixCompiler("clear_effect", this::compileClearEffectAction);
        action("teleport", this::teleport);
        registry.registerPrefixCompiler("firework", this::compileFireworkAction);
        registry.registerPrefixCompiler("lightning_effect", _ -> ctx -> {
            var target = recipient(ctx);
            if (target == null) return failure("ENTITY_REQUIRED");
            target.getWorld().strikeLightningEffect(target.getLocation());
            return ActionResult.CONTINUE;
        });
        registry.registerPrefixCompiler("cancel_event", arg -> {
            boolean cancel = arg.isBlank() || arg.equalsIgnoreCase("true");
            if (!cancel && !arg.equalsIgnoreCase("false")) {
                throw new IllegalArgumentException("cancel_event expects true or false");
            }
            return cancel ? ctx -> {
                var mutation = ctx.attachment(EventMutation.KEY);
                return mutation != null && mutation.cancel() ? ActionResult.CONTINUE : failure("EVENT_MUTATION_UNAVAILABLE");
            } : Action.NOOP;
        });
        registry.registerPrefixCompiler("clear_flag", raw -> compileClearStateAction(raw, true));
        registry.registerPrefixCompiler("clear_var", raw -> compileClearStateAction(raw, false));
        registry.registerPrefixCompiler("set_flag", raw -> compileChangeStateAction(raw, ScopedStateStore.Kind.FLAG, false));
        registry.registerPrefixCompiler("set_var", raw -> compileChangeStateAction(raw, null, false));
        registry.registerPrefixCompiler("add_var", raw -> compileChangeStateAction(raw, ScopedStateStore.Kind.NUMBER, true));
        action("emit_trigger", (ctx, arg) -> {
            String[] parts = arg.trim().split("\\s+", 2);
            if (bus == null || ctx.player() == null || parts[0].isBlank()) return failure("SIGNAL_INVALID");
            ExternalSignalChannel.emit(bus, ctx.player(), parts[0], signalVariables(parts.length == 2 ? parts[1] : ""));
            return ActionResult.CONTINUE;
        });
    }

    public TriggerBus.ContextBridge contextBridge() {
        return contextBridge;
    }

    private ItemMatcher cachedMatcher(String arg) {
        return itemMatcherCache.get(arg, ItemMatcher::parse);
    }

    private @Nullable PotionEffectType cachedEffectType(String arg) {
        if (Bukkit.getServer() == null) return null;
        return effectTypeCache.get(arg.trim().toLowerCase(Locale.ROOT), key -> {
            NamespacedKey nk = NamespacedKey.fromString(key);
            return Optional.ofNullable(nk == null ? null : RegistryAccess.registryAccess().getRegistry(RegistryKey.MOB_EFFECT).get(nk));
        }).orElse(null);
    }

    private @Nullable ParsedStateKey cachedStateKey(String arg) {
        return stateKeyCache.get(arg, raw -> {
            try {
                return Optional.of(ParsedStateKey.parse(raw));
            } catch (IllegalArgumentException invalid) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private @Nullable DoublePredicate cachedNumeric(String arg, boolean nonNegativeOnly) {
        var cache = nonNegativeOnly ? nonNegNumericCache : numericCache;
        return cache.get(arg, raw -> {
            try {
                return Optional.of(parseNumericConstraint(raw, nonNegativeOnly));
            } catch (IllegalArgumentException invalid) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private @Nullable LongPredicate cachedTime(String arg) {
        return timeCache.get(arg, raw -> {
            try {
                return Optional.of(parseTimeConstraint(raw));
            } catch (IllegalArgumentException invalid) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private @Nullable Predicate<MoonPhase> cachedMoonPhase(String arg) {
        return moonPhaseCache.get(arg, raw -> {
            try {
                return Optional.of(parseMoonPhase(raw));
            } catch (IllegalArgumentException invalid) {
                return Optional.empty();
            }
        }).orElse(null);
    }

    private @Nullable NamespacedKey cachedKey(String arg) {
        return keyCache.get(arg.trim().toLowerCase(Locale.ROOT), key -> Optional.ofNullable(NamespacedKey.fromString(key)))
                .orElse(null);
    }

    static DoublePredicate parseNumericConstraint(String raw, boolean nonNegativeOnly) {
        String text = raw.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("Empty numeric constraint");
        int dots = text.indexOf("..");
        if (dots >= 0) {
            String left = text.substring(0, dots).trim();
            String right = text.substring(dots + 2).trim();
            if (left.isEmpty() && right.isEmpty()) throw new IllegalArgumentException("Empty numeric range");
            double min = left.isEmpty() ? Double.NEGATIVE_INFINITY : parseFinite(left, nonNegativeOnly);
            double max = right.isEmpty() ? Double.POSITIVE_INFINITY : parseFinite(right, nonNegativeOnly);
            if (min > max) throw new IllegalArgumentException("Range min exceeds max");
            return value -> value >= min && value <= max;
        }
        if (text.startsWith(">=")) {
            double bound = parseFinite(text.substring(2), nonNegativeOnly);
            return value -> value >= bound;
        }
        if (text.startsWith("<=")) {
            double bound = parseFinite(text.substring(2), nonNegativeOnly);
            return value -> value <= bound;
        }
        if (text.startsWith("==")) {
            double bound = parseFinite(text.substring(2), nonNegativeOnly);
            return value -> Double.compare(value, bound) == 0;
        }
        if (text.startsWith(">")) {
            double bound = parseFinite(text.substring(1), nonNegativeOnly);
            return value -> value > bound;
        }
        if (text.startsWith("<")) {
            double bound = parseFinite(text.substring(1), nonNegativeOnly);
            return value -> value < bound;
        }
        double bound = parseFinite(text, nonNegativeOnly);
        return value -> value >= bound;
    }

    static LongPredicate parseTimeConstraint(String raw) {
        String text = raw.trim().toLowerCase(Locale.ROOT);
        if ("day".equals(text)) return time -> time < 13_000L || time >= 23_000L;
        if ("night".equals(text)) return time -> time >= 13_000L && time < 23_000L;
        int dots = text.indexOf("..");
        if (dots >= 0) {
            String left = text.substring(0, dots).trim();
            String right = text.substring(dots + 2).trim();
            if (left.isEmpty() && right.isEmpty()) throw new IllegalArgumentException("Empty time range");
            long min = left.isEmpty() ? Long.MIN_VALUE : Long.parseLong(left);
            long max = right.isEmpty() ? Long.MAX_VALUE : Long.parseLong(right);
            if (!left.isEmpty() && !right.isEmpty() && min > max) {
                return time -> time >= min || time <= max;
            }
            return time -> time >= min && time <= max;
        }
        if (text.startsWith(">=")) {
            long bound = Long.parseLong(text.substring(2).trim());
            return time -> time >= bound;
        }
        if (text.startsWith("<=")) {
            long bound = Long.parseLong(text.substring(2).trim());
            return time -> time <= bound;
        }
        if (text.startsWith("==")) {
            long bound = Long.parseLong(text.substring(2).trim());
            return time -> time == bound;
        }
        if (text.startsWith(">")) {
            long bound = Long.parseLong(text.substring(1).trim());
            return time -> time > bound;
        }
        if (text.startsWith("<")) {
            long bound = Long.parseLong(text.substring(1).trim());
            return time -> time < bound;
        }
        long exact = Long.parseLong(text);
        return time -> time == exact;
    }

    static Predicate<MoonPhase> parseMoonPhase(String raw) {
        String text = raw.trim();
        if (text.isEmpty()) throw new IllegalArgumentException("Empty moon phase");
        if (text.length() == 1 && text.charAt(0) >= '0' && text.charAt(0) <= '7') {
            int index = text.charAt(0) - '0';
            MoonPhase[] phases = MoonPhase.values();
            if (index >= phases.length) throw new IllegalArgumentException("Invalid moon phase: " + raw);
            MoonPhase expected = phases[index];
            return actual -> actual == expected;
        }
        MoonPhase expected = MoonPhase.valueOf(text.replace('-', '_').toUpperCase(Locale.ROOT));
        return actual -> actual == expected;
    }

    private static double parseFinite(String text, boolean nonNegativeOnly) {
        double value = Double.parseDouble(text.trim());
        if (!Double.isFinite(value) || (nonNegativeOnly && value < 0.0)) {
            throw new IllegalArgumentException("Invalid numeric bound: " + text);
        }
        return value;
    }

    private Action compileEffectAction(String raw) {
        if (!hasDynamicToken(raw) && Bukkit.getServer() != null) {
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
        if (!hasDynamicToken(raw) && Bukkit.getServer() != null) {
            PotionEffectType type = cachedEffectType(raw);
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
            PotionEffectType type = cachedEffectType(ctx.expand(raw));
            if (type == null) return failure("INVALID_ACTION_ARGUMENT");
            target.removePotionEffect(type);
            return ActionResult.CONTINUE;
        };
    }

    private PotionEffect parsePotionEffect(String arg) {
        String trimmed = arg.trim();
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Missing potion effect");
        String[] tokens = trimmed.split("\\s+");
        PotionEffectType type = cachedEffectType(tokens[0]);
        if (type == null) throw new IllegalArgumentException("Unknown potion effect: " + tokens[0]);
        long ticks = 100L;
        int level = 1;
        boolean ambient = false;
        boolean particles = true;
        boolean icon = true;
        int positional = 0;
        for (int i = 1; i < tokens.length; i++) {
            String token = tokens[i];
            int eq = token.indexOf('=');
            if (eq > 0) {
                String k = token.substring(0, eq).toLowerCase(Locale.ROOT);
                String v = token.substring(eq + 1);
                switch (k) {
                    case "duration" -> ticks = Math.max(1L, ttlMillis(v) / 50L);
                    case "level", "amplifier" -> level = Integer.parseInt(v);
                    case "ambient" -> ambient = parseStrictBoolean(v);
                    case "particles" -> particles = parseStrictBoolean(v);
                    case "icon" -> icon = parseStrictBoolean(v);
                    default -> throw new IllegalArgumentException("Unknown effect option: " + k);
                }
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
                switch (k) {
                    case "world" -> worldName = v;
                    case "x" -> x = Double.parseDouble(v);
                    case "y" -> y = Double.parseDouble(v);
                    case "z" -> z = Double.parseDouble(v);
                    case "yaw" -> yaw = Float.parseFloat(v);
                    case "pitch" -> pitch = Float.parseFloat(v);
                    default -> { return failure("INVALID_ACTION_ARGUMENT"); }
                }
            }
            if (worldName == null || x == null || y == null || z == null) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
        } else {
            if (parts.length != 4 && parts.length != 6) return failure("INVALID_ACTION_ARGUMENT");
            worldName = parts[0];
            x = Double.parseDouble(parts[1]);
            y = Double.parseDouble(parts[2]);
            z = Double.parseDouble(parts[3]);
            if (parts.length == 6) {
                yaw = Float.parseFloat(parts[4]);
                pitch = Float.parseFloat(parts[5]);
            }
        }
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)
                || (yaw != null && !Float.isFinite(yaw)) || (pitch != null && !Float.isFinite(pitch))) {
            return failure("INVALID_ACTION_ARGUMENT");
        }
        var world = Bukkit.getWorld(worldName);
        if (world == null) return failure("WORLD_UNAVAILABLE");
        Location location = yaw != null && pitch != null
                ? new Location(world, x, y, z, yaw, pitch)
                : new Location(world, x, y, z, target.getYaw(), target.getPitch());
        var stage = new CompletableFuture<ActionResult>();
        target.teleportAsync(location).whenComplete((success, error) -> {
            if (error != null) {
                stage.complete(failure("TELEPORT_FAILED"));
            } else {
                scheduler.runHereOrForEntity(target,
                        () -> stage.complete(Boolean.TRUE.equals(success) ? ActionResult.CONTINUE : failure("TELEPORT_FAILED")),
                        () -> stage.complete(failure("TELEPORT_FAILED")));
            }
        });
        return new ActionResult.Pending(stage);
    }

    private Action compileFireworkAction(String raw) {
        if (!hasDynamicToken(raw)) {
            TriggerFireworkSpec spec;
            try {
                spec = TriggerFireworkSpec.parse(raw);
            } catch (IllegalArgumentException invalid) {
                return _ -> failure("INVALID_ACTION_ARGUMENT");
            }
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
            try {
                TriggerFireworkSpec.parse(ctx.expand(raw)).spawn(target);
                return ActionResult.CONTINUE;
            } catch (IllegalArgumentException invalid) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
        };
    }

    private Action compileClearStateAction(String raw, boolean flagOnly) {
        if (!hasDynamicToken(raw)) {
            ParsedStateKey parsed;
            try {
                parsed = ParsedStateKey.parse(raw);
            } catch (IllegalArgumentException invalid) {
                return _ -> failure("INVALID_ACTION_ARGUMENT");
            }
            return ctx -> executeClear(ctx, parsed, flagOnly);
        }
        return ctx -> {
            try {
                return executeClear(ctx, ParsedStateKey.parse(ctx.expand(raw)), flagOnly);
            } catch (IllegalArgumentException invalid) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
        };
    }

    private ActionResult executeClear(EvalContext ctx, ParsedStateKey parsed, boolean flagOnly) {
        ScopedStateStore store = state.get();
        if (store == null) return failure("STATE_UNAVAILABLE");
        ScopedStateStore.Address addr;
        try {
            addr = parsed.resolve(ctx.player(), scopes);
        } catch (IllegalArgumentException invalid) {
            return failure("INVALID_ACTION_ARGUMENT");
        }
        if (flagOnly) {
            store.clearIfKind(addr, ScopedStateStore.Kind.FLAG);
        } else {
            store.clearUnlessKind(addr, ScopedStateStore.Kind.FLAG);
        }
        return ActionResult.CONTINUE;
    }

    private Action compileChangeStateAction(String raw, @Nullable ScopedStateStore.Kind kind, boolean add) {
        if (!hasDynamicToken(raw)) {
            String[] tokens = raw.trim().split("\\s+");
            if (tokens.length > 3 || (tokens.length < 2 && kind != ScopedStateStore.Kind.FLAG) || tokens[0].isEmpty()) {
                return _ -> failure("INVALID_STATE_ARGUMENT");
            }
            ParsedStateKey parsed;
            String value = tokens.length >= 2 ? tokens[1] : "true";
            long ttl;
            double delta = 0.0;
            ScopedStateStore.Kind effectiveKind;
            try {
                parsed = ParsedStateKey.parse(tokens[0]);
                ttl = tokens.length == 3 ? ttlMillis(tokens[2]) : 0L;
                effectiveKind = kind == null ? stateKind(value) : kind;
                if (add) {
                    delta = Double.parseDouble(value);
                } else if (effectiveKind == ScopedStateStore.Kind.FLAG
                        && !value.equalsIgnoreCase("true") && !value.equalsIgnoreCase("false")) {
                    throw new IllegalArgumentException("Flag must be true or false");
                } else if (effectiveKind == ScopedStateStore.Kind.NUMBER) {
                    Double.parseDouble(value);
                }
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                return _ -> failure("INVALID_ACTION_ARGUMENT");
            }
            double finalDelta = delta;
            return ctx -> applyStateChange(ctx, parsed, effectiveKind, value, finalDelta, ttl, add);
        }
        return ctx -> {
            try {
                String[] tokens = ctx.expand(raw).trim().split("\\s+");
                if (tokens.length > 3 || (tokens.length < 2 && kind != ScopedStateStore.Kind.FLAG) || tokens[0].isEmpty()) {
                    return failure("INVALID_STATE_ARGUMENT");
                }
                ParsedStateKey parsed = ParsedStateKey.parse(tokens[0]);
                String value = tokens.length >= 2 ? tokens[1] : "true";
                long ttl = tokens.length == 3 ? ttlMillis(tokens[2]) : 0L;
                ScopedStateStore.Kind effectiveKind = kind == null ? stateKind(value) : kind;
                double delta = add ? Double.parseDouble(value) : 0.0;
                return applyStateChange(ctx, parsed, effectiveKind, value, delta, ttl, add);
            } catch (IllegalArgumentException | ArithmeticException invalid) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
        };
    }

    private ActionResult applyStateChange(EvalContext ctx, ParsedStateKey parsed, ScopedStateStore.Kind kind,
                                          String value, double delta, long ttl, boolean add) {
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

    static boolean parseStrictBoolean(String v) {
        if ("true".equalsIgnoreCase(v)) return true;
        if ("false".equalsIgnoreCase(v)) return false;
        throw new IllegalArgumentException("Expected boolean: " + v);
    }

    private static boolean hasDynamicToken(String s) {
        return s != null && (s.indexOf('{') >= 0 || s.indexOf('%') >= 0);
    }

    private static @Nullable LivingEntity recipient(EvalContext context) {
        var selected = context.attachment(TargetSelector.RECIPIENT);
        return selected == null ? context.player() : selected;
    }

    private static int nonNegative(String text) {
        int value = Integer.parseInt(text.trim());
        if (value < 0) throw new IllegalArgumentException("Expected a nonnegative number");
        return value;
    }

    private static double nonNegativeDouble(String text) {
        double value = finiteDouble(text);
        if (value < 0.0) throw new IllegalArgumentException("Expected a nonnegative number");
        return value;
    }

    private static double finiteDouble(String text) {
        double value = Double.parseDouble(text.trim());
        if (!Double.isFinite(value)) throw new IllegalArgumentException("Expected a finite number");
        return value;
    }

    private static double parsePositiveDouble(String text) {
        double value = Double.parseDouble(text.trim());
        if (!Double.isFinite(value) || value <= 0.0) {
            throw new IllegalArgumentException("Expected a positive finite number");
        }
        return value;
    }

    private static double[] parseVector3(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 3) throw new IllegalArgumentException("Expected 3 vector components");
        return new double[] {
                finiteDouble(parts[0]),
                finiteDouble(parts[1]),
                finiteDouble(parts[2])
        };
    }

    private static LaunchArgs parseLaunch(String text) {
        String[] parts = text.trim().split("\\s+");
        if (parts.length != 2) throw new IllegalArgumentException("Expected <forward> <up>");
        return new LaunchArgs(nonNegativeDouble(parts[0]), finiteDouble(parts[1]));
    }

    private record MoneyArgs(String raw, TriggerEconomyBridge.CurrencyAmount amount) {}

    private record LaunchArgs(double forward, double up) {}

    private record HighlightBlockArgs(int x, int y, int z, long ticks) {
        static HighlightBlockArgs parse(String text) {
            String[] parts = text.trim().split("\\s+");
            if (parts.length != 4) throw new IllegalArgumentException("Expected <x> <y> <z> <duration>");
            long ticks = Long.parseLong(parts[3]);
            if (ticks <= 0L) throw new IllegalArgumentException("Duration must be positive");
            return new HighlightBlockArgs(
                    Integer.parseInt(parts[0]),
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]),
                    ticks
            );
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
            return new TempBlockArgs(material,
                    Integer.parseInt(parts[1]),
                    Integer.parseInt(parts[2]),
                    Integer.parseInt(parts[3]),
                    ticks);
        }
    }

    private static ActionResult changeLevel(EvalContext context, int delta) {
        Player player = context.player();
        if (player == null) return failure("PLAYER_REQUIRED");
        player.setLevel(Math.clamp((long) player.getLevel() + delta, 0, Integer.MAX_VALUE));
        return ActionResult.CONTINUE;
    }

    public Action.Registry registry() {
        return registry;
    }

    public EvalContext enrich(EvalContext delegate) {
        return new EvalContext() {
            @Override public @Nullable Player player() { return delegate.player(); }
            @Override public @Nullable Plugin plugin() { return delegate.plugin(); }
            @Override public Locale locale() { return delegate.locale(); }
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
                return delegate.resolveLangKey(key, resolvers);
            }

            @Override
            public @Nullable Object rawVariable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null) return null;
                    String subject = key.substring(7);
                    if ("uuid".equals(subject)) return target.getUniqueId().toString();
                    if ("player".equals(subject) && target instanceof Player p) return p.getName();
                    if (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target)) return null;
                    return contextBridge.resolveTargetRaw(plugin(), target, subject);
                }
                if (key.startsWith("var:")) {
                    return contextBridge.resolveStateRaw(player(), key.substring(4));
                }
                Object local = delegate.rawVariable(key);
                return local != null ? local : (key.indexOf(':') > 0 ? variables.resolveRaw(this, key) : null);
            }

            @Override
            public double numericVariable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) {
                        return Double.NaN;
                    }
                    return contextBridge.resolveTargetNumeric(plugin(), target, key.substring(7));
                }
                if (key.startsWith("var:")) {
                    return contextBridge.resolveStateNumber(player(), key.substring(4));
                }
                return delegate.numericVariable(key);
            }

            @Override
            public @Nullable Boolean boolVariable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target))) {
                        return null;
                    }
                    return contextBridge.resolveTargetBool(plugin(), target, key.substring(7));
                }
                if (key.startsWith("var:")) {
                    return contextBridge.resolveStateFlag(player(), key.substring(4));
                }
                return delegate.boolVariable(key);
            }

            @Override
            public @Nullable String variable(String key) {
                if (key.startsWith("target:")) {
                    var target = attachment(TriggerSignal.TARGET);
                    if (target == null) return null;
                    String subject = key.substring(7);
                    if ("uuid".equals(subject)) return target.getUniqueId().toString();
                    if ("player".equals(subject) && target instanceof Player p) return p.getName();
                    if (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(target)) return null;
                    return contextBridge.resolveTargetString(plugin(), target, subject);
                }
                if (key.startsWith("var:")) {
                    return contextBridge.resolveStateString(player(), key.substring(4));
                }
                String local = delegate.variable(key);
                return local != null ? local : (key.indexOf(':') > 0 ? variables.resolve(this, key) : null);
            }
        };
    }

    private final class LibraryContextBridge implements TriggerBus.ContextBridge {
        private @Nullable ScopedStateStore.Value readState(@Nullable Player actor, String key) {
            ScopedStateStore store = state.get();
            if (store == null) return null;
            ParsedStateKey parsed = cachedStateKey(key);
            if (parsed == null) return null;
            try {
                return store.get(parsed.resolve(actor, scopes));
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }

        @Override
        public @Nullable String resolveStateString(@Nullable Player actor, String key) {
            ScopedStateStore.Value v = readState(actor, key);
            return v == null ? null : v.display();
        }

        @Override
        public @Nullable Object resolveStateRaw(@Nullable Player actor, String key) {
            ScopedStateStore.Value v = readState(actor, key);
            if (v == null) return null;
            return switch (v.kind()) {
                case FLAG -> v.number() != 0 ? Boolean.TRUE : Boolean.FALSE;
                case NUMBER -> v.number();
                case STRING -> v.text();
            };
        }

        @Override
        public double resolveStateNumber(@Nullable Player actor, String key) {
            ScopedStateStore store = state.get();
            if (store == null) return Double.NaN;
            ParsedStateKey parsed = cachedStateKey(key);
            if (parsed == null) return Double.NaN;
            try {
                return store.getNumber(parsed.resolve(actor, scopes));
            } catch (IllegalArgumentException invalid) {
                return Double.NaN;
            }
        }

        @Override
        public @Nullable Boolean resolveStateFlag(@Nullable Player actor, String key) {
            ScopedStateStore store = state.get();
            if (store == null) return null;
            ParsedStateKey parsed = cachedStateKey(key);
            if (parsed == null) return null;
            try {
                return store.getFlag(parsed.resolve(actor, scopes));
            } catch (IllegalArgumentException invalid) {
                return null;
            }
        }

        @Override
        public @Nullable String resolveNamespaceString(EvalContext context, String token) {
            return variables.resolve(context, token);
        }

        @Override
        public @Nullable Object resolveNamespaceRaw(EvalContext context, String token) {
            return variables.resolveRaw(context, token);
        }

        private EvalContext targetContext(@Nullable Plugin plugin, LivingEntity target) {
            return enrich(EvalContext.of(plugin, target instanceof Player p ? p : null));
        }

        @Override
        public @Nullable String resolveTargetString(@Nullable Plugin plugin, LivingEntity target, String subject) {
            return targetContext(plugin, target).resolveVariable(subject);
        }

        @Override
        public @Nullable Object resolveTargetRaw(@Nullable Plugin plugin, LivingEntity target, String subject) {
            return targetContext(plugin, target).rawVariable(subject);
        }

        @Override
        public double resolveTargetNumeric(@Nullable Plugin plugin, LivingEntity target, String subject) {
            return targetContext(plugin, target).numericVariable(subject);
        }

        @Override
        public @Nullable Boolean resolveTargetBool(@Nullable Plugin plugin, LivingEntity target, String subject) {
            return targetContext(plugin, target).boolVariable(subject);
        }
    }

    public @Nullable ScopedStateStore.Value value(@Nullable Player player, String key) {
        var store = state.get();
        return store == null ? null : store.get(address(player, key));
    }

    public ScopedStateStore.Address address(@Nullable Player player, String key) {
        return ParsedStateKey.parse(key).resolve(player, scopes);
    }

    public static Map<String, String> signalVariables(String input) {
        if (input.isBlank()) return Map.of();
        Map<String, String> variables = new HashMap<>();
        for (String argument : input.trim().split("\\s+")) {
            int separator = argument.indexOf('=');
            if (separator <= 0 || separator > 64 || argument.length() > 1024 || variables.size() >= 32) {
                throw new IllegalArgumentException("Expected up to 32 key=value arguments");
            }
            String key = argument.substring(0, separator);
            if (!key.matches("[a-zA-Z0-9_.:-]+")
                    || variables.putIfAbsent(key, argument.substring(separator + 1)) != null) {
                throw new IllegalArgumentException("Invalid or duplicate signal key: " + key);
            }
        }
        return Map.copyOf(variables);
    }

    private void safeCondition(String id, BiPredicate<EvalContext, String> check) {
        registry.registerCondition(id, (ctx, value) -> {
            try {
                return check.test(ctx, value);
            } catch (IllegalArgumentException | ArithmeticException error) {
                return false;
            }
        });
    }

    private void playerCondition(String id, BiPredicate<Player, String> check) {
        safeCondition(id, (ctx, value) -> ctx.player() != null && check.test(ctx.player(), value));
    }

    private void action(String id, BiFunction<EvalContext, String, ActionResult> execute) {
        registry.registerPrefixCompiler(id, raw -> {
            boolean dynamic = hasDynamicToken(raw);
            return ctx -> {
                try {
                    return execute.apply(ctx, dynamic ? ctx.expand(raw) : raw);
                } catch (IllegalArgumentException | ArithmeticException error) {
                    return failure("INVALID_ACTION_ARGUMENT");
                }
            };
        });
    }

    private interface DisplayableAction extends Action, com.aether.action.delivery.DisplayableReward {}

    private <A> Action compileParsedAction(
            String raw,
            Function<String, A> parser,
            BiFunction<A, EvalContext, ActionResult> body
    ) {
        if (!hasDynamicToken(raw)) {
            final A fixed;
            try {
                fixed = parser.apply(raw);
            } catch (IllegalArgumentException | ArithmeticException error) {
                return ctx -> failure("INVALID_ACTION_ARGUMENT");
            }
            return ctx -> body.apply(fixed, ctx);
        }
        return ctx -> {
            A parsed;
            try {
                parsed = parser.apply(ctx.expand(raw));
            } catch (IllegalArgumentException | ArithmeticException error) {
                return failure("INVALID_ACTION_ARGUMENT");
            }
            return body.apply(parsed, ctx);
        };
    }

    private <A> void registerParsedAction(
            String id,
            Function<String, A> parser,
            BiFunction<A, EvalContext, ActionResult> body
    ) {
        registry.registerPrefixCompiler(id, raw -> compileParsedAction(raw, parser, body));
    }

    private <A> void registerParsedDisplayableAction(
            String id,
            String kind,
            Function<String, A> parser,
            BiFunction<A, EvalContext, ActionResult> execute,
            Function<A, RewardDisplay> displayFactory
    ) {
        registry.registerPrefixCompiler(id, raw -> {
            if (!hasDynamicToken(raw)) {
                final A fixed;
                RewardDisplay fixedDisplay;
                try {
                    fixed = parser.apply(raw);
                    fixedDisplay = displayFactory.apply(fixed);
                } catch (RuntimeException error) {
                    return invalidDisplayableAction(kind, raw);
                }
                final RewardDisplay staticDisplay = fixedDisplay;
                return new DisplayableAction() {
                    @Override
                    public ActionResult execute(EvalContext ctx) {
                        return execute.apply(fixed, ctx);
                    }

                    @Override
                    public RewardDisplay display(EvalContext ctx) {
                        return staticDisplay;
                    }
                };
            }
            return new DisplayableAction() {
                @Override
                public ActionResult execute(EvalContext ctx) {
                    try {
                        return execute.apply(parser.apply(ctx.expand(raw)), ctx);
                    } catch (IllegalArgumentException | ArithmeticException error) {
                        return failure("INVALID_ACTION_ARGUMENT");
                    }
                }

                @Override
                public RewardDisplay display(EvalContext ctx) {
                    try {
                        return displayFactory.apply(parser.apply(ctx.expand(raw)));
                    } catch (RuntimeException error) {
                        return new RewardDisplay(kind, raw, raw);
                    }
                }
            };
        });
    }

    private static DisplayableAction invalidDisplayableAction(String kind, String raw) {
        return new DisplayableAction() {
            @Override
            public ActionResult execute(EvalContext ctx) {
                return failure("INVALID_ACTION_ARGUMENT");
            }

            @Override
            public RewardDisplay display(EvalContext ctx) {
                return new RewardDisplay(kind, raw, raw);
            }
        };
    }

    public static long ttlMillis(String text) {
        String ttl = text.trim().toLowerCase(Locale.ROOT);
        if (!ttl.matches("[0-9]+[tsmhd]?")) throw new IllegalArgumentException("Invalid TTL: " + text);
        char last = ttl.charAt(ttl.length() - 1);
        if (Character.isDigit(last)) return Math.multiplyExact(Long.parseLong(ttl), 1_000L);
        long unit = switch (last) {
            case 't' -> 50L;
            case 'm' -> 60_000L;
            case 'h' -> 3_600_000L;
            case 'd' -> 86_400_000L;
            default -> 1_000L;
        };
        return Math.multiplyExact(Long.parseLong(ttl.substring(0, ttl.length() - 1)), unit);
    }

    public static ScopedStateStore.Kind stateKind(String text) {
        if (text.equalsIgnoreCase("true") || text.equalsIgnoreCase("false")) return ScopedStateStore.Kind.FLAG;
        try {
            return Double.isFinite(Double.parseDouble(text)) ? ScopedStateStore.Kind.NUMBER : ScopedStateStore.Kind.STRING;
        } catch (NumberFormatException invalid) {
            return ScopedStateStore.Kind.STRING;
        }
    }

    private boolean hasMoney(Player player, String raw) {
        if (!ECONOMY_PRESENT || host == null || host.getServer() == null) return false;
        return TriggerEconomyBridge.hasMoney(host, player, TriggerEconomyBridge.CurrencyAmount.parse(raw));
    }

    private ActionResult money(EvalContext ctx, TriggerEconomyBridge.CurrencyAmount amount) {
        if (!ECONOMY_PRESENT || host == null || host.getServer() == null || ctx.player() == null) {
            return failure("ECONOMY_UNAVAILABLE");
        }
        return TriggerEconomyBridge.execute(host, ctx, amount);
    }

    private static boolean isClassPresent(String name) {
        try {
            Class.forName(name, false, TriggerActionLibrary.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }

    private static ActionResult failure(String code) {
        return ActionResult.fail(code, null);
    }

    private record ItemAmount(String id, int amount) {
        static ItemAmount parse(String text) {
            String[] parts = text.trim().split("\\s+", 2);
            int amount = parts.length == 1 ? 1 : Integer.parseInt(parts[1]);
            if (parts[0].isBlank() || amount <= 0 || amount > 2304) {
                throw new IllegalArgumentException("Invalid item amount");
            }
            return new ItemAmount(parts[0], amount);
        }
    }

    public record GiveItem(String payload)
            implements com.aether.action.delivery.ItemReward, com.aether.action.delivery.DisplayableReward {
        @Override
        public ItemStack resolve(EvalContext context) {
            var amount = ItemAmount.parse(context.expand(payload));
            var stack = ItemMatcher.item(amount.id);
            if (stack == null) throw new IllegalArgumentException("Unknown item: " + amount.id);
            stack.setAmount(amount.amount);
            return stack;
        }

        @Override
        public RewardDisplay display(EvalContext ctx) {
            try {
                ItemStack stack = resolve(ctx);
                String id = ItemMatcher.itemId(stack);
                return new RewardDisplay("item", id, id + " x" + stack.getAmount());
            } catch (RuntimeException ignored) {
                String expanded = ctx.expand(payload).trim();
                return new RewardDisplay("item", expanded, expanded);
            }
        }
    }
}
