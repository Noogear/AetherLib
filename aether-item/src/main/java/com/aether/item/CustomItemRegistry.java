package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.reflect.Method;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Central registry of {@link CustomItemProvider}s with zero-compile-dependency reflective bridges
 * for CraftEngine, ItemsAdder, Nexo, and Oraxen.
 */
public final class CustomItemRegistry {

    private static final ConcurrentHashMap<String, CustomItemProvider> BY_PREFIX = new ConcurrentHashMap<>();
    private static final Set<CustomItemProvider> PROVIDERS = ConcurrentHashMap.newKeySet();
    private static final AtomicBoolean BUILTINS_REGISTERED = new AtomicBoolean(false);

    private CustomItemRegistry() {
    }

    public static void ensureBuiltInsRegistered() {
        if (BUILTINS_REGISTERED.compareAndSet(false, true)) {
            register(new CraftEngineReflectiveProvider());
            register(new ItemsAdderReflectiveProvider());
            register(new NexoReflectiveProvider());
            register(new OraxenReflectiveProvider());
        }
    }

    public static void register(CustomItemProvider provider) {
        Objects.requireNonNull(provider, "provider");
        PROVIDERS.add(provider);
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

    /**
     * Resolves a namespaced custom item spec like {@code craftengine:my:item}, {@code ce:my:item},
     * {@code itemsadder:ns:id}, {@code nexo:id}, or {@code oraxen:id}.
     */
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
     * Identifies an {@link ItemStack} across all active providers, returning {@code "<namespace>:<id>"}
     * (e.g. {@code "craftengine:custom:chest"}), or {@code null} if it is a vanilla item.
     */
    public static @Nullable String identify(@Nullable ItemStack stack) {
        if (stack == null || stack.getType().isAir()) {
            return null;
        }
        ensureBuiltInsRegistered();
        for (CustomItemProvider provider : PROVIDERS) {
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

    /**
     * Checks whether an {@link ItemStack} matches a custom item spec like {@code craftengine:ns:id}
     * or {@code ce:ns:id}.
     */
    public static boolean matches(@Nullable ItemStack stack, @Nullable String spec) {
        if (stack == null || stack.getType().isAir() || spec == null || spec.isBlank()) {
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

    private static boolean isPluginEnabled(String name) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
    }

    private static final class CraftEngineReflectiveProvider implements CustomItemProvider {
        @Override public String namespace() { return "craftengine"; }
        @Override public Collection<String> aliases() { return List.of("ce"); }
        @Override public boolean isAvailable() { return isPluginEnabled("CraftEngine"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            try {
                Class<?> keyCls = Class.forName("net.momirealms.craftengine.core.util.Key");
                Method keyOf = keyCls.getMethod("of", String.class);
                Object key = keyOf.invoke(null, itemId);
                Class<?> itemsCls = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
                Object customItem = itemsCls.getMethod("byId", keyCls).invoke(null, key);
                if (customItem == null) {
                    return null;
                }
                for (Method m : customItem.getClass().getMethods()) {
                    if ("buildItemStack".equals(m.getName()) && m.getParameterCount() == 0) {
                        Object res = m.invoke(customItem);
                        if (res instanceof ItemStack stack) {
                            return stack;
                        }
                    }
                }
            } catch (Throwable ignored) {
            }
            return null;
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            try {
                Class<?> itemsCls = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineItems");
                Object key = itemsCls.getMethod("getCustomItemId", ItemStack.class).invoke(null, stack);
                return key != null ? key.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static final class ItemsAdderReflectiveProvider implements CustomItemProvider {
        @Override public String namespace() { return "itemsadder"; }
        @Override public Collection<String> aliases() { return List.of("ia"); }
        @Override public boolean isAvailable() { return isPluginEnabled("ItemsAdder"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            try {
                Class<?> csCls = Class.forName("dev.lone.itemsadder.api.CustomStack");
                Object cs = csCls.getMethod("getInstance", String.class).invoke(null, itemId);
                if (cs == null) {
                    return null;
                }
                Object stack = csCls.getMethod("getItemStack").invoke(cs);
                return stack instanceof ItemStack is ? is : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            try {
                Class<?> csCls = Class.forName("dev.lone.itemsadder.api.CustomStack");
                Object cs = csCls.getMethod("byItemStack", ItemStack.class).invoke(null, stack);
                if (cs == null) {
                    return null;
                }
                Object id = csCls.getMethod("getNamespacedID").invoke(cs);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static final class NexoReflectiveProvider implements CustomItemProvider {
        @Override public String namespace() { return "nexo"; }
        @Override public boolean isAvailable() { return isPluginEnabled("Nexo"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            try {
                Class<?> itemsCls = Class.forName("com.nexomc.nexo.api.NexoItems");
                Object builder = itemsCls.getMethod("itemFromId", String.class).invoke(null, itemId);
                if (builder == null) {
                    return null;
                }
                Object stack = builder.getClass().getMethod("build").invoke(builder);
                return stack instanceof ItemStack is ? is : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            try {
                Class<?> itemsCls = Class.forName("com.nexomc.nexo.api.NexoItems");
                Object id = itemsCls.getMethod("idFromItem", ItemStack.class).invoke(null, stack);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }

    private static final class OraxenReflectiveProvider implements CustomItemProvider {
        @Override public String namespace() { return "oraxen"; }
        @Override public boolean isAvailable() { return isPluginEnabled("Oraxen"); }

        @Override
        public @Nullable ItemStack buildItem(String itemId) {
            try {
                Class<?> itemsCls = Class.forName("io.th0rgal.oraxen.api.OraxenItems");
                Object builder = itemsCls.getMethod("getItemById", String.class).invoke(null, itemId);
                if (builder == null) {
                    return null;
                }
                Object stack = builder.getClass().getMethod("build").invoke(builder);
                return stack instanceof ItemStack is ? is : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public @Nullable String identifyItem(ItemStack stack) {
            try {
                Class<?> itemsCls = Class.forName("io.th0rgal.oraxen.api.OraxenItems");
                Object id = itemsCls.getMethod("getIdByItem", ItemStack.class).invoke(null, stack);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }
    }
}
