package com.aether.trigger.builtin;

import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.filter.PlacedBlockTracker;
import com.aether.trigger.filter.SpawnerEntityTracker;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.block.Block;
import org.bukkit.block.data.Ageable;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.Boss;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.entity.EntityDamageEvent;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.ToDoubleBiFunction;

/**
 * Map-driven stateless {@link FactExtractor} builders and location/enchantment helpers shared
 * across all vanilla trigger domain channels (zero large string switches).
 */
final class VanillaTriggerExtractors {

    static final Set<String> LOC_KEYS = Set.of("world", "x", "y", "z");
    static final Set<String> BLOCK_KEYS = Set.of(
            "block", "tool", "world", "biome", "player_placed", "x", "y", "z",
            "is_mature", "age", "silk_touch", "fortune");
    static final Set<String> SIMPLE_BLOCK_KEYS = Set.of("block", "world", "x", "y", "z");
    static final Set<String> COMBAT_KEYS = Set.of(
            "entity", "weapon", "is_boss", "spawner_mob", "spawn_reason", "is_player",
            "victim", "cause", "world", "biome", "x", "y", "z");
    static final Set<String> ENTITY_KEYS = Set.of("entity", "world", "x", "y", "z");
    static final Set<String> ITEM_KEYS = Set.of("item", "amount", "world", "x", "y", "z");
    static final Set<String> POTION_ITEM_KEYS = Set.of(
            "item", "potion_type", "upgraded", "extended", "splash", "world", "x", "y", "z");
    static final Set<String> ENTITY_ITEM_KEYS = Set.of("entity", "item", "world", "x", "y", "z");

    @FunctionalInterface
    interface FactAccessor<E> {
        @Nullable Object read(E event, MutableSignal signal);
    }

    @FunctionalInterface
    interface ItemGetter<E> {
        @Nullable ItemStack get(E event, MutableSignal signal);
    }

    private VanillaTriggerExtractors() {}

    static final class MapFactExtractor<E> implements FactExtractor<E> {
        private final Set<String> keys;
        private final @Nullable ItemGetter<E> itemFn;
        private final Map<String, FactAccessor<E>> rawMap;
        private final Map<String, ToDoubleBiFunction<E, MutableSignal>> numMap;
        private final Map<String, BiFunction<E, MutableSignal, @Nullable Boolean>> boolMap;
        private final Map<String, BiFunction<E, MutableSignal, @Nullable String>> strMap;
        private final @Nullable Function<E, @Nullable Entity> actorFallback;
        private final @Nullable Function<E, @Nullable Block> blockFallback;

        private MapFactExtractor(Builder<E> b) {
            this.keys = Set.copyOf(b.keys);
            this.itemFn = b.itemFn;
            this.rawMap = Map.copyOf(b.rawMap);
            this.numMap = Map.copyOf(b.numMap);
            this.boolMap = Map.copyOf(b.boolMap);
            this.strMap = Map.copyOf(b.strMap);
            this.actorFallback = b.actorFallback;
            this.blockFallback = b.blockFallback;
        }

        static <E> Builder<E> builder(Set<String> keys) { return new Builder<>(keys); }

        @Override public @Nullable ItemStack item(E event, MutableSignal signal) {
            return itemFn == null ? null : itemFn.get(event, signal);
        }

        @Override public @Nullable Object raw(E event, MutableSignal signal, String key) {
            var fn = rawMap.get(key);
            if (fn != null) return fn.read(event, signal);
            if (blockFallback != null) { Block b = blockFallback.apply(event); return b == null ? null : blockLocRaw(b, key); }
            if (actorFallback != null) return actorLocRaw(actorFallback.apply(event), key);
            return actorLocRaw(signal.actor(), key);
        }

