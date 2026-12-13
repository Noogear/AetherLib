package com.aether.trigger.filter;

import com.aether.action.Action;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.item.CompiledItemMatcher;
import com.aether.item.CustomItemRegistry;
import com.aether.item.ItemMatcher;
import com.aether.item.RegistryKeys;
import com.aether.runtime.PaperMaterials;
import com.aether.trigger.bus.TriggerSignal;
import io.papermc.paper.registry.RegistryAccess;
import io.papermc.paper.registry.RegistryKey;
import io.papermc.paper.registry.tag.TagKey;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Statistic;
import org.bukkit.World;
import org.bukkit.block.Biome;
import org.bukkit.configuration.ConfigurationSection;
import org.bukkit.damage.DamageType;
import org.bukkit.enchantments.Enchantment;
import org.bukkit.entity.EntityType;
import org.bukkit.event.entity.EntityDamageEvent.DamageCause;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Compiles declarative trigger filter maps into strongly-typed {@link EnumSet} / registry-singleton
 * predicates with zero per-event string building, exposing optional primary material/entity index sets.
 */
public final class TriggerFilterCompiler {

    public record CompiledFilter(
            ConditionExpr condition,
            @Nullable Set<Material> primaryMaterials,
            @Nullable Set<EntityType> primaryEntities
    ) implements ConditionExpr {
        @Override
        public boolean test(EvalContext context) {
            return condition.test(context);
        }
    }

    private static final class EntityLookup {
        static final Map<String, EntityType> BY_KEY = build();

        private static Map<String, EntityType> build() {
            var map = new HashMap<String, EntityType>();
            for (EntityType type : EntityType.values()) {
                map.put(RegistryKeys.entityType(type), type);
            }
            return Map.copyOf(map);
        }
    }

    private static final class CauseLookup {
        static final Map<String, DamageCause> BY_NAME = build();

        private static Map<String, DamageCause> build() {
            var map = new HashMap<String, DamageCause>();
            for (DamageCause cause : DamageCause.values()) {
                map.put(RegistryKeys.damageCause(cause), cause);
            }
            return Map.copyOf(map);
        }
    }

    private record MaterialFilter(ConditionExpr predicate, @Nullable Set<Material> primary) {}
    private record EntityFilter(ConditionExpr predicate, @Nullable Set<EntityType> primary) {}

    private TriggerFilterCompiler() {}

    public static CompiledFilter compile(Action.Registry registry, @Nullable Object expression, @Nullable Map<String, ?> fields) {
        ConditionExpr requirements = registry.compileCondition(expression);
        if (fields == null || fields.isEmpty()) {
            return new CompiledFilter(requirements, null, null);
        }
        MaterialFilter blocks = compileBlocks(fields.get("blocks"));
        MaterialFilter items = compileItems(fields.get("items"));
        EntityFilter entities = compileEntities(fields.get("entities"));
        ConditionExpr causes = compileCauses(fields.get("cause"));
        ConditionExpr worlds = compileWorlds(fields.get("world"));
        ConditionExpr biomes = compileRegistrySet(fields.get("biome"), "biome", RegistryKey.BIOME, Biome.class);
        ConditionExpr damageTypes = compileRegistrySet(fields.get("damage_type"), "damage_type", RegistryKey.DAMAGE_TYPE, DamageType.class);
        Object rawEnchants = fields.containsKey("enchants") ? fields.get("enchants") : fields.get("enchantment");
        ConditionExpr enchants = compileEnchants(rawEnchants);
        ConditionExpr ids = compileStrings(fields.get("id"), "id");
        ConditionExpr statistics = compileStatistics(fields.get("statistic"));

        Set<Material> primaryMaterials = intersectMaterials(blocks.primary(), items.primary());
        List<ConditionExpr> chain = new ArrayList<>(6);
        addIfActive(chain, blocks.predicate());
        addIfActive(chain, items.predicate());
        addIfActive(chain, entities.predicate());
        addIfActive(chain, causes);
        addIfActive(chain, worlds);
        addIfActive(chain, biomes);
        addIfActive(chain, damageTypes);
        addIfActive(chain, enchants);
        addIfActive(chain, ids);
        addIfActive(chain, statistics);
        addIfActive(chain, requirements);

        ConditionExpr combined = switch (chain.size()) {
            case 0 -> ConditionExpr.ALWAYS_TRUE;
            case 1 -> chain.getFirst();
            default -> {
                ConditionExpr[] array = chain.toArray(ConditionExpr[]::new);
                yield ctx -> {
                    for (int i = 0; i < array.length; i++) {
                        if (!array[i].test(ctx)) return false;
                    }
                    return true;
                };
            }
        };
        return new CompiledFilter(combined, primaryMaterials, entities.primary());
    }

