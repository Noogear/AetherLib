package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicLong;

/**
 * High-performance central registry of {@link CustomItemProvider}s with cached {@link MethodHandle}s,
 * CraftEngine-first priority, and metadata/PDC fast-path short-circuiting for vanilla items.
 */
public final class CustomItemRegistry {

    private static final ConcurrentHashMap<String, CustomItemProvider> BY_PREFIX = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<CustomItemProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private record ActiveProviders(long epoch, long expiresAt, CustomItemProvider[] providers) {}
    private static volatile @Nullable ActiveProviders active;
    private static final AtomicLong EPOCH = new AtomicLong();

    private CustomItemRegistry() {
    }

    static {
        register(new CraftEngineProvider());
        register(new ItemsAdderProvider());
        register(new NexoProvider());
        register(new OraxenProvider());
    }

    public static long epoch() {
        return EPOCH.get();
    }

    public static @Nullable String normalizeId(@Nullable String rawId) {
        if (rawId == null) {
            return null;
        }
        String id = rawId.trim().toLowerCase(Locale.ROOT);
        int separator = id.indexOf(':');
        if (separator <= 0 || separator == id.length() - 1) {
            return id;
        }
        var provider = BY_PREFIX.get(id.substring(0, separator).trim());
        return provider == null ? id : provider.namespace().toLowerCase(Locale.ROOT) + ":" + id.substring(separator + 1).trim();
    }

    public static void invalidateCache() {
        CraftEngineProvider.invalidate();
        ItemsAdderProvider.invalidate();
        NexoProvider.invalidate();
        OraxenProvider.invalidate();
        EPOCH.incrementAndGet();
    }

    public static synchronized void register(CustomItemProvider provider) {
        Objects.requireNonNull(provider, "provider");
        if (!PROVIDERS.contains(provider)) {
            PROVIDERS.add(provider);
        }
        BY_PREFIX.put(provider.namespace().trim().toLowerCase(Locale.ROOT), provider);
        for (String alias : provider.aliases()) {
            if (alias != null && !alias.isBlank()) {
                BY_PREFIX.put(alias.trim().toLowerCase(Locale.ROOT), provider);
            }
        }
        EPOCH.incrementAndGet();
    }

