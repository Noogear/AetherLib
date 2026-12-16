package com.aether.item;

import org.bukkit.Location;
import org.bukkit.block.Block;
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
 * High-performance central registry of {@link CustomBlockProvider}s with cached {@link MethodHandle}s
 * and CraftEngine-first priority for fast custom block matching, material replacement, and drop lookup.
 */
public final class CustomBlockRegistry {

    private static final NamespacedProviderRegistry<CustomBlockProvider> REGISTRY = new NamespacedProviderRegistry<>(
            CustomBlockProvider::namespace,
            CustomBlockProvider::aliases,
            CustomBlockProvider::isAvailable,
            CustomBlockProvider[]::new
    );

    private CustomBlockRegistry() {
    }

    static {
        register(new CraftEngineBlockProvider());
    }

    public static long epoch() {
        return REGISTRY.epoch();
    }

    public static @Nullable String normalizeId(@Nullable String rawId) {
        return REGISTRY.normalizeId(rawId);
    }

    public static void invalidateCache() {
        CraftEngineBlockProvider.invalidate();
        REGISTRY.bumpEpoch();
    }

    public static void register(CustomBlockProvider provider) {
        REGISTRY.register(provider);
    }

    public static void unregister(String namespace) {
        REGISTRY.unregister(namespace);
    }

    public static Collection<CustomBlockProvider> providers() {
        return REGISTRY.providers();
    }

    public static boolean hasPrefix(@Nullable String spec) {
        return REGISTRY.hasPrefix(spec);
    }

