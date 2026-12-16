package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Tag;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.EnumSet;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Predicate;

/**
 * Config-driven material group and matcher compiler supporting:
 * <ul>
 *     <li>{@code #group} — configured named group (with cycle-safe nested {@code #other_group} expansion) or fallback vanilla tag</li>
 *     <li>{@code @tag} — vanilla Bukkit block/item tag (e.g. {@code @logs}, {@code @minecraft:pickaxes})</li>
 *     <li>{@code prefix:FOO} / {@code suffix:_ORE} — non-legacy {@link Material} name patterns</li>
 *     <li>{@code air} — all non-legacy air materials</li>
 *     <li>Exact {@link Material} names</li>
 * </ul>
 * Caches non-legacy {@link Material} arrays once to avoid repeated {@code Material.values()} array cloning.
 */
public final class MaterialGroupResolver {

    private static final Material[] NON_LEGACY_MATERIALS;
    private static final Material[] AIR_MATERIALS = {Material.AIR, Material.CAVE_AIR, Material.VOID_AIR};

    static {
        Material[] all = Material.values();
        List<Material> nonLegacy = new ArrayList<>(all.length);
        for (Material m : all) {
            if (!m.isLegacy()) {
                nonLegacy.add(m);
            }
        }
        NON_LEGACY_MATERIALS = nonLegacy.toArray(Material[]::new);
    }

    private final Map<String, List<String>> groups;
    private final String tagRegistry;
    private final ConcurrentHashMap<String, Predicate<Material>> materialCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Predicate<ItemStack>> itemCache = new ConcurrentHashMap<>();

    public MaterialGroupResolver(@Nullable Map<String, List<String>> groups, String tagRegistry) {
        this.tagRegistry = Objects.requireNonNull(tagRegistry, "tagRegistry");
        if (groups == null || groups.isEmpty()) {
            this.groups = Map.of();
        } else {
            Map<String, List<String>> normalized = new HashMap<>(groups.size());
            for (var e : groups.entrySet()) {
                if (e.getKey() != null && e.getValue() != null) {
                    normalized.put(normalizeGroupId(e.getKey()), List.copyOf(e.getValue()));
                }
            }
            this.groups = Map.copyOf(normalized);
        }
    }

    public static MaterialGroupResolver forBlocks(@Nullable Map<String, List<String>> blockGroups) {
        return new MaterialGroupResolver(blockGroups, Tag.REGISTRY_BLOCKS);
    }

    public static MaterialGroupResolver forItems(@Nullable Map<String, List<String>> itemGroups) {
        return new MaterialGroupResolver(itemGroups, Tag.REGISTRY_ITEMS);
    }

    /** Returns {@code true} if {@code rawSpec} refers to a configured {@code #group} in this resolver. */
    public boolean hasGroup(@Nullable String rawSpec) {
        if (rawSpec == null) return false;
        String s = rawSpec.trim();
        return s.startsWith("#") && groups.containsKey(normalizeGroupId(s.substring(1)));
    }

    /** Resolves a single spec string into a fresh {@link EnumSet} of matching materials. */
    public EnumSet<Material> resolve(@Nullable String spec) {
        EnumSet<Material> out = EnumSet.noneOf(Material.class);
        if (spec == null || spec.isBlank()) return out;
        resolveInto(out, spec.trim(), null);
        return out;
    }

    /** Returns a cached {@link Predicate} matching {@link Material}s against {@code spec}. */
    public Predicate<Material> materialMatcher(@Nullable String spec) {
        if (spec == null || spec.isBlank()) return _ -> false;
        String key = spec.trim().toLowerCase(Locale.ROOT);
        return materialCache.computeIfAbsent(key, this::compileMaterialMatcher);
    }

    /**
     * Returns a cached {@link Predicate} matching {@link ItemStack}s against {@code spec}.
     * Configured {@code #group} specs expand into an O(1) {@link EnumSet} matcher; all other specs
     * delegate directly to {@link CompiledItemMatcher} (vanilla materials, tags, custom items, criteria).
     */
    public Predicate<ItemStack> itemStackMatcher(@Nullable String spec) {
        if (spec == null || spec.isBlank()) return _ -> false;
        String key = spec.trim();
        return itemCache.computeIfAbsent(key, this::compileItemStackMatcher);
    }

    /** Resolves an ad-hoc rule list without named groups into a new {@link EnumSet}. */
    public static EnumSet<Material> resolveRules(Collection<String> rules, String tagRegistry) {
        EnumSet<Material> out = EnumSet.noneOf(Material.class);
        populate(out, rules, tagRegistry);
        return out;
    }