    private static void addIfActive(List<ConditionExpr> chain, ConditionExpr expr) {
        if (expr != ConditionExpr.ALWAYS_TRUE) {
            chain.add(expr);
        }
    }

    private static @Nullable Set<Material> intersectMaterials(@Nullable Set<Material> a, @Nullable Set<Material> b) {
        if (a == null) return b;
        if (b == null) return a;
        EnumSet<Material> copy = EnumSet.noneOf(Material.class);
        for (Material mat : a) {
            if (b.contains(mat)) copy.add(mat);
        }
        return Collections.unmodifiableSet(copy);
    }

    private static MaterialFilter compileBlocks(@Nullable Object raw) {
        if (raw == null) return new MaterialFilter(ConditionExpr.ALWAYS_TRUE, null);
        List<String> values = stringValues(raw, "block", true, false);
        if (values.isEmpty()) return new MaterialFilter(ConditionExpr.ALWAYS_FALSE, Set.of());
        for (String v : values) {
            if ("*".equals(v) || "all".equals(v)) {
                return new MaterialFilter(ConditionExpr.ALWAYS_TRUE, null);
            }
        }
        EnumSet<Material> known = EnumSet.noneOf(Material.class);
        Set<String> accepted = new HashSet<>();
        boolean hasUnresolvedTag = false;
        for (String id : values) {
            if (id.startsWith("#")) {
                NamespacedKey key = requireNamespacedKey(id.substring(1), "block tag", id);
                if (Bukkit.getServer() != null) {
                    var blocks = RegistryAccess.registryAccess().getRegistry(RegistryKey.BLOCK);
                    var tagKey = TagKey.create(RegistryKey.BLOCK, key);
                    if (!blocks.hasTag(tagKey)) {
                        throw new IllegalArgumentException("Unknown block tag: " + id);
                    }
                    for (var entry : blocks.getTag(tagKey)) {
                        var blockType = blocks.get(entry);
                        Material mat = blockType == null ? null : blockType.asMaterial();
                        if (mat != null) {
                            known.add(mat);
                            accepted.add(RegistryKeys.material(mat));
                        }
                    }
                } else {
                    hasUnresolvedTag = true;
                }
            } else {
                requireNamespacedKey(id, "block", id);
                accepted.add(id);
                Material mat = PaperMaterials.find(id);
                if (mat != null) known.add(mat);
            }
        }
        Set<String> textSet = Set.copyOf(accepted);
        Set<Material> primary = hasUnresolvedTag || known.isEmpty() ? null : Collections.unmodifiableSet(EnumSet.copyOf(known));
        ConditionExpr pred = ctx -> {
            Object rawVal = ctx.rawVariable("block");
            if (rawVal instanceof Material mat) {
                return known.contains(mat);
            }
            Material attached = ctx.attachment(TriggerSignal.BLOCK);
            if (attached != null) {
                return known.contains(attached);
            }
            return matchesText(ctx, "block", textSet);
        };
        return new MaterialFilter(pred, primary);
    }

