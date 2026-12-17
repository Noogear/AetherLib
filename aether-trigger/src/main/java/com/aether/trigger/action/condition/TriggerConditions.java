package com.aether.trigger.action.condition;

import com.aether.action.ActionKeys;
import com.aether.action.ActionRegistry;
import com.aether.action.ConditionType;
import com.aether.action.EvalContext;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.item.InventoryOps;
import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.trigger.action.TriggerActionCaches;
import com.aether.trigger.action.TriggerActionLibrary;
import com.aether.trigger.scope.ScopeRegistry;
import com.aether.trigger.state.ScopedStateStore;
import org.bukkit.Bukkit;
import org.bukkit.NamespacedKey;
import org.bukkit.advancement.Advancement;
import org.bukkit.block.Biome;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionEffectType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Supplier;

import static com.aether.trigger.action.TriggerActionCaches.matchesNamespacedCsv;
import static com.aether.trigger.action.TriggerActionCaches.nonNegative;

/**
 * Registers all builtin trigger conditions (world, player, inventory, combat, state, economy)
 * into {@link ActionRegistry}.
 */
public final class TriggerConditions {

    private final ActionRegistry registry;
    private final ScopeRegistry scopes;
    private final Supplier<@Nullable ScopedStateStore> state;
    private final TriggerActionCaches caches;
    private final BiPredicate<Player, String> moneyCheck;

    public TriggerConditions(
            ActionRegistry registry,
            ScopeRegistry scopes,
            Supplier<@Nullable ScopedStateStore> state,
            TriggerActionCaches caches,
            BiPredicate<Player, String> moneyCheck
    ) {
        this.registry = registry;
        this.scopes = scopes;
        this.state = state;
        this.caches = caches;
        this.moneyCheck = moneyCheck;
    }

    public void registerAll() {
        safe("biome", "world", this::matchesBiome, ParamSpec.of("biome", ParamType.BIOME, true));
        player("dimension", "world",
                (p, arg) -> p.getWorld().getEnvironment().name().equalsIgnoreCase(arg),
                ParamSpec.select("dimension", true, List.of("NORMAL", "NETHER", "THE_END"), "NORMAL"));
        player("time", "world", (p, arg) -> {
            var pred = caches.cachedTime(arg);
            return pred != null && pred.test(p.getWorld().getTime());
        }, ParamSpec.string("range", true));
        player("weather", "world", (p, arg) -> {
            var w = p.getWorld();
            return arg.equalsIgnoreCase(w.isThundering() ? "thunder" : w.hasStorm() ? "rain" : "clear");
        }, ParamSpec.select("weather", true, List.of("clear", "rain", "thunder"), "clear"));
        player("gamemode", "player",
                (p, arg) -> p.getGameMode().name().equalsIgnoreCase(arg),
                ParamSpec.select("mode", true, List.of("SURVIVAL", "CREATIVE", "ADVENTURE", "SPECTATOR"), "SURVIVAL"));
        player("holding", "inventory",
                (p, arg) -> caches.cachedMatcher(arg).matches(p.getInventory().getItemInMainHand()),
                ParamSpec.of("item", ParamType.ITEM_SPEC, true));
        player("offhand", "inventory",
                (p, arg) -> caches.cachedMatcher(arg).matches(p.getInventory().getItemInOffHand()),
                ParamSpec.of("item", ParamType.ITEM_SPEC, true));
        player("wearing", "inventory", (p, arg) -> {
            ItemMatcher matcher = caches.cachedMatcher(arg);
            for (ItemStack stack : p.getInventory().getArmorContents()) {
                if (matcher.matches(stack)) return true;
            }
            return false;
        }, ParamSpec.of("item", ParamType.ITEM_SPEC, true));
        player("empty_slots", "inventory", (p, arg) -> {
            int required = nonNegative(arg);
            for (ItemStack stack : p.getInventory().getStorageContents()) {
                if ((stack == null || stack.isEmpty()) && --required <= 0) return true;
            }
            return required == 0;
        }, ParamSpec.integer("slots", true, 1, 0.0, 36.0));
        player("height", "player", (p, arg) -> {
            var pred = caches.cachedNumeric(arg, false);
            return pred != null && pred.test(p.getY());
        }, ParamSpec.string("expr", true));
        player("health", "player", (p, arg) -> {
            var pred = caches.cachedNumeric(arg, false);
            return pred != null && pred.test(p.getHealth());
        }, ParamSpec.string("expr", true));
        player("hunger", "player", (p, arg) -> {
            var pred = caches.cachedNumeric(arg, true);
            return pred != null && pred.test(p.getFoodLevel());
        }, ParamSpec.string("expr", true));
        player("riding", "player", (p, arg) -> {
            Entity vehicle = p.getVehicle();
            if (vehicle == null) return false;
            if (arg.isBlank()) return true;
            String expected = arg.trim();
            if (RegistryKeys.entityType(vehicle.getType()).equalsIgnoreCase(expected)) return true;
            return expected.indexOf(':') < 0 && vehicle.getType().name().equalsIgnoreCase(expected);
        }, ParamSpec.of("entity", ParamType.ENTITY_SPEC, false));
        player("moon_phase", "world", (p, arg) -> {
            var pred = caches.cachedMoonPhase(arg);
            return pred != null && pred.test(p.getWorld().getMoonPhase());
        }, ParamSpec.select("phase", true, List.of(
                "FULL_MOON", "WANING_GIBBOUS", "LAST_QUARTER", "WANING_CRESCENT",
                "NEW_MOON", "WAXING_CRESCENT", "FIRST_QUARTER", "WAXING_GIBBOUS"), "FULL_MOON"));
        player("vanilla_adv", "progress", (p, arg) -> {
            if (Bukkit.getServer() == null) return false;
            NamespacedKey key = caches.cachedKey(arg);
            if (key == null) return false;
            Advancement adv = Bukkit.getAdvancement(key);
            return adv != null && p.getAdvancementProgress(adv).isDone();
        }, ParamSpec.string("id", true));
        player("effect", "player", (p, arg) -> {
            PotionEffectType type = caches.cachedEffectType(arg);
            return type != null && p.hasPotionEffect(type);
        }, ParamSpec.of("effect", ParamType.POTION_EFFECT, true));
        player("has_item", "inventory", (p, arg) -> {
            var item = TriggerActionLibrary.ItemAmount.parse(arg);
            return InventoryOps.count(p.getInventory(), caches.cachedMatcher(item.id()), item.amount()) == item.amount();
        }, ParamSpec.of("item", ParamType.ITEM_SPEC, true), ParamSpec.integer("amount", false, 1, 1.0, 2304.0));
        player("level_gte", "player",
                (p, arg) -> p.getLevel() >= Integer.parseInt(arg.trim()),
                ParamSpec.integer("level", true, 10, 0.0, 10000.0));
        player("money_gte", "economy", moneyCheck,
                ParamSpec.decimal("amount", true, 100.0, 0.0, null),
                ParamSpec.of("currency", ParamType.CURRENCY, false));
        safe("flag", "state", (ctx, arg) -> {
            var store = state.get();
            if (store == null) return false;
            var parsed = caches.cachedStateKey(arg);
            return parsed != null && Boolean.TRUE.equals(store.getFlag(parsed.resolve(ctx.player(), scopes)));
        }, ParamSpec.of("key", ParamType.STATE_KEY, true));
        safe("var", "state", (ctx, arg) -> {
            var store = state.get();
            if (store == null) return false;
            var parsed = caches.cachedStateKey(arg);
            return parsed != null && store.get(parsed.resolve(ctx.player(), scopes)) != null;
        }, ParamSpec.of("key", ParamType.STATE_KEY, true));
        safe("cause", "combat", this::matchesCause, ParamSpec.of("cause", ParamType.DAMAGE_CAUSE, true));
        safe("damage_type", "combat", this::matchesDamageType, ParamSpec.of("damage_type", ParamType.DAMAGE_TYPE, true));
        safe("enchants", "inventory", this::matchesEnchants, ParamSpec.of("enchantment", ParamType.ENCHANTMENT, true));
    }

