package com.aether.trigger.action;

import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.action.EvalContext;
import com.aether.action.delivery.DisplayableReward;
import com.aether.action.delivery.ItemReward;
import com.aether.action.delivery.RewardDisplay;
import com.aether.item.ItemMatcher;
import com.aether.runtime.TypedKey;
import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.action.condition.TriggerConditions;
import com.aether.trigger.action.type.PlayerAndRewardActions;
import com.aether.trigger.action.type.WorldAndStateActions;
import com.aether.trigger.bus.TriggerBus;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.state.ScopedStateStore;
import com.aether.trigger.variable.VariableRegistry;
import io.papermc.paper.world.MoonPhase;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.function.DoublePredicate;
import java.util.function.LongPredicate;
import java.util.function.Predicate;
import java.util.function.Supplier;

/**
 * Thin coordinator wiring modular trigger conditions and actions into {@link ActionRegistry}
 * while delegating compile caches to {@link TriggerActionCaches} and context enrichment to
 * {@link TriggerContextBridge}.
 */
public final class TriggerActionLibrary {
    public static final TypedKey<UUID> TRANSACTION = new TypedKey<>("aether.reward_transaction", UUID.class);
    private static final boolean ECONOMY_PRESENT = isClassPresent("com.aether.economy.ledger.EconomyLedgerService");

    private final ActionRegistry registry;
    private final @Nullable Plugin host;
    private final ScopeRegistry scopes;
    private final Supplier<@Nullable ScopedStateStore> state;
    private final TriggerActionCaches caches = new TriggerActionCaches();
    private final TriggerContextBridge contextBridge;

    public TriggerActionLibrary(
            @Nullable Plugin host,
            @Nullable TriggerBus bus,
            ScopeRegistry scopes,
            Supplier<@Nullable ScopedStateStore> state,
            VariableRegistry variables
    ) {
        this.host = host;
        this.registry = ActionRegistry.sharedOrLocal(host);
        this.scopes = scopes;
        this.state = state;
        this.contextBridge = new TriggerContextBridge(scopes, state, variables, caches);
        AetherScheduler scheduler = host != null ? new AetherScheduler(host) : null;

        new TriggerConditions(registry, scopes, state, caches, this::hasMoney).registerAll();
        new PlayerAndRewardActions(registry, caches, this::validateMoney, this::executeMoney).registerAll();
        new WorldAndStateActions(registry, host, scheduler, bus, scopes, state, caches).registerAll();
    }

    public ActionRegistry registry() { return registry; }

    public TriggerBus.ContextBridge contextBridge() { return contextBridge; }

    public EvalContext enrich(EvalContext delegate) { return contextBridge.enrich(delegate); }

    public @Nullable ScopedStateStore.Value value(@Nullable Player player, String key) {
        var store = state.get();
        return store == null ? null : store.get(address(player, key));
    }

    public ScopedStateStore.Address address(@Nullable Player player, String key) {
        return TriggerActionCaches.ParsedStateKey.parse(key).resolve(player, scopes);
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

    public static long ttlMillis(String text) { return TriggerActionCaches.ttlMillis(text); }

    public static ScopedStateStore.Kind stateKind(String text) { return TriggerActionCaches.stateKind(text); }

    static DoublePredicate parseNumericConstraint(String raw, boolean nonNegativeOnly) {
        return TriggerActionCaches.parseNumericConstraint(raw, nonNegativeOnly);
    }

    static LongPredicate parseTimeConstraint(String raw) {
        return TriggerActionCaches.parseTimeConstraint(raw);
    }

    static Predicate<MoonPhase> parseMoonPhase(String raw) {
        return TriggerActionCaches.parseMoonPhase(raw);
    }

    static boolean parseStrictBoolean(String v) {
        return TriggerActionCaches.parseStrictBoolean(v);
    }

    private String validateMoney(String raw) {
        TriggerEconomyBridge.CurrencyAmount.parse(raw);
        return raw;
    }

    private boolean hasMoney(Player player, String raw) {
        if (!ECONOMY_PRESENT || host == null || host.getServer() == null) return false;
        return TriggerEconomyBridge.hasMoney(host, player, TriggerEconomyBridge.CurrencyAmount.parse(raw));
    }

    private ActionResult executeMoney(EvalContext ctx, String raw) {
        if (!ECONOMY_PRESENT || host == null || host.getServer() == null || ctx.player() == null) {
            return ActionResult.fail("ECONOMY_UNAVAILABLE", null);
        }
        return TriggerEconomyBridge.execute(host, ctx, TriggerEconomyBridge.CurrencyAmount.parse(raw));
    }

    private static boolean isClassPresent(String name) {
        try {
            Class.forName(name, false, TriggerActionLibrary.class.getClassLoader());
            return true;
        } catch (ClassNotFoundException | LinkageError missing) {
            return false;
        }
    }

    public record ItemAmount(String id, int amount) {
        public static ItemAmount parse(String text) {
            String[] parts = text.trim().split("\\s+", 2);
            int amount = parts.length == 1 ? 1 : Integer.parseInt(parts[1]);
            if (parts[0].isBlank() || amount <= 0 || amount > 2304) {
                throw new IllegalArgumentException("Invalid item amount");
            }
            return new ItemAmount(parts[0], amount);
        }
    }

    public record GiveItem(String payload) implements ItemReward, DisplayableReward {
        @Override
        public ItemStack resolve(EvalContext context) {
            var amount = ItemAmount.parse(context.expand(payload));
            var stack = ItemMatcher.item(amount.id());
            if (stack == null) throw new IllegalArgumentException("Unknown item: " + amount.id());
            stack.setAmount(amount.amount());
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
