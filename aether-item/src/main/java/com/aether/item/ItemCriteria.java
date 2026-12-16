package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.Damageable;
import org.bukkit.inventory.meta.EnchantmentStorageMeta;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.PotionMeta;
import org.bukkit.potion.PotionType;
import org.jetbrains.annotations.Nullable;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/**
 * Structured metadata predicates attached to an {@link ItemMatcher}.
 */
public record ItemCriteria(
        boolean ignoreMeta,
        Map<String, IntRange> enchants,
        @Nullable PotionCriteria potion,
        @Nullable IntRange durability,
        @Nullable FloatRange customModelData,
        @Nullable String itemModel
) {
    public static final ItemCriteria ANY_META = new ItemCriteria(true, Map.of(), null, null, null, null);

    public ItemCriteria(
            boolean ignoreMeta,
            Map<String, IntRange> enchants,
            @Nullable PotionCriteria potion,
            @Nullable IntRange durability,
            @Nullable FloatRange customModelData
    ) {
        this(ignoreMeta, enchants, potion, durability, customModelData, null);
    }

    public ItemCriteria {
        enchants = enchants == null || enchants.isEmpty() ? Map.of() : Collections.unmodifiableMap(new LinkedHashMap<>(enchants));
        itemModel = itemModel == null || itemModel.isBlank() ? null : normalizeNamespaced(itemModel);
    }

    public boolean isUnconstrained() {
        return ignoreMeta && enchants.isEmpty() && potion == null && durability == null && customModelData == null && itemModel == null;
    }

    public record IntRange(int min, int max) {
        public IntRange {
            if (min > max) throw new IllegalArgumentException("Range min exceeds max: " + min + ".." + max);
        }

        public static IntRange exact(int value) {
            return new IntRange(value, value);
        }

        public static IntRange atLeast(int min) {
            return new IntRange(min, Integer.MAX_VALUE);
        }

        public boolean matches(int value) {
            return value >= min && value <= max;
        }

        public static IntRange parse(Object raw) {
            if (raw instanceof Number n) {
                double d = n.doubleValue();
                if (!Double.isFinite(d) || d != Math.rint(d) || d < Integer.MIN_VALUE || d > Integer.MAX_VALUE) {
                    throw new IllegalArgumentException("Invalid integer value: " + raw);
                }
                return exact((int) d);
            }
            if (raw instanceof ConfigurationSection section) {
                return parse(section.getValues(false));
            }
            if (raw instanceof Map<?, ?> map) {
                if (map.isEmpty()) throw new IllegalArgumentException("Range map cannot be empty");
                int min = map.containsKey("min") && map.get("min") != null ? toExactInt(map.get("min")) : Integer.MIN_VALUE;
                int max = map.containsKey("max") && map.get("max") != null ? toExactInt(map.get("max")) : Integer.MAX_VALUE;
                return new IntRange(min, max);
            }
            String text = String.valueOf(raw).trim();
            if (text.isEmpty()) throw new IllegalArgumentException("Empty integer range");
            int dots = text.indexOf("..");
            if (dots >= 0) {
                String left = text.substring(0, dots).trim();
                String right = text.substring(dots + 2).trim();
                if (left.isEmpty() && right.isEmpty()) throw new IllegalArgumentException("Invalid range: " + text);
                int min = left.isEmpty() ? Integer.MIN_VALUE : Integer.parseInt(left);
                int max = right.isEmpty() ? Integer.MAX_VALUE : Integer.parseInt(right);
                return new IntRange(min, max);
            }
            if (text.startsWith(">=")) return new IntRange(Integer.parseInt(text.substring(2).trim()), Integer.MAX_VALUE);
            if (text.startsWith("<=")) return new IntRange(Integer.MIN_VALUE, Integer.parseInt(text.substring(2).trim()));
            if (text.startsWith("==")) return exact(Integer.parseInt(text.substring(2).trim()));
            if (text.startsWith(">")) return new IntRange(Math.addExact(Integer.parseInt(text.substring(1).trim()), 1), Integer.MAX_VALUE);
            if (text.startsWith("<")) return new IntRange(Integer.MIN_VALUE, Math.subtractExact(Integer.parseInt(text.substring(1).trim()), 1));
            return exact(Integer.parseInt(text));
        }

        private static int toExactInt(Object raw) {
            if (raw instanceof Number n) {
                double d = n.doubleValue();
                if (Double.isFinite(d) && d == Math.rint(d) && d >= Integer.MIN_VALUE && d <= Integer.MAX_VALUE) {
                    return (int) d;
                }
            }
            return Integer.parseInt(String.valueOf(raw).trim());
        }
    }

    public record FloatRange(float min, float max) {
        public FloatRange {
            if (Float.isNaN(min) || Float.isNaN(max) || min > max) {
                throw new IllegalArgumentException("Invalid float range: " + min + ".." + max);
            }
        }

        public static FloatRange exact(float value) {
            return new FloatRange(value, value);
        }

        public boolean matches(float value) {
            return value >= min && value <= max;
        }

        public static FloatRange parse(Object raw) {
            if (raw instanceof Number n) {
                float v = n.floatValue();
                if (!Float.isFinite(v)) throw new IllegalArgumentException("Invalid float value: " + raw);
                return exact(v);
            }
            if (raw instanceof ConfigurationSection section) {
                return parse(section.getValues(false));
            }
            if (raw instanceof Map<?, ?> map) {
                if (map.isEmpty()) throw new IllegalArgumentException("Range map cannot be empty");
                float min = map.containsKey("min") && map.get("min") != null ? toFiniteFloat(map.get("min")) : Float.NEGATIVE_INFINITY;
                float max = map.containsKey("max") && map.get("max") != null ? toFiniteFloat(map.get("max")) : Float.POSITIVE_INFINITY;
                return new FloatRange(min, max);
            }
            String text = String.valueOf(raw).trim();
            if (text.isEmpty()) throw new IllegalArgumentException("Empty float range");
            int dots = text.indexOf("..");
            if (dots >= 0) {
                String left = text.substring(0, dots).trim();
                String right = text.substring(dots + 2).trim();
                if (left.isEmpty() && right.isEmpty()) throw new IllegalArgumentException("Invalid range: " + text);
                float min = left.isEmpty() ? Float.NEGATIVE_INFINITY : toFiniteFloat(left);
                float max = right.isEmpty() ? Float.POSITIVE_INFINITY : toFiniteFloat(right);
                return new FloatRange(min, max);
            }
            if (text.startsWith(">=")) return new FloatRange(toFiniteFloat(text.substring(2)), Float.POSITIVE_INFINITY);
            if (text.startsWith("<=")) return new FloatRange(Float.NEGATIVE_INFINITY, toFiniteFloat(text.substring(2)));
            if (text.startsWith("==")) return exact(toFiniteFloat(text.substring(2)));
            if (text.startsWith(">")) return new FloatRange(Math.nextUp(toFiniteFloat(text.substring(1))), Float.POSITIVE_INFINITY);
            if (text.startsWith("<")) return new FloatRange(Float.NEGATIVE_INFINITY, Math.nextDown(toFiniteFloat(text.substring(1))));
            return exact(toFiniteFloat(text));
        }

        private static float toFiniteFloat(Object raw) {
            float v = raw instanceof Number n ? n.floatValue() : Float.parseFloat(String.valueOf(raw).trim());
            if (!Float.isFinite(v)) throw new IllegalArgumentException("Non-finite float: " + raw);
            return v;
        }
    }

    public record PotionCriteria(
            @Nullable String type,
            @Nullable Boolean upgraded,
            @Nullable Boolean extended,
            @Nullable Boolean splash
    ) {
        public PotionCriteria {
            type = type == null || type.isBlank() ? null : normalizeNamespaced(type);
        }

        public static PotionCriteria parse(Object raw) {
            if (raw instanceof String s) {
                if (s.isBlank()) throw new IllegalArgumentException("Empty potion specification");
                return new PotionCriteria(s, null, null, null);
            }
            if (raw instanceof ConfigurationSection section) {
                return parse(section.getValues(false));
            }
            if (raw instanceof Map<?, ?> map) {
                String type = map.get("type") != null ? String.valueOf(map.get("type")) : null;
                Boolean upgraded = optionalBoolean(map, "upgraded");
                Boolean extended = optionalBoolean(map, "extended");
                Boolean splash = optionalBoolean(map, "splash");
                if ((type == null || type.isBlank()) && upgraded == null && extended == null && splash == null) {
                    throw new IllegalArgumentException("Potion criteria requires at least one field");
                }
                return new PotionCriteria(type, upgraded, extended, splash);
            }
            throw new IllegalArgumentException("Expected potion type string or map");
        }

        boolean matches(Material material, @Nullable ItemMeta meta) {
            if (splash != null) {
                boolean isSplash = material == Material.SPLASH_POTION || material == Material.LINGERING_POTION;
                if (isSplash != splash) return false;
            }
            if (type == null && upgraded == null && extended == null) {
                return true;
            }
            if (!(meta instanceof PotionMeta potionMeta)) {
                return false;
            }
            PotionType base = potionMeta.getBasePotionType();
            if (base == null) {
                return false;
            }
            String full = RegistryKeys.potionType(base);
            int colon = full.indexOf(':');
            String ns = colon > 0 ? full.substring(0, colon) : "minecraft";
            String path = colon > 0 ? full.substring(colon + 1) : full;
            boolean isUpgraded = path.startsWith("strong_");
            boolean isExtended = path.startsWith("long_");
            if (upgraded != null && isUpgraded != upgraded) return false;
            if (extended != null && isExtended != extended) return false;
            if (type == null) return true;
            if (full.equals(type)) return true;
            String stripped = isUpgraded ? path.substring(7) : isExtended ? path.substring(5) : path;
            int expectedColon = type.indexOf(':');
            String expectedPath = expectedColon > 0 ? type.substring(expectedColon + 1) : type;
            if (expectedPath.startsWith("strong_") || expectedPath.startsWith("long_")) {
                return false;
            }
            return type.length() == ns.length() + 1 + stripped.length()
                    && type.startsWith(ns) && type.charAt(ns.length()) == ':'
                    && type.endsWith(stripped);
        }
    }

    public static ItemCriteria parseMap(Map<?, ?> map) {
        boolean ignoreMeta = true;
        if (map.containsKey("ignore-meta") && map.get("ignore-meta") != null) {
            ignoreMeta = requireBoolean(map.get("ignore-meta"), "ignore-meta");
        }
        Map<String, IntRange> enchants = Map.of();
        Object rawEnchants = map.containsKey("enchants") ? map.get("enchants") : map.get("enchantments");
        if (rawEnchants != null) {
            Map<?, ?> encMap = rawEnchants instanceof ConfigurationSection sec
                    ? sec.getValues(false)
                    : rawEnchants instanceof Map<?, ?> m ? m : null;
            if (encMap == null) throw new IllegalArgumentException("enchants must be a map");
            Map<String, IntRange> parsed = new LinkedHashMap<>(encMap.size());
            for (Map.Entry<?, ?> entry : encMap.entrySet()) {
                String key = normalizeNamespaced(String.valueOf(entry.getKey()));
                parsed.put(key, IntRange.parse(entry.getValue()));
            }
            enchants = parsed;
        }
        PotionCriteria potion = map.get("potion") != null ? PotionCriteria.parse(map.get("potion")) : null;
        IntRange durability = map.get("durability") != null ? IntRange.parse(map.get("durability")) : null;
        FloatRange cmd = map.get("custom-model-data") != null ? FloatRange.parse(map.get("custom-model-data")) : null;
        String itemModel = map.get("item-model") != null ? String.valueOf(map.get("item-model")).trim() : null;
        return new ItemCriteria(ignoreMeta, enchants, potion, durability, cmd, itemModel);
    }

    public boolean matches(ItemStack stack) {
        if (isUnconstrained()) return true;
        if (itemModel != null && !matchesItemModel(stack, itemModel)) {
            return false;
        }
        Material type = stack.getType();
        if (potion != null && potion.splash() != null) {
            boolean isSplash = type == Material.SPLASH_POTION || type == Material.LINGERING_POTION;
            if (isSplash != potion.splash()) return false;
        }
        boolean hasMeta = stack.hasItemMeta();
        ItemMeta meta = hasMeta ? stack.getItemMeta() : null;
        if (durability != null) {
            int maxDurability = (meta instanceof Damageable damageable && damageable.hasMaxDamage())
                    ? damageable.getMaxDamage() : type.getMaxDurability();
            if (maxDurability <= 0) return false;
            int damage = meta instanceof Damageable damageable ? damageable.getDamage() : 0;
            if (!durability.matches(maxDurability - damage)) return false;
        }
        if (customModelData != null && !matchesCustomModelData(stack, meta, customModelData)) {
            return false;
        }
        if (potion != null && !potion.matches(type, meta)) {
            return false;
        }
        if (!enchants.isEmpty() && !matchesEnchants(meta)) {
            return false;
        }
        if (!ignoreMeta && meta != null && hasUnexpectedMeta(stack, meta)) {
            return false;
        }
        return true;
    }

    private boolean matchesEnchants(@Nullable ItemMeta meta) {
        if (meta == null) return false;
        Map<Enchantment, Integer> direct = meta.getEnchants();
        Map<Enchantment, Integer> stored = meta instanceof EnchantmentStorageMeta storage
                ? storage.getStoredEnchants() : Map.of();
        if (direct.isEmpty() && stored.isEmpty()) return false;
        for (Map.Entry<String, IntRange> req : enchants.entrySet()) {
            Integer level = findEnchantLevel(direct, req.getKey());
            if (level == null) level = findEnchantLevel(stored, req.getKey());
            if (level == null || !req.getValue().matches(level)) return false;
        }
        return true;
    }

    private static @Nullable Integer findEnchantLevel(Map<?, Integer> map, String normalizedKey) {
        if (map.isEmpty()) return null;
        for (Map.Entry<?, Integer> entry : map.entrySet()) {
            Object key = entry.getKey();
            if (key instanceof org.bukkit.Keyed keyed && RegistryKeys.keyed(keyed).equals(normalizedKey)) {
                return entry.getValue();
            }
        }
        return null;
    }

    private boolean hasUnexpectedMeta(ItemStack stack, ItemMeta meta) {
        if (meta.hasDisplayName() || meta.hasItemName() || meta.hasLore()) return true;
        var pdc = meta.getPersistentDataContainer();
        if (pdc != null && !pdc.isEmpty()) return true;
        if (hasDisallowedEnchants(meta.getEnchants())) return true;
        if (meta instanceof EnchantmentStorageMeta storage && hasDisallowedEnchants(storage.getStoredEnchants())) {
            return true;
        }
        if (customModelData == null && hasAnyCustomModelData(stack, meta)) return true;
        if (itemModel == null && Bukkit.getServer() != null && ItemComponents.itemModel(stack) != null) return true;
        return false;
    }

    static boolean matchesItemModel(ItemStack stack, String expectedModel) {
        if (Bukkit.getServer() == null) return false;
        var actual = ItemComponents.itemModel(stack);
        return actual != null && actual.asString().equalsIgnoreCase(expectedModel);
    }

    private boolean hasDisallowedEnchants(Map<?, Integer> present) {
        if (present.isEmpty()) return false;
        if (enchants.isEmpty()) return true;
        for (Object key : present.keySet()) {
            if (!(key instanceof org.bukkit.Keyed keyed) || !enchants.containsKey(RegistryKeys.keyed(keyed))) {
                return true;
            }
        }
        return false;
    }

    static boolean matchesCustomModelData(ItemStack stack, @Nullable ItemMeta meta, FloatRange range) {
        if (Bukkit.getServer() != null) {
            for (Float value : ItemComponents.customModelFloats(stack)) {
                if (value != null && range.matches(value)) return true;
            }
            return false;
        }
        if (meta == null) return false;
        try {
            var comp = meta.getCustomModelDataComponent();
            if (comp != null) {
                List<Float> floats = comp.getFloats();
                if (floats != null && !floats.isEmpty()) {
                    for (Float value : floats) {
                        if (value != null && range.matches(value)) return true;
                    }
                    return false;
                }
            }
        } catch (UnsupportedOperationException | NoSuchMethodError ignored) {
        }
        @SuppressWarnings("deprecation")
        boolean hasLegacy = meta.hasCustomModelData();
        if (hasLegacy) {
            @SuppressWarnings("deprecation")
            int legacy = meta.getCustomModelData();
            return range.matches(legacy);
        }
        return false;
    }

    private static boolean hasAnyCustomModelData(ItemStack stack, ItemMeta meta) {
        if (Bukkit.getServer() != null) {
            return !ItemComponents.customModelFloats(stack).isEmpty();
        }
        try {
            var comp = meta.getCustomModelDataComponent();
            if (comp != null && comp.getFloats() != null && !comp.getFloats().isEmpty()) {
                return true;
            }
        } catch (UnsupportedOperationException | NoSuchMethodError ignored) {
        }
        @SuppressWarnings("deprecation")
        boolean hasLegacy = meta.hasCustomModelData();
        return hasLegacy;
    }

    static String normalizeNamespaced(String raw) {
        String trimmed = raw.trim().toLowerCase(Locale.ROOT);
        if (trimmed.isEmpty()) throw new IllegalArgumentException("Empty registry key");
        return trimmed.indexOf(':') >= 0 ? trimmed : "minecraft:" + trimmed;
    }

    private static @Nullable Boolean optionalBoolean(Map<?, ?> map, String key) {
        if (!map.containsKey(key) || map.get(key) == null) return null;
        return requireBoolean(map.get(key), key);
    }

    private static boolean requireBoolean(Object value, String key) {
        if (value instanceof Boolean b) return b;
        throw new IllegalArgumentException(key + " must be a boolean");
    }
}
