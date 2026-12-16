package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.Locale;

/**
 * High-performance central registry of {@link CustomItemProvider}s with cached {@link MethodHandle}s,
 * CraftEngine-first priority, and metadata/PDC fast-path short-circuiting for vanilla items.
 */
public final class CustomItemRegistry {

    private static final NamespacedProviderRegistry<CustomItemProvider> REGISTRY = new NamespacedProviderRegistry<>(
            CustomItemProvider::namespace,
            CustomItemProvider::aliases,
            CustomItemProvider::isAvailable,
            CustomItemProvider[]::new
    );

    private CustomItemRegistry() {
    }

    static {
        register(new CraftEngineProvider());
    }

    public static long epoch() {
        return REGISTRY.epoch();
    }

    public static @Nullable String normalizeId(@Nullable String rawId) {
        return REGISTRY.normalizeId(rawId);
    }

    public static void invalidateCache() {
        CraftEngineProvider.invalidate();
        REGISTRY.bumpEpoch();
    }

    public static void register(CustomItemProvider provider) {
        REGISTRY.register(provider);
    }

    public static void unregister(String namespace) {
        REGISTRY.unregister(namespace);
    }

    public static Collection<CustomItemProvider> providers() {
        return REGISTRY.providers();
    }

    public static java.util.Map<String, List<String>> knownItemIdsByNamespace() {
        var result = new java.util.LinkedHashMap<String, List<String>>();
        for (CustomItemProvider provider : REGISTRY.providers()) {
            if (!provider.isAvailable()) continue;
            try {
                var ids = provider.knownItemIds();
                if (ids != null && !ids.isEmpty()) {
                    result.put(provider.namespace(), ids.stream().filter(s -> s != null && !s.isBlank()).sorted().toList());
                }
            } catch (Throwable ignored) {
            }
        }
        return java.util.Collections.unmodifiableMap(result);
    }

    public static boolean hasPrefix(@Nullable String spec) {
        return REGISTRY.hasPrefix(spec);
    }