    public static synchronized void unregister(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return;
        }
        CustomItemProvider removed = BY_PREFIX.remove(namespace.trim().toLowerCase(Locale.ROOT));
        if (removed != null) {
            PROVIDERS.remove(removed);
            BY_PREFIX.entrySet().removeIf(e -> e.getValue() == removed);
            EPOCH.incrementAndGet();
        }
    }

    public static Collection<CustomItemProvider> providers() {
        return Collections.unmodifiableSet(new LinkedHashSet<>(PROVIDERS));
    }

    public static boolean hasPrefix(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return false;
        }
        int idx = spec.indexOf(':');
        if (idx <= 0) {
            return false;
        }
        String prefix = spec.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        return BY_PREFIX.containsKey(prefix);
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
        CustomItemProvider provider = BY_PREFIX.get(prefix);
        if (provider == null || !provider.isAvailable()) {
            return null;
        }
        try {
            return provider.buildItem(id);
        } catch (Throwable ignored) {
            return null;
        }
    }

    private static CustomItemProvider[] activeProviders() {
        long now = System.currentTimeMillis();
        ActiveProviders snapshot = active;
        if (snapshot != null && snapshot.epoch() == epoch() && snapshot.expiresAt() > now) {
            return snapshot.providers();
        }
        synchronized (CustomItemRegistry.class) {
            snapshot = active;
            long revision = epoch();
            if (snapshot == null || snapshot.epoch() != revision || snapshot.expiresAt() <= now) {
                var providers = PROVIDERS.stream().filter(CustomItemProvider::isAvailable).toArray(CustomItemProvider[]::new);
                snapshot = new ActiveProviders(revision, now + 5000L, providers);
                active = snapshot;
            }
            return snapshot.providers();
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
        var available = activeProviders();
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

    public static boolean matches(@Nullable ItemStack stack, @Nullable String spec) {
        if (stack == null || ItemComponents.isAir(stack.getType()) || spec == null || spec.isBlank()) {
            return false;
        }
        if (Bukkit.getServer() != null && !ItemComponents.hasComponentOverrides(stack)) {
            return false;
        }
        if (activeProviders().length == 0) {
            return false;
        }
        String trimmed = spec.trim();
        int idx = trimmed.indexOf(':');
        if (idx <= 0 || idx >= trimmed.length() - 1) {
            return false;
        }
        String prefix = trimmed.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String expectedId = trimmed.substring(idx + 1).trim();
        CustomItemProvider provider = BY_PREFIX.get(prefix);
        if (provider == null || !provider.isAvailable()) {
            return false;
        }
        try {
            String actual = provider.identifyItem(stack);
            return actual != null && actual.equalsIgnoreCase(expectedId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    private static boolean isPluginEnabled(String name) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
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
        @Override public boolean isAvailable() { return isPluginEnabled("CraftEngine"); }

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

    private static final class ItemsAdderProvider implements CustomItemProvider {
        private record Handles(
                MethodHandle getInstance,
                MethodHandle getItemStack,
                MethodHandle byItemStack,
                MethodHandle getNamespacedId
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
                Class<?> csCls = Class.forName("dev.lone.itemsadder.api.CustomStack");
                Handles created = new Handles(
                        lookup.findStatic(csCls, "getInstance", MethodType.methodType(csCls, String.class)),
                        lookup.findVirtual(csCls, "getItemStack", MethodType.methodType(ItemStack.class)),
                        lookup.findStatic(csCls, "byItemStack", MethodType.methodType(csCls, ItemStack.class)),
                        lookup.findVirtual(csCls, "getNamespacedID", MethodType.methodType(String.class))
                );
                handles = created;
                return created;
            } catch (Throwable ignored) {
                failed = true;
                return null;
            }
        }

        @Override public String namespace() { return "itemsadder"; }
        @Override public Collection<String> aliases() { return List.of("ia"); }
        @Override public boolean isAvailable() { return isPluginEnabled("ItemsAdder"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object cs = h.getInstance.invoke(itemId);
                if (cs == null) return null;
                return (ItemStack) h.getItemStack.invoke(cs);
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object cs = h.byItemStack.invoke(stack);
                if (cs == null) return null;
                return (String) h.getNamespacedId.invoke(cs);
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static @Nullable org.bukkit.NamespacedKey identityKey(Class<?> type) {
        try {
            var field = type.getDeclaredField("ITEM_ID");
            if (field.trySetAccessible() && field.get(null) instanceof org.bukkit.NamespacedKey key) {
                return key;
            }
        } catch (ReflectiveOperationException | RuntimeException ignored) {
        }
        return null;
    }

    private static final class NexoProvider implements CustomItemProvider {
        private record Handles(MethodHandle itemFromId, MethodHandle builderBuild, MethodHandle idFromItem, @Nullable org.bukkit.NamespacedKey identityKey) {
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
                Class<?> itemsCls = Class.forName("com.nexomc.nexo.api.NexoItems");
                Method itemFromIdM = itemsCls.getMethod("itemFromId", String.class);
                Method buildM = itemFromIdM.getReturnType().getMethod("build");
                Method idFromItemM = itemsCls.getMethod("idFromItem", ItemStack.class);
                Handles created = new Handles(
                        lookup.unreflect(itemFromIdM),
                        lookup.unreflect(buildM),
                        lookup.unreflect(idFromItemM), identityKey(itemsCls)
                );
                handles = created;
                return created;
            } catch (Throwable ignored) {
                failed = true;
                return null;
            }
        }

        @Override public String namespace() { return "nexo"; }
        @Override public boolean isAvailable() { return isPluginEnabled("Nexo"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object builder = h.itemFromId.invoke(itemId);
                if (builder == null) return null;
                Object stack = h.builderBuild.invoke(builder);
                return stack instanceof ItemStack is ? is : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            Handles h = resolve();
            if (h == null || (h.identityKey() == null
                    ? !ItemComponents.hasPdcNamespace(stack, "nexo")
                    : !ItemComponents.hasPdcKey(stack, h.identityKey()))) {
                return null;
            }
            try {
                Object id = h.idFromItem.invoke(stack);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static final class OraxenProvider implements CustomItemProvider {
        private record Handles(MethodHandle getItemById, MethodHandle builderBuild, MethodHandle getIdByItem, @Nullable org.bukkit.NamespacedKey identityKey) {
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
                Class<?> itemsCls = Class.forName("io.th0rgal.oraxen.api.OraxenItems");
                Method getByIdM = itemsCls.getMethod("getItemById", String.class);
                Method buildM = getByIdM.getReturnType().getMethod("build");
                Method getIdByItemM = itemsCls.getMethod("getIdByItem", ItemStack.class);
                Handles created = new Handles(
                        lookup.unreflect(getByIdM),
                        lookup.unreflect(buildM),
                        lookup.unreflect(getIdByItemM), identityKey(itemsCls)
                );
                handles = created;
                return created;
            } catch (Throwable ignored) {
                failed = true;
                return null;
            }
        }

        @Override public String namespace() { return "oraxen"; }
        @Override public boolean isAvailable() { return isPluginEnabled("Oraxen"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object builder = h.getItemById.invoke(itemId);
                if (builder == null) return null;
                Object stack = h.builderBuild.invoke(builder);
                return stack instanceof ItemStack is ? is : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            Handles h = resolve();
            if (h == null || (h.identityKey() == null
                    ? !ItemComponents.hasPdcNamespace(stack, "oraxen")
                    : !ItemComponents.hasPdcKey(stack, h.identityKey()))) {
                return null;
            }
            try {
                Object id = h.getIdByItem.invoke(stack);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