        @Override public double numeric(E event, MutableSignal signal, String key) {
            var fn = numMap.get(key);
            if (fn != null) return fn.applyAsDouble(event, signal);
            if (blockFallback != null) { Block b = blockFallback.apply(event); return b == null ? Double.NaN : blockCoord(b, key); }
            if (actorFallback != null) return entityCoord(actorFallback.apply(event), key);
            return entityCoord(signal.actor(), key);
        }

        @Override public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
            var fn = boolMap.get(key);
            return fn == null ? null : fn.apply(event, signal);
        }

        @Override public @Nullable String string(E event, MutableSignal signal, String key) {
            var fn = strMap.get(key);
            if (fn != null) return fn.apply(event, signal);
            String loc = blockFallback != null
                    ? (blockFallback.apply(event) == null ? null : blockLocString(blockFallback.apply(event), key))
                    : actorLocString(actorFallback != null ? actorFallback.apply(event) : signal.actor(), key);
            return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
        }

        @Override public Set<String> keys() { return keys; }

        static final class Builder<E> {
            private final Set<String> keys;
            private @Nullable ItemGetter<E> itemFn;
            private final Map<String, FactAccessor<E>> rawMap = new LinkedHashMap<>();
            private final Map<String, ToDoubleBiFunction<E, MutableSignal>> numMap = new LinkedHashMap<>();
            private final Map<String, BiFunction<E, MutableSignal, @Nullable Boolean>> boolMap = new LinkedHashMap<>();
            private final Map<String, BiFunction<E, MutableSignal, @Nullable String>> strMap = new LinkedHashMap<>();
            private @Nullable Function<E, @Nullable Entity> actorFallback;
            private @Nullable Function<E, @Nullable Block> blockFallback;

            private Builder(Set<String> keys) { this.keys = keys; }

