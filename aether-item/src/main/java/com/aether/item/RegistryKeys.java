package com.aether.item;

import org.bukkit.Keyed;
import org.bukkit.Material;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.inventory.ItemStack;
import org.bukkit.potion.PotionType;
import org.jetbrains.annotations.Nullable;

import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Pre-cached canonical lowercase registry key and enum formatting tables to avoid repeated
 * {@code NamespacedKey.toString()} and {@code String.toLowerCase(Locale.ROOT)} allocations on hot paths.
 */
public final class RegistryKeys {

    private static final ConcurrentHashMap<Keyed, String> BIOMES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Keyed, String> DAMAGE_TYPES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Keyed, String> ENCHANTMENTS = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Keyed, String> POTION_TYPES = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Keyed, String> OTHER_KEYED = new ConcurrentHashMap<>();
    private static final ConcurrentHashMap<Enum<?>, String> OTHER_ENUMS = new ConcurrentHashMap<>();

    private RegistryKeys() {}

    private static final class MaterialHolder {
        static final String[] KEYS = initKeyedEnum(Material.values());
    }

    private static final class EntityTypeHolder {
        static final String[] KEYS = initKeyedEnum(EntityType.values());
    }

    private static final class DamageCauseHolder {
        static final String[] NAMES = initEnumNames(DamageCause.values());
    }

    private static final class StatisticHolder {
        static final String[] KEYS = initKeyedEnum(Statistic.values());
        static final String[] NAMES = initEnumNames(Statistic.values());
    }

    private static <E extends Enum<E> & Keyed> String[] initKeyedEnum(E[] values) {
        String[] table = new String[values.length];
        for (E value : values) {
            String key;
            try {
                key = value.getKey().toString().toLowerCase(Locale.ROOT);
            } catch (IllegalArgumentException legacyOrUnknown) {
                key = "minecraft:" + value.name().toLowerCase(Locale.ROOT);
            }
            table[value.ordinal()] = key;
        }
        return table;
    }

    private static <E extends Enum<E>> String[] initEnumNames(E[] values) {
        String[] table = new String[values.length];
        for (E value : values) {
            table[value.ordinal()] = value.name().toLowerCase(Locale.ROOT);
        }
        return table;
    }

    public static String material(Material material) {
        return MaterialHolder.KEYS[material.ordinal()];
    }

    public static String entityType(EntityType entityType) {
        return EntityTypeHolder.KEYS[entityType.ordinal()];
    }

    public static String damageCause(DamageCause cause) {
        return DamageCauseHolder.NAMES[cause.ordinal()];
    }

    public static String statistic(Statistic statistic) {
        return StatisticHolder.KEYS[statistic.ordinal()];
    }

    public static String statisticName(Statistic statistic) {
        return StatisticHolder.NAMES[statistic.ordinal()];
    }

    public static String biome(Biome biome) {
        return lookup(BIOMES, biome);
    }

    public static String damageType(DamageType damageType) {
        return lookup(DAMAGE_TYPES, damageType);
    }

    public static String enchantment(Enchantment enchantment) {
        return lookup(ENCHANTMENTS, enchantment);
    }

    public static String potionType(PotionType potionType) {
        return lookup(POTION_TYPES, potionType);
    }

    public static String keyed(Keyed keyed) {
        return switch (keyed) {
            case Material m -> material(m);
            case EntityType e -> entityType(e);
            case Statistic s -> statistic(s);
            case Biome b -> biome(b);
            case DamageType d -> damageType(d);
            case Enchantment e -> enchantment(e);
            case PotionType p -> potionType(p);
            default -> lookup(OTHER_KEYED, keyed);
        };
    }

    private static String lookup(ConcurrentHashMap<Keyed, String> cache, Keyed keyed) {
        String cached = cache.get(keyed);
        if (cached != null) return cached;
        String resolved = keyed.getKey().toString().toLowerCase(Locale.ROOT);
        String existing = cache.putIfAbsent(keyed, resolved);
        return existing != null ? existing : resolved;
    }

    public static String enumName(Enum<?> value) {
        if (value instanceof DamageCause cause) return damageCause(cause);
        if (value instanceof Statistic stat) return statisticName(stat);
        String cached = OTHER_ENUMS.get(value);
        if (cached != null) return cached;
        String resolved = value.name().toLowerCase(Locale.ROOT);
        String existing = OTHER_ENUMS.putIfAbsent(value, resolved);
        return existing != null ? existing : resolved;
    }

    public static @Nullable String format(@Nullable Object value) {
        return switch (value) {
            case null -> null;
            case String s -> s;
            case Boolean b -> b ? "true" : "false";
            case Material m -> material(m);
            case EntityType e -> entityType(e);
            case DamageCause c -> damageCause(c);
            case Statistic s -> statisticName(s);
            case Biome b -> biome(b);
            case DamageType d -> damageType(d);
            case Enchantment e -> enchantment(e);
            case PotionType p -> potionType(p);
            case World w -> w.getName();
            case Keyed k -> lookup(OTHER_KEYED, k);
            case Enum<?> e -> enumName(e);
            case Integer i -> Integer.toString(i);
            case Long l -> Long.toString(l);
            case Double d -> Double.toString(d);
            case Float f -> Float.toString(f);
            case ItemStack stack -> ItemMatcher.itemId(stack);
            default -> value.toString();
        };
    }
}