    private static MaterialFilter compileItems(@Nullable Object raw) {
        if (raw == null) return new MaterialFilter(ConditionExpr.ALWAYS_TRUE, null);
        Collection<?> entries = raw instanceof Collection<?> c ? c : List.of(raw);
        if (entries.isEmpty()) return new MaterialFilter(ConditionExpr.ALWAYS_FALSE, Set.of());
        List<ItemMatcher> matchers = new ArrayList<>(entries.size());
        Set<String> accepted = new HashSet<>();
        boolean hasStructured = false;
        boolean wildcard = false;
        for (Object entry : entries) {
            if (entry instanceof Map<?, ?> || entry instanceof ConfigurationSection) {
                ItemMatcher parsed = ItemMatcher.parseObject(entry);
                if (!parsed.isValid()) {
                    throw new IllegalArgumentException("Invalid structured item filter: " + entry);
                }
                matchers.add(parsed);
                hasStructured = true;
                continue;
            }
            String text = String.valueOf(entry).strip();
            if ("*".equals(text) || "ALL".equalsIgnoreCase(text)) {
                wildcard = true;
                continue;
            }
            String lower = text.toLowerCase(Locale.ROOT);
            if (lower.isEmpty()) {
                throw new IllegalArgumentException("Invalid item filter: " + entry);
            }
            if (lower.startsWith("#")) {
                NamespacedKey key = requireNamespacedKey(lower.substring(1), "item tag", entry);
                String normalizedTag = "#" + key;
                ItemMatcher parsed = ItemMatcher.parse(normalizedTag);
                if (!parsed.isValid()) throw new IllegalArgumentException("Invalid item tag: " + entry);
                matchers.add(parsed);
            } else if (CustomItemRegistry.hasPrefix(lower)) {
                if (!lower.matches("[a-z0-9_.:/-]+")) {
                    throw new IllegalArgumentException("Invalid item filter: " + entry);
                }
                ItemMatcher parsed = ItemMatcher.parse(lower);
                matchers.add(parsed);
                accepted.add(CustomItemRegistry.normalizeId(lower));
            } else {
                int at = lower.indexOf('@');
                String basePart = at > 0 ? lower.substring(0, at) : lower;
                if (at > 0) {
                    String cmdPart = lower.substring(at + 1);
                    if (!cmdPart.matches("[0-9]+(?:\\.[0-9]+)?")) {
                        throw new IllegalArgumentException("Invalid item filter CMD: " + entry);
                    }
                    hasStructured = true;
                }
                NamespacedKey key = requireNamespacedKey(basePart, "item", entry);
                String spec = at > 0 ? key + "@" + lower.substring(at + 1) : key.toString();
                ItemMatcher parsed = ItemMatcher.parse(spec);
                if (!parsed.isValid()) {
                    throw new IllegalArgumentException("Invalid item filter: " + entry);
                }
                matchers.add(parsed);
                if (at < 0) accepted.add(key.toString());
            }
        }
        if (wildcard) {
            return new MaterialFilter(ConditionExpr.ALWAYS_TRUE, null);
        }
        CompiledItemMatcher compiled = CompiledItemMatcher.compileMatchers(matchers);
        Set<Material> candidates = compiled.candidateMaterials();
        if (Bukkit.getServer() != null && candidates != null && !hasStructured) {
            for (Material mat : candidates) {
                accepted.add(RegistryKeys.material(mat));
            }
        }
        Set<String> textSet = Set.copyOf(accepted);
        boolean allowMaterialShortcut = !hasStructured;
        ConditionExpr pred = ctx -> {
            ItemStack stack = ctx.attachment(TriggerSignal.ITEM);
            if (stack != null) {
                return compiled.matches(stack);
            }
            if (allowMaterialShortcut) {
                Object rawVal = ctx.rawVariable("item");
                if (rawVal instanceof Material mat) {
                    return compiled.matches(mat);
                }
            }
            return !textSet.isEmpty() && matchesText(ctx, "item", textSet);
        };
        return new MaterialFilter(pred, candidates);
    }