            Builder<E> item(ItemGetter<E> fn) { this.itemFn = fn; return this; }
            Builder<E> actorLoc(Function<E, @Nullable Entity> fn) { this.actorFallback = fn; return this; }
            Builder<E> blockLoc(Function<E, @Nullable Block> fn) { this.blockFallback = fn; return this; }
            Builder<E> raw(String key, FactAccessor<E> fn) { rawMap.put(key, fn); return this; }
            Builder<E> num(String key, ToDoubleBiFunction<E, MutableSignal> fn) { numMap.put(key, fn); return this; }
            Builder<E> bool(String key, BiFunction<E, MutableSignal, @Nullable Boolean> fn) {
                boolMap.put(key, fn);
                rawMap.putIfAbsent(key, fn::apply);
                strMap.putIfAbsent(key, (e, s) -> Boolean.TRUE.equals(fn.apply(e, s)) ? "true" : "false");
                return this;
            }
            Builder<E> str(String key, BiFunction<E, MutableSignal, @Nullable String> fn) { strMap.put(key, fn); return this; }
            Builder<E> intFact(String key, ToDoubleBiFunction<E, MutableSignal> fn) {
                rawMap.put(key, (e, s) -> (int) fn.applyAsDouble(e, s));
                numMap.put(key, fn);
                strMap.put(key, (e, s) -> Integer.toString((int) fn.applyAsDouble(e, s)));
                return this;
            }
            MapFactExtractor<E> build() { return new MapFactExtractor<>(this); }
        }
    }

    static final FactExtractor<Object> ACTOR_LOCATION = MapFactExtractor.<Object>builder(LOC_KEYS).build();

    static <E> FactExtractor<E> blockExtractor(
            Function<E, Block> blockFn,
            Function<E, @Nullable ItemStack> toolFn,
            @Nullable PlacedBlockTracker placed
    ) {
        ItemGetter<E> cachedTool = (e, s) -> s.hasCachedTool() ? s.cachedTool() : s.cacheTool(toolFn.apply(e));
        BiFunction<E, MutableSignal, Boolean> isMature = (e, s) -> {
            int st = s.triState(MutableSignal.FLAG_IS_MATURE);
            if (st != MutableSignal.TRI_UNSET) return st == MutableSignal.TRI_TRUE;
            Block b = blockFn.apply(e);
            return s.cacheTriState(MutableSignal.FLAG_IS_MATURE, b.getBlockData() instanceof Ageable c && c.getAge() == c.getMaximumAge());
        };
        BiFunction<E, MutableSignal, Boolean> hasSilk = (e, s) -> {
            int st = s.triState(MutableSignal.FLAG_SILK_TOUCH);
            if (st != MutableSignal.TRI_UNSET) return st == MutableSignal.TRI_TRUE;
            ItemStack t = cachedTool.get(e, s);
            return s.cacheTriState(MutableSignal.FLAG_SILK_TOUCH, t != null && !t.isEmpty() && t.getEnchantmentLevel(Enchantment.SILK_TOUCH) > 0);
        };
        return MapFactExtractor.<E>builder(BLOCK_KEYS)
                .blockLoc(blockFn)
                .raw("block", (e, _) -> blockFn.apply(e).getType())
                .raw("tool", (e, s) -> itemFact(cachedTool.get(e, s)))
                .raw("biome", (e, s) -> cachedBlockBiome(blockFn.apply(e), s))
                .bool("player_placed", (e, s) -> cachedPlaced(placed, blockFn.apply(e), s))
                .bool("is_mature", isMature)
                .bool("silk_touch", hasSilk)
                .intFact("age", (e, _) -> blockFn.apply(e).getBlockData() instanceof Ageable c ? c.getAge() : 0)
                .intFact("fortune", (e, s) -> {
                    ItemStack t = cachedTool.get(e, s);
                    return t != null && !t.isEmpty() ? t.getEnchantmentLevel(Enchantment.FORTUNE) : 0;
                })
                .build();
    }

    static <E> FactExtractor<E> combatExtractor(
            Function<E, Entity> victimFn,
            Function<E, EntityDamageEvent.@Nullable DamageCause> causeFn
    ) {
        BiFunction<E, MutableSignal, Boolean> isSpawner = (e, s) -> {
            int st = s.triState(MutableSignal.FLAG_SPAWNER_MOB);
            if (st != MutableSignal.TRI_UNSET) return st == MutableSignal.TRI_TRUE;
            return s.cacheTriState(MutableSignal.FLAG_SPAWNER_MOB, SpawnerEntityTracker.isSpawnerMob(victimFn.apply(e)));
        };
        return MapFactExtractor.<E>builder(COMBAT_KEYS)
                .actorLoc(victimFn)
                .raw("entity", (e, _) -> victimFn.apply(e).getType())
                .raw("weapon", (_, s) -> {
                    Player actor = s.actor();
                    if (actor == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor))) return "";
                    if (!s.hasCachedTool()) s.cacheTool(actor.getInventory().getItemInMainHand());
                    return itemFact(s.cachedTool());
                })
                .bool("is_boss", (e, _) -> victimFn.apply(e) instanceof Boss)
                .bool("spawner_mob", isSpawner)
                .bool("is_player", (e, _) -> victimFn.apply(e) instanceof Player)
                .raw("spawn_reason", (e, _) -> {
                    var reason = victimFn.apply(e).getEntitySpawnReason();
                    return reason == null ? "UNKNOWN" : reason;
                })
                .raw("victim", (e, _) -> victimFn.apply(e).getUniqueId().toString())
                .raw("cause", (e, _) -> {
                    var cause = causeFn.apply(e);
                    return cause == null ? "unknown" : cause;
                })
                .raw("biome", (e, s) -> cachedEntityBiome(victimFn.apply(e), s))
                .build();
    }

    static <E> FactExtractor<E> potionExtractor(
            ItemGetter<E> itemFn,
            @Nullable Function<E, Entity> entityFn,
            @Nullable Function<E, Block> blockFn
    ) {
        ItemGetter<E> cachedItem = (e, s) -> s.hasCachedItem() ? s.cachedItem() : s.cacheItem(itemFn.get(e, s));
        BiFunction<E, MutableSignal, @Nullable PotionType> basePotion = (e, s) -> {
            ItemStack st = cachedItem.get(e, s);
            return st != null && st.hasItemMeta() && st.getItemMeta() instanceof PotionMeta pm ? pm.getBasePotionType() : null;
        };
        var b = MapFactExtractor.<E>builder(POTION_ITEM_KEYS).item(cachedItem);
        if (blockFn != null) b.blockLoc(blockFn);
        else if (entityFn != null) b.actorLoc(entityFn);
        return b.raw("item", (e, s) -> itemFact(cachedItem.get(e, s)))
                .raw("potion_type", (e, s) -> { PotionType pt = basePotion.apply(e, s); return pt != null ? pt : ""; })
                .bool("upgraded", (e, s) -> hasPotionPrefix(basePotion.apply(e, s), "strong_"))
                .bool("extended", (e, s) -> hasPotionPrefix(basePotion.apply(e, s), "long_"))
                .bool("splash", (e, s) -> {
                    ItemStack st = cachedItem.get(e, s);
                    return st != null && (st.getType() == Material.SPLASH_POTION || st.getType() == Material.LINGERING_POTION);
                })
                .build();
    }

    private static boolean hasPotionPrefix(@Nullable PotionType base, String prefix) {
        if (base == null) return false;
        String key = RegistryKeys.potionType(base);
        return key.regionMatches(key.indexOf(':') + 1, prefix, 0, prefix.length());
    }

    static <E> FactExtractor<E> entityExtractor(Function<E, Entity> entityFn) {
        return MapFactExtractor.<E>builder(ENTITY_KEYS)
                .actorLoc(entityFn)
                .raw("entity", (e, _) -> entityFn.apply(e).getType())
                .str("entity", (e, _) -> RegistryKeys.entityType(entityFn.apply(e).getType()))
                .build();
    }

    static <E> FactExtractor<E> entityItemExtractor(Function<E, Entity> entityFn, Function<E, @Nullable ItemStack> itemFn) {
        return MapFactExtractor.<E>builder(ENTITY_ITEM_KEYS)
                .actorLoc(entityFn)
                .item((e, _) -> itemFn.apply(e))
                .raw("entity", (e, _) -> entityFn.apply(e).getType())
                .raw("item", (e, _) -> itemFact(itemFn.apply(e)))
                .build();
    }

    static <E> FactExtractor<E> itemExtractor(Function<E, @Nullable ItemStack> itemFn) {
        return MapFactExtractor.<E>builder(ITEM_KEYS)
                .item((e, _) -> itemFn.apply(e))
                .raw("item", (e, _) -> itemFact(itemFn.apply(e)))
                .intFact("amount", (_, s) -> s.amount())
                .build();
    }

    static <E> FactExtractor<E> simpleBlockExtractor(Function<E, Block> blockFn) {
        return MapFactExtractor.<E>builder(SIMPLE_BLOCK_KEYS)
                .blockLoc(blockFn)
                .raw("block", (e, _) -> blockFn.apply(e).getType())
                .str("block", (e, _) -> RegistryKeys.material(blockFn.apply(e).getType()))
                .build();
    }

    static boolean cachedPlaced(@Nullable PlacedBlockTracker placed, Block block, MutableSignal signal) {
        if (placed == null) return false;
        int state = signal.triState(MutableSignal.FLAG_PLAYER_PLACED);
        if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
        return signal.cacheTriState(MutableSignal.FLAG_PLAYER_PLACED, placed.isPlayerPlaced(block));
    }

    static Biome cachedBlockBiome(Block block, MutableSignal signal) {
        if (signal.hasCachedBiome()) return signal.cachedBiome();
        return signal.cacheBiome(block.getWorld().getBiome(block.getX(), block.getY(), block.getZ()));
    }

    static Biome cachedEntityBiome(Entity entity, MutableSignal signal) {
        if (signal.hasCachedBiome()) return signal.cachedBiome();
        World world = entity.getWorld();
        return signal.cacheBiome(world.getBiome(
                (int) Math.floor(entity.getX()), (int) Math.floor(entity.getY()), (int) Math.floor(entity.getZ())));
    }

    static Object itemFact(@Nullable ItemStack stack) {
        if (stack == null || stack.isEmpty()) return Material.AIR;
        return stack.hasItemMeta() ? ItemMatcher.itemId(stack) : stack.getType();
    }

    static @Nullable Object blockLocRaw(Block block, String key) {
        return switch (key) {
            case "world" -> block.getWorld();
            case "x" -> block.getX();
            case "y" -> block.getY();
            case "z" -> block.getZ();
            default -> null;
        };
    }

    static double blockCoord(Block block, String key) {
        return switch (key) {
            case "x" -> block.getX();
            case "y" -> block.getY();
            case "z" -> block.getZ();
            default -> Double.NaN;
        };
    }

    static @Nullable String blockLocString(Block block, String key) {
        return switch (key) {
            case "world" -> block.getWorld().getName();
            case "x" -> Integer.toString(block.getX());
            case "y" -> Integer.toString(block.getY());
            case "z" -> Integer.toString(block.getZ());
            default -> null;
        };
    }

    static @Nullable Object actorLocRaw(@Nullable Entity entity, String key) {
        if (entity == null) return null;
        return switch (key) {
            case "world" -> entity.getWorld();
            case "x" -> (int) Math.floor(entity.getX());
            case "y" -> (int) Math.floor(entity.getY());
            case "z" -> (int) Math.floor(entity.getZ());
            default -> null;
        };
    }

    static double entityCoord(@Nullable Entity entity, String key) {
        if (entity == null) return Double.NaN;
        return switch (key) {
            case "x" -> entity.getX();
            case "y" -> entity.getY();
            case "z" -> entity.getZ();
            default -> Double.NaN;
        };
    }

    static @Nullable String actorLocString(@Nullable Entity entity, String key) {
        if (entity == null) return null;
        return switch (key) {
            case "world" -> entity.getWorld().getName();
            case "x" -> Integer.toString((int) Math.floor(entity.getX()));
            case "y" -> Integer.toString((int) Math.floor(entity.getY()));
            case "z" -> Integer.toString((int) Math.floor(entity.getZ()));
            default -> null;
        };
    }

    static int maxEnchantLevel(Map<Enchantment, Integer> enchants) {
        int max = 0;
        for (int level : enchants.values()) if (level > max) max = level;
        return max;
    }

    static String formatEnchantKeys(Map<Enchantment, Integer> enchants) {
        if (enchants.isEmpty()) return "";
        if (enchants.size() == 1) return RegistryKeys.enchantment(enchants.keySet().iterator().next());
        List<String> list = new ArrayList<>(enchants.size());
        for (Enchantment ench : enchants.keySet()) list.add(RegistryKeys.enchantment(ench));
        Collections.sort(list);
        return String.join(",", list);
    }

    static String formatEnchantLevels(Map<Enchantment, Integer> enchants) {
        if (enchants.isEmpty()) return "";
        List<String> list = new ArrayList<>(enchants.size());
        for (var entry : enchants.entrySet()) list.add(RegistryKeys.enchantment(entry.getKey()) + "=" + entry.getValue());
        Collections.sort(list);
        return String.join(",", list);
    }

    static String stripSlash(String message) {
        return !message.isEmpty() && message.charAt(0) == '/' ? message.substring(1) : message;
    }

    static String mainCommand(String message) {
        String stripped = stripSlash(message).trim();
        int space = stripped.indexOf(' ');
        return (space < 0 ? stripped : stripped.substring(0, space)).toLowerCase(Locale.ROOT);
    }
}