    /** Populates {@code out} from {@code rules} ({@code @tag}, {@code prefix:}, {@code suffix:}, {@code air}, or exact material). */
    public static void populate(EnumSet<Material> out, Collection<String> rules, String tagRegistry) {
        if (rules == null || rules.isEmpty()) return;
        for (String entry : rules) {
            if (entry == null) continue;
            applyRule(out, entry.trim(), tagRegistry);
        }
    }

    /** Adds all {@link Material} entries of a vanilla/datapack {@link Tag} to {@code out}. */
    public static void addVanillaTag(EnumSet<Material> out, String rawKey, String tagRegistry) {
        if (Bukkit.getServer() == null || rawKey == null || rawKey.isBlank()) return;
        String low = rawKey.trim().toLowerCase(Locale.ROOT);
        NamespacedKey key = low.contains(":")
                ? NamespacedKey.fromString(low)
                : NamespacedKey.minecraft(low);
        if (key == null) return;
        Tag<Material> tag = Bukkit.getTag(tagRegistry, key, Material.class);
        if (tag != null) {
            out.addAll(tag.getValues());
        }
    }

    private Predicate<Material> compileMaterialMatcher(String raw) {
        if (!raw.startsWith("#") && !raw.startsWith("@")
                && !raw.startsWith("prefix:") && !raw.startsWith("suffix:")
                && !"air".equals(raw)) {
            Material exact = Material.matchMaterial(raw);
            return exact != null ? m -> m == exact : _ -> false;
        }
        EnumSet<Material> set = resolve(raw);
        if (set.isEmpty()) return _ -> false;
        if (set.size() == 1) {
            Material single = set.iterator().next();
            return m -> m == single;
        }
        return set::contains;
    }

    private Predicate<ItemStack> compileItemStackMatcher(String raw) {
        if (raw.startsWith("#")) {
            String groupId = normalizeGroupId(raw.substring(1));
            List<String> configured = groups.get(groupId);
            if (configured != null) {
                EnumSet<Material> set = EnumSet.noneOf(Material.class);
                Set<String> visited = new HashSet<>(4);
                visited.add(groupId);
                expandGroupRules(set, configured, visited);
                return set.isEmpty() ? _ -> false : s -> s != null && !ItemComponents.isAir(s.getType()) && set.contains(s.getType());
            }
        }
        CompiledItemMatcher compiled = CompiledItemMatcher.compile(List.of(raw));
        return compiled.isEmpty() ? _ -> false : compiled::matches;
    }

    private void resolveInto(EnumSet<Material> out, String s, @Nullable Set<String> visited) {
        if (s.isEmpty()) return;
        if (s.startsWith("#")) {
            String groupId = normalizeGroupId(s.substring(1));
            List<String> configured = groups.get(groupId);
            if (configured != null) {
                Set<String> seen = visited != null ? visited : new HashSet<>(4);
                if (seen.add(groupId)) {
                    expandGroupRules(out, configured, seen);
                }
                return;
            }
            addVanillaTag(out, s.substring(1), tagRegistry);
            return;
        }
        applyRule(out, s, tagRegistry);
    }

    private void expandGroupRules(EnumSet<Material> out, List<String> rules, Set<String> visited) {
        for (String entry : rules) {
            if (entry == null) continue;
            String s = entry.trim();
            if (s.isEmpty()) continue;
            if (s.startsWith("#")) {
                resolveInto(out, s, visited);
            } else {
                applyRule(out, s, tagRegistry);
            }
        }
    }

    private static void applyRule(EnumSet<Material> out, String s, String tagRegistry) {
        if (s.isEmpty()) return;
        if (s.startsWith("@")) {
            addVanillaTag(out, s.substring(1).trim(), tagRegistry);
        } else if (startsWithIgnoreCase(s, "suffix:")) {
            String suffix = s.substring(7).trim().toUpperCase(Locale.ROOT);
            if (!suffix.isEmpty()) {
                for (Material m : NON_LEGACY_MATERIALS) {
                    if (m.name().endsWith(suffix)) out.add(m);
                }
            }
        } else if (startsWithIgnoreCase(s, "prefix:")) {
            String prefix = s.substring(7).trim().toUpperCase(Locale.ROOT);
            if (!prefix.isEmpty()) {
                for (Material m : NON_LEGACY_MATERIALS) {
                    if (m.name().startsWith(prefix)) out.add(m);
                }
            }
        } else if ("air".equalsIgnoreCase(s)) {
            for (Material m : AIR_MATERIALS) {
                out.add(m);
            }
        } else {
            Material exact = Material.matchMaterial(s);
            if (exact != null) out.add(exact);
        }
    }

    private static boolean startsWithIgnoreCase(String value, String prefix) {
        return value.length() >= prefix.length() && value.regionMatches(true, 0, prefix, 0, prefix.length());
    }

    private static String normalizeGroupId(String raw) {
        return raw.trim().toLowerCase(Locale.ROOT).replace('-', '_');
    }
}