    public static @Nullable ItemStack build(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return null;
        }
        String trimmed = spec.trim();
        int idx = trimmed.indexOf(':');
        if (idx <= 0 || idx >= trimmed.length() - 1) {
            return null;
        }
        String prefix = trimmed.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String id = trimmed.substring(idx + 1).trim();
        CustomItemProvider provider = REGISTRY.byPrefix(prefix);
        if (provider == null || !provider.isAvailable()) {
            return null;
        }
        try {
            return provider.buildItem(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    /**
     * Identifies an {@link ItemStack} across active providers (CraftEngine first),
     * short-circuiting immediately when a live stack has no component overrides.
     */
    public static @Nullable String identify(@Nullable ItemStack stack) {
        return identify(stack, null);
    }

    public static @Nullable String identify(@Nullable ItemStack stack, @Nullable java.util.Set<String> namespaces) {
        var available = REGISTRY.activeProviders();
        if (available.length == 0 || stack == null || ItemComponents.isAir(stack.getType())) {
            return null;
        }
        if (Bukkit.getServer() != null && !ItemComponents.hasComponentOverrides(stack)) {
            return null;
        }
        for (CustomItemProvider provider : available) {
            if (namespaces != null && !namespaces.contains(provider.namespace().toLowerCase(Locale.ROOT))) {
                continue;
            }
            try {
                String id = provider.identifyItem(stack);
                if (id != null && !id.isBlank()) {
                    return provider.namespace().trim().toLowerCase(Locale.ROOT) + ":" + id.trim().toLowerCase(Locale.ROOT);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    static java.util.Set<String> namespaces(Collection<String> normalizedIds) {
        var namespaces = new java.util.HashSet<String>();
        for (String id : normalizedIds) {
            int separator = id.indexOf(':');
            if (separator > 0) {
                namespaces.add(id.substring(0, separator));
            }
        }
        return java.util.Set.copyOf(namespaces);
    }

    static boolean matchesWithoutIdentification(String normalizedId) {
        int separator = normalizedId.indexOf(':');
        if (separator <= 0) return false;
        var provider = REGISTRY.byPrefix(normalizedId.substring(0, separator));
        return provider != null && provider.matchesPlainItems();
    }

    public static boolean matches(@Nullable ItemStack stack, @Nullable String spec) {
        if (stack == null || ItemComponents.isAir(stack.getType()) || spec == null || spec.isBlank()) {
            return false;
        }
        String trimmed = spec.trim();
        int idx = trimmed.indexOf(':');
        if (idx <= 0 || idx >= trimmed.length() - 1) {
            return false;
        }
        String prefix = trimmed.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String expectedId = trimmed.substring(idx + 1).trim();
        CustomItemProvider provider = REGISTRY.byPrefix(prefix);
        if (provider == null || !provider.isAvailable() || !provider.matchesPlainItems()
                && Bukkit.getServer() != null && !ItemComponents.hasComponentOverrides(stack)) {
            return false;
        }
        try {
            return provider.matchesItem(stack, expectedId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static final class CraftEngineProvider implements CustomItemProvider {
        private record Handles(
                MethodHandle keyOf,
                MethodHandle byId,
                MethodHandle getCustomItemId,
                @Nullable MethodHandle buildItemStack
        ) {
        }

        private static volatile @Nullable Handles handles;
        private static volatile boolean failed;

        static void invalidate() {
            handles = null;
            failed = false;
        }

        private static @Nullable Handles resolve() {
            Handles h = handles;
            if (h != null) return h;
            if (failed) return null;
            try {
                MethodHandles.Lookup lookup = MethodHandles.publicLookup();
                Class<?> keyCls = Class.forName("net.momirealms.craftengine.core.util.Key");
                MethodHandle keyOf = lookup.findStatic(keyCls, "of", MethodType.methodType(keyCls, String.class));
                Class<?> itemsCls = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
                Method byIdMethod = itemsCls.getMethod("byId", keyCls);
                MethodHandle byId = lookup.unreflect(byIdMethod);
                Method getIdMethod = itemsCls.getMethod("getCustomItemId", ItemStack.class);
                MethodHandle getId = lookup.unreflect(getIdMethod);

                MethodHandle buildHandle = null;
                Class<?> itemType = byIdMethod.getReturnType();
                for (Method m : itemType.getMethods()) {
                    if (("buildItemStack".equals(m.getName()) || "buildBukkitItem".equals(m.getName()))
                            && m.getParameterCount() == 0
                            && ItemStack.class.isAssignableFrom(m.getReturnType())) {
                        buildHandle = lookup.unreflect(m);
                        break;
                    }
                }
                Handles created = new Handles(keyOf, byId, getId, buildHandle);
                handles = created;
                return created;
            } catch (Throwable ignored) {
                failed = true;
                return null;
            }
        }

        @Override public String namespace() { return "craftengine"; }
        @Override public Collection<String> aliases() { return List.of("ce"); }
        @Override public boolean isAvailable() { return NamespacedProviderRegistry.isPluginEnabled("CraftEngine"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object key = h.keyOf.invoke(itemId);
                Object customItem = h.byId.invoke(key);
                if (customItem == null) return null;
                if (h.buildItemStack != null) {
                    Object res = h.buildItemStack.invoke(customItem);
                    return res instanceof ItemStack s ? s : null;
                }
                for (Method m : customItem.getClass().getMethods()) {
                    if (("buildItemStack".equals(m.getName()) || "buildBukkitItem".equals(m.getName()))
                            && m.getParameterCount() == 0) {
                        Object res = m.invoke(customItem);
                        if (res instanceof ItemStack s) return s;
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        @Override
        public Collection<String> knownItemIds() {
            try {
                Class<?> itemsCls = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
                for (String methodName : List.of("loadedItems", "items")) {
                    try {
                        Method m = itemsCls.getMethod(methodName);
                        Object raw = m.invoke(null);
                        if (raw instanceof java.util.Map<?, ?> map) {
                            return map.keySet().stream().map(Object::toString).toList();
                        }
                        if (raw instanceof Collection<?> col) {
                            return col.stream().map(Object::toString).toList();
                        }
                    } catch (NoSuchMethodException ignored) {
                    }
                }
            } catch (Throwable ignored) {
            }
            return List.of();
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object key = h.getCustomItemId.invoke(stack);
                return key != null ? key.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