    private boolean matchesBiome(EvalContext ctx, String arg) {
        if (arg == null || arg.isBlank()) return false;
        String actual = null;
        Object raw = ctx.rawVariable("biome");
        if (raw instanceof Biome b) {
            actual = RegistryKeys.biome(b);
        } else if (raw instanceof String s && !s.isBlank()) {
            actual = s.trim().toLowerCase(Locale.ROOT);
        } else if (ctx.player() != null) {
            Player p = ctx.player();
            actual = RegistryKeys.biome(p.getWorld().getBiome(
                    (int) Math.floor(p.getX()), (int) Math.floor(p.getY()), (int) Math.floor(p.getZ())));
        }
        return actual != null && matchesNamespacedCsv(actual, arg);
    }

    private boolean matchesCause(EvalContext ctx, String arg) {
        if (arg == null || arg.isBlank()) return false;
        Object raw = ctx.rawVariable("cause");
        String actual = raw instanceof DamageCause c ? RegistryKeys.damageCause(c)
                : raw instanceof String s ? s : ctx.variable("cause");
        if (actual == null || actual.isBlank()) return false;
        for (String token : arg.split("[,;]")) {
            String expected = token.trim();
            if ("*".equals(expected) || "all".equalsIgnoreCase(expected) || actual.equalsIgnoreCase(expected)) {
                return true;
            }
        }
        return false;
    }

    private boolean matchesDamageType(EvalContext ctx, String arg) {
        if (arg == null || arg.isBlank()) return false;
        Object raw = ctx.rawVariable("damage_type");
        String actual = raw instanceof DamageType dt ? RegistryKeys.keyed(dt)
                : raw instanceof String s ? s : ctx.variable("damage_type");
        return actual != null && !actual.isBlank() && matchesNamespacedCsv(actual, arg);
    }

    private boolean matchesEnchants(EvalContext ctx, String arg) {
        if (arg == null || arg.isBlank()) return false;
        Object raw = ctx.rawVariable("enchants");
        if (raw instanceof Map<?, ?> map) {
            for (Object key : map.keySet()) {
                String actual = key instanceof Enchantment e ? RegistryKeys.enchantment(e)
                        : key instanceof org.bukkit.Keyed k ? RegistryKeys.keyed(k)
                        : key != null ? key.toString() : null;
                if (actual != null && matchesNamespacedCsv(actual, arg)) return true;
            }
            return false;
        }
        if (raw instanceof Enchantment e) return matchesNamespacedCsv(RegistryKeys.enchantment(e), arg);
        String csv = ctx.variable("enchants");
        if (csv == null || csv.isBlank()) return false;
        for (String item : csv.split(",")) {
            String trimmed = item.trim();
            if (!trimmed.isEmpty() && matchesNamespacedCsv(trimmed, arg)) return true;
        }
        return false;
    }

    private void safe(String id, String category, BiPredicate<EvalContext, String> check, ParamSpec... params) {
        registry.registerIdempotent(ConditionType.of(ActionKeys.aether(id), category, (ctx, value) -> {
            try { return check.test(ctx, value); }
            catch (IllegalArgumentException | ArithmeticException error) { return false; }
        }, params));
    }

    private void player(String id, String category, BiPredicate<Player, String> check, ParamSpec... params) {
        safe(id, category, (ctx, value) -> ctx.player() != null && check.test(ctx.player(), value), params);
    }
}