    private static EntityFilter compileEntities(@Nullable Object raw) {
        if (raw == null) return new EntityFilter(ConditionExpr.ALWAYS_TRUE, null);
        List<String> values = stringValues(raw, "entity", true, false);
        if (values.isEmpty()) return new EntityFilter(ConditionExpr.ALWAYS_FALSE, Set.of());
        for (String v : values) {
            if ("*".equals(v) || "all".equals(v)) {
                return new EntityFilter(ConditionExpr.ALWAYS_TRUE, null);
            }
        }
        EnumSet<EntityType> known = EnumSet.noneOf(EntityType.class);
        Set<String> accepted = new HashSet<>();
        boolean hasUnresolvedTag = false;
        for (String id : values) {
            if (id.startsWith("#")) {
                NamespacedKey key = requireNamespacedKey(id.substring(1), "entity tag", id);
                if (Bukkit.getServer() != null) {
                    var tagKey = TagKey.create(RegistryKey.ENTITY_TYPE, key);
                    var registry = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE);
                    if (!registry.hasTag(tagKey)) {
                        throw new IllegalArgumentException("Unknown entity tag: " + id);
                    }
                    for (var entry : registry.getTag(tagKey)) {
                        EntityType type = registry.get(entry);
                        if (type != null) {
                            known.add(type);
                            accepted.add(RegistryKeys.entityType(type));
                        }
                    }
                } else {
                    hasUnresolvedTag = true;
                }
            } else {
                NamespacedKey key = requireNamespacedKey(id, "entity", id);
                String normalized = key.toString();
                accepted.add(normalized);
                EntityType type = Bukkit.getServer() != null
                        ? RegistryAccess.registryAccess().getRegistry(RegistryKey.ENTITY_TYPE).get(key)
                        : EntityLookup.BY_KEY.get(normalized);
                if (type != null) known.add(type);
            }
        }
        Set<String> textSet = Set.copyOf(accepted);
        Set<EntityType> primary = hasUnresolvedTag || known.isEmpty() ? null : Collections.unmodifiableSet(EnumSet.copyOf(known));
        ConditionExpr pred = ctx -> {
            Object rawVal = ctx.rawVariable("entity");
            if (rawVal instanceof EntityType type) {
                return !known.isEmpty() ? known.contains(type) : textSet.contains(RegistryKeys.entityType(type));
            }
            EntityType attached = ctx.attachment(TriggerSignal.ENTITY);
            if (attached != null) {
                return !known.isEmpty() ? known.contains(attached) : textSet.contains(RegistryKeys.entityType(attached));
            }
            return matchesText(ctx, "entity", textSet);
        };
        return new EntityFilter(pred, primary);
    }

    private static ConditionExpr compileCauses(@Nullable Object raw) {
        if (raw == null) return ConditionExpr.ALWAYS_TRUE;
        List<String> values = stringValues(raw, "cause", false, false);
        if (values.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        EnumSet<DamageCause> known = EnumSet.noneOf(DamageCause.class);
        for (String v : values) {
            if ("*".equals(v) || "all".equals(v)) return ConditionExpr.ALWAYS_TRUE;
            DamageCause cause = CauseLookup.BY_NAME.get(v);
            if (cause != null) known.add(cause);
        }
        Set<String> accepted = Set.copyOf(values);
        return ctx -> {
            Object rawVal = ctx.rawVariable("cause");
            if (rawVal instanceof DamageCause cause) {
                return known.contains(cause);
            }
            return matchesText(ctx, "cause", accepted);
        };
    }

    private static ConditionExpr compileWorlds(@Nullable Object raw) {
        if (raw == null) return ConditionExpr.ALWAYS_TRUE;
        Collection<?> entries = raw instanceof Collection<?> c ? c : List.of(raw);
        if (entries.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        Set<String> accepted = new HashSet<>(entries.size());
        for (Object entry : entries) {
            String name = String.valueOf(entry).strip();
            if (name.isEmpty()) throw new IllegalArgumentException("Invalid world filter: " + entry);
            if ("*".equals(name)) return ConditionExpr.ALWAYS_TRUE;
            accepted.add(name.toLowerCase(Locale.ROOT));
        }
        Set<String> set = Set.copyOf(accepted);
        return ctx -> {
            Object rawVal = ctx.rawVariable("world");
            String name = rawVal instanceof World world ? world.getName()
                    : rawVal instanceof String s ? s : ctx.variable("world");
            return name != null && (set.contains(name) || set.contains(name.toLowerCase(Locale.ROOT)));
        };
    }

    private static <T extends org.bukkit.Keyed> ConditionExpr compileRegistrySet(
            @Nullable Object raw,
            String fact,
            RegistryKey<T> registryKey,
            Class<T> typeClass
    ) {
        if (raw == null) return ConditionExpr.ALWAYS_TRUE;
        List<String> values = stringValues(raw, fact, true, false);
        if (values.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        Set<T> resolved = new HashSet<>();
        Set<String> accepted = new HashSet<>();
        for (String id : values) {
            if ("*".equals(id) || "all".equals(id)) return ConditionExpr.ALWAYS_TRUE;
            if (id.startsWith("#")) {
                NamespacedKey key = requireNamespacedKey(id.substring(1), fact + " tag", id);
                if (Bukkit.getServer() != null) {
                    var reg = RegistryAccess.registryAccess().getRegistry(registryKey);
                    var tagKey = TagKey.create(registryKey, key);
                    if (!reg.hasTag(tagKey)) throw new IllegalArgumentException("Unknown " + fact + " tag: " + id);
                    for (var entry : reg.getTag(tagKey)) {
                        T value = reg.get(entry);
                        if (value != null) {
                            resolved.add(value);
                            accepted.add(RegistryKeys.keyed(value));
                        }
                    }
                }
            } else {
                NamespacedKey key = requireNamespacedKey(id, fact, id);
                accepted.add(key.toString());
                if (Bukkit.getServer() != null) {
                    T value = RegistryAccess.registryAccess().getRegistry(registryKey).get(key);
                    if (value != null) resolved.add(value);
                }
            }
        }
        Set<T> singletonSet = resolved.isEmpty() ? Set.of() : Set.copyOf(resolved);
        Set<String> textSet = Set.copyOf(accepted);
        return ctx -> {
            Object rawVal = ctx.rawVariable(fact);
            if (typeClass.isInstance(rawVal)) {
                T typed = typeClass.cast(rawVal);
                return !singletonSet.isEmpty() ? singletonSet.contains(typed) : textSet.contains(RegistryKeys.keyed(typed));
            }
            return matchesText(ctx, fact, textSet);
        };
    }

    private static ConditionExpr compileEnchants(@Nullable Object raw) {
        if (raw == null) return ConditionExpr.ALWAYS_TRUE;
        List<String> values = stringValues(raw, "enchantment", true, false);
        if (values.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        Set<Enchantment> resolved = new HashSet<>();
        Set<String> accepted = new HashSet<>();
        for (String id : values) {
            if ("*".equals(id) || "all".equals(id)) return ConditionExpr.ALWAYS_TRUE;
            NamespacedKey key = requireNamespacedKey(id, "enchantment", id);
            accepted.add(key.toString());
            if (Bukkit.getServer() != null) {
                Enchantment ench = RegistryAccess.registryAccess().getRegistry(RegistryKey.ENCHANTMENT).get(key);
                if (ench != null) resolved.add(ench);
            }
        }
        Set<Enchantment> enchSet = resolved.isEmpty() ? Set.of() : Set.copyOf(resolved);
        Set<String> textSet = Set.copyOf(accepted);
        return ctx -> {
            Object rawVal = ctx.rawVariable("enchants");
            if (rawVal instanceof Map<?, ?> map) {
                for (Object key : map.keySet()) {
                    if (key instanceof Enchantment ench) {
                        if (!enchSet.isEmpty() ? enchSet.contains(ench) : textSet.contains(RegistryKeys.enchantment(ench))) {
                            return true;
                        }
                    } else if (key instanceof org.bukkit.Keyed keyed && textSet.contains(RegistryKeys.keyed(keyed))) {
                        return true;
                    } else if (key instanceof String s && (textSet.contains(s) || textSet.contains(s.toLowerCase(Locale.ROOT)))) {
                        return true;
                    }
                }
                return false;
            }
            if (rawVal instanceof Enchantment ench) {
                return !enchSet.isEmpty() ? enchSet.contains(ench) : textSet.contains(RegistryKeys.enchantment(ench));
            }
            String csv = ctx.variable("enchants");
            if (csv == null || csv.isEmpty()) return false;
            int start = 0;
            int len = csv.length();
            while (start <= len) {
                int comma = csv.indexOf(',', start);
                int end = comma < 0 ? len : comma;
                while (start < end && csv.charAt(start) <= ' ') start++;
                while (end > start && csv.charAt(end - 1) <= ' ') end--;
                if (end > start) {
                    String part = csv.substring(start, end);
                    if (textSet.contains(part) || textSet.contains(part.toLowerCase(Locale.ROOT))) return true;
                }
                if (comma < 0) break;
                start = comma + 1;
            }
            return false;
        };
    }

    private static ConditionExpr compileStatistics(@Nullable Object raw) {
        if (raw == null) return ConditionExpr.ALWAYS_TRUE;
        List<String> values = stringValues(raw, "statistic", false, true);
        if (values.isEmpty()) return ConditionExpr.ALWAYS_FALSE;
        for (String v : values) {
            if ("*".equals(v) || "all".equals(v)) return ConditionExpr.ALWAYS_TRUE;
        }
        Set<String> accepted = Set.copyOf(values);
        return ctx -> {
            Object rawVal = ctx.rawVariable("statistic");
            if (rawVal instanceof Statistic stat) {
                return accepted.contains(RegistryKeys.statisticName(stat)) || accepted.contains(RegistryKeys.statistic(stat));
            }
            return matchesText(ctx, "statistic", accepted);
        };
    }

    private static ConditionExpr compileStrings(@Nullable Object raw, String key) {
        if (raw == null) return ConditionExpr.ALWAYS_TRUE;
        Set<String> accepted = Set.copyOf(stringValues(raw, key, false, true));
        return ctx -> matchesText(ctx, key, accepted);
    }

    private static boolean matchesText(EvalContext ctx, String fact, Set<String> accepted) {
        String value = ctx.variable(fact);
        return value != null && (accepted.contains(value) || accepted.contains(value.toLowerCase(Locale.ROOT)));
    }

    private static NamespacedKey requireNamespacedKey(String candidate, String label, Object original) {
        int firstColon = candidate.indexOf(':');
        if (firstColon >= 0 && candidate.indexOf(':', firstColon + 1) >= 0) {
            throw new IllegalArgumentException("Invalid " + label + " key (multiple colons): " + original);
        }
        NamespacedKey key = NamespacedKey.fromString(candidate);
        if (key == null) {
            throw new IllegalArgumentException("Invalid " + label + " key: " + original);
        }
        return key;
    }

    private static List<String> stringValues(Object raw, String key, boolean namespaced, boolean allowMultiColon) {
        Collection<?> values = raw instanceof Collection<?> collection ? collection : List.of(raw);
        List<String> out = new ArrayList<>(values.size());
        for (Object value : values) {
            String id = String.valueOf(value).strip().toLowerCase(Locale.ROOT);
            if ("*".equals(id) || "all".equals(id)) {
                out.add(id);
                continue;
            }
            if (!id.matches("#?[a-z0-9_.:/-]+")) {
                throw new IllegalArgumentException("Invalid " + key + " filter: " + value);
            }
            if (!allowMultiColon) {
                String body = id.startsWith("#") ? id.substring(1) : id;
                int first = body.indexOf(':');
                if (first >= 0 && body.indexOf(':', first + 1) >= 0) {
                    throw new IllegalArgumentException("Invalid " + key + " filter: " + value);
                }
            }
            if (namespaced && id.indexOf(':') < 0) {
                out.add(id.startsWith("#") ? "#minecraft:" + id.substring(1) : "minecraft:" + id);
            } else {
                out.add(id);
            }
        }
        return out;
    }
}
