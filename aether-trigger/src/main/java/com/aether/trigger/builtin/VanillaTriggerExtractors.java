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
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.function.Function;

/**
 * Reusable stateless {@link FactExtractor} implementations and coordinate/biome/enchantment
 * formatters shared across {@link VanillaTriggerChannels}.
 */
final class VanillaTriggerExtractors {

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

    private VanillaTriggerExtractors() {}

    record BlockExtractor<E>(
            Function<E, Block> blockFn,
            Function<E, @Nullable ItemStack> toolFn,
            @Nullable PlacedBlockTracker placed
    ) implements FactExtractor<E> {
        private @Nullable ItemStack tool(E event, MutableSignal signal) {
            if (signal.hasCachedTool()) return signal.cachedTool();
            return signal.cacheTool(toolFn.apply(event));
        }

        private boolean isMature(Block block, MutableSignal signal) {
            int state = signal.triState(MutableSignal.FLAG_IS_MATURE);
            if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
            boolean mature = block.getBlockData() instanceof Ageable crop && crop.getAge() == crop.getMaximumAge();
            return signal.cacheTriState(MutableSignal.FLAG_IS_MATURE, mature);
        }

        private boolean hasSilkTouch(E event, MutableSignal signal) {
            int state = signal.triState(MutableSignal.FLAG_SILK_TOUCH);
            if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
            ItemStack stack = tool(event, signal);
            boolean silk = stack != null && !stack.isEmpty() && stack.getEnchantmentLevel(Enchantment.SILK_TOUCH) > 0;
            return signal.cacheTriState(MutableSignal.FLAG_SILK_TOUCH, silk);
        }

        private int fortune(E event, MutableSignal signal) {
            ItemStack stack = tool(event, signal);
            return stack != null && !stack.isEmpty() ? stack.getEnchantmentLevel(Enchantment.FORTUNE) : 0;
        }

        private int age(Block block) {
            return block.getBlockData() instanceof Ageable crop ? crop.getAge() : 0;
        }

        @Override
        public @Nullable Object raw(E event, MutableSignal signal, String key) {
            Block block = blockFn.apply(event);
            return switch (key) {
                case "block" -> block.getType();
                case "tool" -> itemFact(tool(event, signal));
                case "biome" -> cachedBlockBiome(block, signal);
                case "player_placed" -> cachedPlaced(placed, block, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "is_mature" -> isMature(block, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "age" -> age(block);
                case "silk_touch" -> hasSilkTouch(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "fortune" -> fortune(event, signal);
                default -> blockLocRaw(block, key);
            };
        }

        @Override
        public double numeric(E event, MutableSignal signal, String key) {
            return switch (key) {
                case "age" -> age(blockFn.apply(event));
                case "fortune" -> fortune(event, signal);
                default -> blockCoord(blockFn.apply(event), key);
            };
        }

        @Override
        public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
            return switch (key) {
                case "player_placed" -> cachedPlaced(placed, blockFn.apply(event), signal) ? Boolean.TRUE : Boolean.FALSE;
                case "is_mature" -> isMature(blockFn.apply(event), signal) ? Boolean.TRUE : Boolean.FALSE;
                case "silk_touch" -> hasSilkTouch(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                default -> null;
            };
        }

        @Override
        public @Nullable String string(E event, MutableSignal signal, String key) {
            Block block = blockFn.apply(event);
            String loc = blockLocString(block, key);
            if (loc != null) return loc;
            return switch (key) {
                case "player_placed" -> cachedPlaced(placed, block, signal) ? "true" : "false";
                case "is_mature" -> isMature(block, signal) ? "true" : "false";
                case "silk_touch" -> hasSilkTouch(event, signal) ? "true" : "false";
                case "age" -> Integer.toString(age(block));
                case "fortune" -> Integer.toString(fortune(event, signal));
                default -> RegistryKeys.format(raw(event, signal, key));
            };
        }

        @Override
        public Set<String> keys() {
            return BLOCK_KEYS;
        }
    }

    record CombatExtractor<E>(
            Function<E, Entity> victimFn,
            Function<E, EntityDamageEvent.@Nullable DamageCause> causeFn
    ) implements FactExtractor<E> {
        private boolean isSpawner(Entity victim, MutableSignal signal) {
            int state = signal.triState(MutableSignal.FLAG_SPAWNER_MOB);
            if (state != MutableSignal.TRI_UNSET) return state == MutableSignal.TRI_TRUE;
            return signal.cacheTriState(MutableSignal.FLAG_SPAWNER_MOB, SpawnerEntityTracker.isSpawnerMob(victim));
        }

        private Object weapon(MutableSignal signal) {
            Player actor = signal.actor();
            if (actor == null || (Bukkit.getServer() != null && !Bukkit.isOwnedByCurrentRegion(actor))) {
                return "";
            }
            if (!signal.hasCachedTool()) {
                signal.cacheTool(actor.getInventory().getItemInMainHand());
            }
            return itemFact(signal.cachedTool());
        }

        @Override
        public @Nullable Object raw(E event, MutableSignal signal, String key) {
            Entity victim = victimFn.apply(event);
            return switch (key) {
                case "entity" -> victim.getType();
                case "weapon" -> weapon(signal);
                case "is_boss" -> victim instanceof Boss ? Boolean.TRUE : Boolean.FALSE;
                case "spawner_mob" -> isSpawner(victim, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "spawn_reason" -> {
                    var reason = victim.getEntitySpawnReason();
                    yield reason == null ? "UNKNOWN" : reason;
                }
                case "is_player" -> victim instanceof Player ? Boolean.TRUE : Boolean.FALSE;
                case "victim" -> victim.getUniqueId().toString();
                case "cause" -> {
                    var cause = causeFn.apply(event);
                    yield cause == null ? "unknown" : cause;
                }
                case "biome" -> cachedEntityBiome(victim, signal);
                default -> actorLocRaw(victim, key);
            };
        }

        @Override
        public double numeric(E event, MutableSignal signal, String key) {
            return entityCoord(victimFn.apply(event), key);
        }

        @Override
        public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
            Entity victim = victimFn.apply(event);
            return switch (key) {
                case "is_boss" -> victim instanceof Boss ? Boolean.TRUE : Boolean.FALSE;
                case "spawner_mob" -> isSpawner(victim, signal) ? Boolean.TRUE : Boolean.FALSE;
                case "is_player" -> victim instanceof Player ? Boolean.TRUE : Boolean.FALSE;
                default -> null;
            };
        }

        @Override
        public @Nullable String string(E event, MutableSignal signal, String key) {
            Entity victim = victimFn.apply(event);
            String loc = actorLocString(victim, key);
            if (loc != null) return loc;
            return switch (key) {
                case "is_boss" -> victim instanceof Boss ? "true" : "false";
                case "spawner_mob" -> isSpawner(victim, signal) ? "true" : "false";
                case "is_player" -> victim instanceof Player ? "true" : "false";
                default -> RegistryKeys.format(raw(event, signal, key));
            };
        }

        @Override
        public Set<String> keys() {
            return COMBAT_KEYS;
        }
    }

    @FunctionalInterface
    interface ItemGetter<E> {
        @Nullable ItemStack get(E event, MutableSignal signal);
    }

    static <E> FactExtractor<E> potionExtractor(
            ItemGetter<E> itemFn,
            @Nullable Function<E, Entity> entityFn,
            @Nullable Function<E, Block> blockFn
    ) {
        return new FactExtractor<>() {
            @Override
            public @Nullable ItemStack item(E event, MutableSignal signal) {
                if (signal.hasCachedItem()) return signal.cachedItem();
                return signal.cacheItem(itemFn.get(event, signal));
            }

            private @Nullable PotionType basePotion(E event, MutableSignal signal) {
                ItemStack stack = item(event, signal);
                if (stack == null || !stack.hasItemMeta()) return null;
                return stack.getItemMeta() instanceof PotionMeta pm ? pm.getBasePotionType() : null;
            }

            private boolean isSplash(E event, MutableSignal signal) {
                ItemStack stack = item(event, signal);
                if (stack == null) return false;
                Material type = stack.getType();
                return type == Material.SPLASH_POTION || type == Material.LINGERING_POTION;
            }

            private boolean hasPotionPrefix(E event, MutableSignal signal, String prefix) {
                PotionType base = basePotion(event, signal);
                if (base == null) return false;
                String key = RegistryKeys.potionType(base);
                int colon = key.indexOf(':');
                return key.regionMatches(colon + 1, prefix, 0, prefix.length());
            }

            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                return switch (key) {
                    case "item" -> itemFact(item(event, signal));
                    case "potion_type" -> {
                        PotionType base = basePotion(event, signal);
                        yield base != null ? base : "";
                    }
                    case "upgraded" -> hasPotionPrefix(event, signal, "strong_") ? Boolean.TRUE : Boolean.FALSE;
                    case "extended" -> hasPotionPrefix(event, signal, "long_") ? Boolean.TRUE : Boolean.FALSE;
                    case "splash" -> isSplash(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                    default -> blockFn != null ? blockLocRaw(blockFn.apply(event), key)
                            : actorLocRaw(entityFn != null ? entityFn.apply(event) : signal.actor(), key);
                };
            }

            @Override
            public @Nullable Boolean bool(E event, MutableSignal signal, String key) {
                return switch (key) {
                    case "upgraded" -> hasPotionPrefix(event, signal, "strong_") ? Boolean.TRUE : Boolean.FALSE;
                    case "extended" -> hasPotionPrefix(event, signal, "long_") ? Boolean.TRUE : Boolean.FALSE;
                    case "splash" -> isSplash(event, signal) ? Boolean.TRUE : Boolean.FALSE;
                    default -> null;
                };
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return blockFn != null ? blockCoord(blockFn.apply(event), key)
                        : entityCoord(entityFn != null ? entityFn.apply(event) : signal.actor(), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                String loc = blockFn != null ? blockLocString(blockFn.apply(event), key)
                        : actorLocString(entityFn != null ? entityFn.apply(event) : signal.actor(), key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return POTION_ITEM_KEYS;
            }
        };
    }

    static <E> FactExtractor<E> entityExtractor(Function<E, Entity> entityFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                return "entity".equals(key) ? entity.getType() : actorLocRaw(entity, key);
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return entityCoord(entityFn.apply(event), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                return "entity".equals(key) ? RegistryKeys.entityType(entity.getType()) : actorLocString(entity, key);
            }

            @Override
            public Set<String> keys() {
                return ENTITY_KEYS;
            }
        };
    }

    static <E> FactExtractor<E> entityItemExtractor(Function<E, Entity> entityFn, Function<E, @Nullable ItemStack> itemFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable ItemStack item(E event, MutableSignal signal) {
                return itemFn.apply(event);
            }

            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                return switch (key) {
                    case "entity" -> entity.getType();
                    case "item" -> itemFact(itemFn.apply(event));
                    default -> actorLocRaw(entity, key);
                };
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return entityCoord(entityFn.apply(event), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                Entity entity = entityFn.apply(event);
                String loc = actorLocString(entity, key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return ENTITY_ITEM_KEYS;
            }
        };
    }

    static <E> FactExtractor<E> itemExtractor(Function<E, @Nullable ItemStack> itemFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable ItemStack item(E event, MutableSignal signal) {
                return itemFn.apply(event);
            }

            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                return switch (key) {
                    case "item" -> itemFact(itemFn.apply(event));
                    case "amount" -> (int) signal.amount();
                    default -> actorLocRaw(signal.actor(), key);
                };
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return "amount".equals(key) ? signal.amount() : entityCoord(signal.actor(), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                if ("amount".equals(key)) return Integer.toString((int) signal.amount());
                String loc = actorLocString(signal.actor(), key);
                return loc != null ? loc : RegistryKeys.format(raw(event, signal, key));
            }

            @Override
            public Set<String> keys() {
                return ITEM_KEYS;
            }
        };
    }

    static <E> FactExtractor<E> simpleBlockExtractor(Function<E, Block> blockFn) {
        return new FactExtractor<>() {
            @Override
            public @Nullable Object raw(E event, MutableSignal signal, String key) {
                Block block = blockFn.apply(event);
                return "block".equals(key) ? block.getType() : blockLocRaw(block, key);
            }

            @Override
            public double numeric(E event, MutableSignal signal, String key) {
                return blockCoord(blockFn.apply(event), key);
            }

            @Override
            public @Nullable String string(E event, MutableSignal signal, String key) {
                Block block = blockFn.apply(event);
                return "block".equals(key) ? RegistryKeys.material(block.getType()) : blockLocString(block, key);
            }

            @Override
            public Set<String> keys() {
                return SIMPLE_BLOCK_KEYS;
            }
        };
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
                (int) Math.floor(entity.getX()),
                (int) Math.floor(entity.getY()),
                (int) Math.floor(entity.getZ())));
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
        for (int level : enchants.values()) {
            if (level > max) max = level;
        }
        return max;
    }

    static String formatEnchantKeys(Map<Enchantment, Integer> enchants) {
        if (enchants.isEmpty()) return "";
        if (enchants.size() == 1) {
            return RegistryKeys.enchantment(enchants.keySet().iterator().next());
        }
        List<String> list = new ArrayList<>(enchants.size());
        for (Enchantment ench : enchants.keySet()) {
            list.add(RegistryKeys.enchantment(ench));
        }
        Collections.sort(list);
        return String.join(",", list);
    }

    static String formatEnchantLevels(Map<Enchantment, Integer> enchants) {
        if (enchants.isEmpty()) return "";
        List<String> list = new ArrayList<>(enchants.size());
        for (var entry : enchants.entrySet()) {
            list.add(RegistryKeys.enchantment(entry.getKey()) + "=" + entry.getValue());
        }
        Collections.sort(list);
        return String.join(",", list);
    }

    static String stripSlash(String message) {
        return !message.isEmpty() && message.charAt(0) == '/' ? message.substring(1) : message;
    }

    static String mainCommand(String message) {
        String stripped = stripSlash(message).trim();
        int space = stripped.indexOf(' ');
        String head = space < 0 ? stripped : stripped.substring(0, space);
        return head.toLowerCase(Locale.ROOT);
    }
}