    /**
     * Identifies a placed block across active providers (CraftEngine first), returning
     * {@code "<namespace>:<id>"} or {@code null} if it is a vanilla block.
     */
    public static @Nullable String identify(@Nullable Block block) {
        if (block == null || block.getType().isAir()) {
            return null;
        }
        for (CustomBlockProvider provider : REGISTRY.activeProviders()) {
            try {
                String id = provider.identifyBlock(block);
                if (id != null && !id.isBlank()) {
                    return provider.namespace().trim().toLowerCase(Locale.ROOT) + ":" + id.trim().toLowerCase(Locale.ROOT);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    public static boolean isCustomBlock(@Nullable Block block) {
        return identify(block) != null;
    }

    public static boolean matches(@Nullable Block block, @Nullable String spec) {
        if (block == null || block.getType().isAir() || spec == null || spec.isBlank()) {
            return false;
        }
        String trimmed = spec.trim();
        int idx = trimmed.indexOf(':');
        if (idx <= 0 || idx >= trimmed.length() - 1) {
            return false;
        }
        String prefix = trimmed.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String expectedId = trimmed.substring(idx + 1).trim();
        CustomBlockProvider provider = REGISTRY.byPrefix(prefix);
        if (provider == null || !provider.isAvailable()) {
            return false;
        }
        try {
            String actual = provider.identifyBlock(block);
            return actual != null && actual.equalsIgnoreCase(expectedId);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Places or replaces a block at {@code location} using a namespaced spec
     * (e.g. {@code ce:my:ore} / {@code craftengine:my:ore}).
     */
    public static boolean place(@Nullable Location location, @Nullable String spec) {
        if (location == null || location.getWorld() == null || spec == null || spec.isBlank()) {
            return false;
        }
        String trimmed = spec.trim();
        int idx = trimmed.indexOf(':');
        if (idx <= 0 || idx >= trimmed.length() - 1) {
            return false;
        }
        String prefix = trimmed.substring(0, idx).trim().toLowerCase(Locale.ROOT);
        String id = trimmed.substring(idx + 1).trim();
        CustomBlockProvider provider = REGISTRY.byPrefix(prefix);
        if (provider == null || !provider.isAvailable()) {
            return false;
        }
        try {
            return provider.placeBlock(location, id);
        } catch (Throwable ignored) {
            return false;
        }
    }

    /**
     * Cleanly removes a custom block if owned by an active provider.
     *
     * @return {@code true} if a custom block provider handled removal; {@code false} if vanilla
     */
    public static boolean remove(@Nullable Block block) {
        if (block == null || block.getType().isAir()) {
            return false;
        }
        for (CustomBlockProvider provider : REGISTRY.activeProviders()) {
            try {
                if (provider.identifyBlock(block) != null) {
                    return provider.removeBlock(block);
                }
            } catch (Throwable ignored) {
            }
        }
        return false;
    }

    /**
     * Resolves drops for a placed custom block, or {@code null} if the block is vanilla.
     */
    public static @Nullable List<ItemStack> resolveDrops(@Nullable Block block, @Nullable ItemStack tool) {
        if (block == null || block.getType().isAir()) {
            return null;
        }
        for (CustomBlockProvider provider : REGISTRY.activeProviders()) {
            try {
                String id = provider.identifyBlock(block);
                if (id != null && !id.isBlank()) {
                    return provider.resolveDrops(block, id, tool);
                }
            } catch (Throwable ignored) {
            }
        }
        return null;
    }

    private static final class CraftEngineBlockProvider implements CustomBlockProvider {
        private record Handles(
                MethodHandle keyOf,
                MethodHandle getCustomBlockState,
                MethodHandle stateIsEmpty,
                MethodHandle stateOwner,
                MethodHandle holderValue,
                MethodHandle blockId,
                MethodHandle keyAsString,
                MethodHandle byId,
                MethodHandle defaultState,
                MethodHandle place,
                MethodHandle remove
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
                MethodHandle keyAsString = lookup.findVirtual(keyCls, "asString", MethodType.methodType(String.class));

                Class<?> blocksCls = Class.forName("net.momirealms.craftengine.bukkit.api.CraftEngineBlocks");
                Method getStateM = blocksCls.getMethod("getCustomBlockState", Block.class);
                Class<?> stateCls = getStateM.getReturnType();
                MethodHandle getState = lookup.unreflect(getStateM);
                MethodHandle stateIsEmpty = lookup.findVirtual(stateCls, "isEmpty", MethodType.methodType(boolean.class));
                Method ownerM = stateCls.getMethod("owner");
                MethodHandle stateOwner = lookup.unreflect(ownerM);
                Class<?> holderCls = ownerM.getReturnType();
                Method valueM = holderCls.getMethod("value");
                MethodHandle holderValue = lookup.unreflect(valueM);

                Method byIdM = blocksCls.getMethod("byId", keyCls);
                Class<?> defCls = byIdM.getReturnType();
                MethodHandle byId = lookup.unreflect(byIdM);
                MethodHandle blockId = lookup.unreflect(defCls.getMethod("id"));
                MethodHandle defaultState = lookup.unreflect(defCls.getMethod("defaultState"));
                MethodHandle place = lookup.unreflect(blocksCls.getMethod("place", Location.class, stateCls, boolean.class));
                MethodHandle remove = lookup.unreflect(blocksCls.getMethod("remove", Block.class));

                Handles created = new Handles(
                        keyOf, getState, stateIsEmpty, stateOwner, holderValue,
                        blockId, keyAsString, byId, defaultState, place, remove
                );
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
        public @Nullable String identifyBlock(Block block) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object state = h.getCustomBlockState.invoke(block);
                if (state == null || (boolean) h.stateIsEmpty.invoke(state)) {
                    return null;
                }
                Object holder = h.stateOwner.invoke(state);
                if (holder == null) return null;
                Object def = h.holderValue.invoke(holder);
                if (def == null) return null;
                Object key = h.blockId.invoke(def);
                return key != null ? (String) h.keyAsString.invoke(key) : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public boolean placeBlock(Location location, String blockId) {
            Handles h = resolve();
            if (h == null) return false;
            try {
                Object key = h.keyOf.invoke(blockId);
                Object def = h.byId.invoke(key);
                if (def == null) return false;
                Object state = h.defaultState.invoke(def);
                Object placed = h.place.invoke(location, state, false);
                return !(placed instanceof Boolean b) || b;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public boolean removeBlock(Block block) {
            Handles h = resolve();
            if (h == null) return false;
            try {
                Object removed = h.remove.invoke(block);
                return !(removed instanceof Boolean b) || b;
            } catch (Throwable ignored) {
                return false;
            }
        }
    }
}
