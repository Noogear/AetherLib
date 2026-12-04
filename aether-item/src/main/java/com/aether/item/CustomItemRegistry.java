package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.persistence.PersistentDataContainer;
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
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * High-performance central registry of {@link CustomItemProvider}s with cached {@link MethodHandle}s,
 * CraftEngine-first priority, and metadata/PDC fast-path short-circuiting for vanilla items.
 */
public final class CustomItemRegistry {

    private static final ConcurrentHashMap<String, CustomItemProvider> BY_PREFIX = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<CustomItemProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private static final AtomicBoolean BUILTINS_REGISTERED = new AtomicBoolean(false);

    private CustomItemRegistry() {
    }

    public static void ensureBuiltInsRegistered() {
        if (BUILTINS_REGISTERED.compareAndSet(false, true)) {
            register(new CraftEngineProvider());
            register(new ItemsAdderProvider());
            register(new NexoProvider());
            register(new OraxenProvider());
        }
    }

    public static void invalidateCache() {
        CraftEngineProvider.invalidate();
        ItemsAdderProvider.invalidate();
        NexoProvider.invalidate();
        OraxenProvider.invalidate();
    }

    public static void register(CustomItemProvider provider) {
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
    }

    public static void unregister(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            return;
        }
        CustomItemProvider removed = BY_PREFIX.remove(namespace.trim().toLowerCase(Locale.ROOT));
        if (removed != null) {
            PROVIDERS.remove(removed);
            BY_PREFIX.entrySet().removeIf(e -> e.getValue() == removed);
        }
    }

    public static Collection<CustomItemProvider> providers() {
        ensureBuiltInsRegistered();
        return Collections.unmodifiableSet(new LinkedHashSet<>(PROVIDERS));
    }

    public static boolean hasPrefix(@Nullable String spec) {
        if (spec == null || spec.isBlank()) {
            return false;
        }
        ensureBuiltInsRegistered();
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
        ensureBuiltInsRegistered();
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

    /**
     * Identifies an {@link ItemStack} across active providers (CraftEngine first),
     * short-circuiting immediately when the stack has no {@link ItemMeta}.
     */
    public static @Nullable String identify(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta()) {
            return null;
        }
        ensureBuiltInsRegistered();
        for (int i = 0, len = PROVIDERS.size(); i < len; i++) {
            CustomItemProvider provider = PROVIDERS.get(i);
            if (!provider.isAvailable()) {
                continue;
            }
            try {
                String id = provider.identifyItem(stack);
                if (id != null && !id.isBlank()) {
                    return provider.namespace() + ":" + id;
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static boolean matches(@Nullable ItemStack stack, @Nullable String spec) {
        if (stack == null || stack.getType().isAir() || !stack.hasItemMeta() || spec == null || spec.isBlank()) {
            return false;
        }
        ensureBuiltInsRegistered();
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

    private static boolean hasPdcNamespace(ItemStack stack, String expectedNamespace) {
        ItemMeta meta = stack.getItemMeta();
        if (meta == null) {
            return false;
        }
        PersistentDataContainer pdc = meta.getPersistentDataContainer();
        if (pdc.isEmpty()) {
            return false;
        }
        for (var key : pdc.getKeys()) {
            if (expectedNamespace.equals(key.getNamespace())) {
                return true;
            }
        }
        return false;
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

    private static final class NexoProvider implements CustomItemProvider {
        private record Handles(MethodHandle itemFromId, MethodHandle builderBuild, MethodHandle idFromItem) {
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
                        lookup.unreflect(idFromItemM)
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
            if (!hasPdcNamespace(stack, "nexo")) {
                return null;
            }
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object id = h.idFromItem.invoke(stack);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static final class OraxenProvider implements CustomItemProvider {
        private record Handles(MethodHandle getItemById, MethodHandle builderBuild, MethodHandle getIdByItem) {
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
                        lookup.unreflect(getIdByItemM)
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
            if (!hasPdcNamespace(stack, "oraxen")) {
                return null;
            }
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object id = h.getIdByItem.invoke(stack);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
