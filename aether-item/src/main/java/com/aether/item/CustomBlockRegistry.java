package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.Material;
import org.bukkit.block.Block;
import org.bukkit.inventory.ItemStack;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.lang.invoke.MethodHandle;
import java.lang.invoke.MethodHandles;
import java.lang.invoke.MethodType;
import java.lang.reflect.Method;
import java.util.ArrayList;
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
 * High-performance central registry of {@link CustomBlockProvider}s with cached {@link MethodHandle}s
 * and CraftEngine-first priority for fast custom block matching, material replacement, and drop lookup.
 */
public final class CustomBlockRegistry {

    private static final ConcurrentHashMap<String, CustomBlockProvider> BY_PREFIX = new ConcurrentHashMap<>();
    private static final CopyOnWriteArrayList<CustomBlockProvider> PROVIDERS = new CopyOnWriteArrayList<>();
    private record ActiveProviders(long epoch, long expiresAt, CustomBlockProvider[] providers) {}
    private static volatile @Nullable ActiveProviders active;
    private static final AtomicLong EPOCH = new AtomicLong();

    private CustomBlockRegistry() {
    }

    static {
        register(new CraftEngineBlockProvider());
        register(new ItemsAdderBlockProvider());
        register(new NexoBlockProvider());
        register(new OraxenBlockProvider());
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
        CraftEngineBlockProvider.invalidate();
        ItemsAdderBlockProvider.invalidate();
        NexoBlockProvider.invalidate();
        OraxenBlockProvider.invalidate();
        EPOCH.incrementAndGet();
    }

    public static synchronized void register(CustomBlockProvider provider) {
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
        CustomBlockProvider removed = BY_PREFIX.remove(namespace.trim().toLowerCase(Locale.ROOT));
        if (removed != null) {
            PROVIDERS.remove(removed);
            BY_PREFIX.entrySet().removeIf(e -> e.getValue() == removed);
            EPOCH.incrementAndGet();
        }
    }

    public static Collection<CustomBlockProvider> providers() {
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

    private static CustomBlockProvider[] activeProviders() {
        long now = System.currentTimeMillis();
        ActiveProviders snapshot = active;
        if (snapshot != null && snapshot.epoch() == epoch() && snapshot.expiresAt() > now) {
            return snapshot.providers();
        }
        synchronized (CustomBlockRegistry.class) {
            snapshot = active;
            long revision = epoch();
            if (snapshot == null || snapshot.epoch() != revision || snapshot.expiresAt() <= now) {
                var providers = PROVIDERS.stream().filter(CustomBlockProvider::isAvailable).toArray(CustomBlockProvider[]::new);
                snapshot = new ActiveProviders(revision, now + 5000L, providers);
                active = snapshot;
            }
            return snapshot.providers();
        }
    }

    /**
     * Identifies a placed block across active providers (CraftEngine first), returning
     * {@code "<namespace>:<id>"} or {@code null} if it is a vanilla block.
     */
    public static @Nullable String identify(@Nullable Block block) {
        if (block == null || block.getType().isAir()) {
            return null;
        }
        for (CustomBlockProvider provider : activeProviders()) {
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
        CustomBlockProvider provider = BY_PREFIX.get(prefix);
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
     * (e.g. {@code ce:my:ore}, {@code itemsadder:ns:ore}, {@code nexo:ruby_ore}, {@code oraxen:ruby_ore}).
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
        CustomBlockProvider provider = BY_PREFIX.get(prefix);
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
        for (CustomBlockProvider provider : PROVIDERS) {
            if (!provider.isAvailable()) {
                continue;
            }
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
        for (CustomBlockProvider provider : activeProviders()) {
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

    private static boolean isPluginEnabled(String name) {
        if (Bukkit.getServer() == null) {
            return false;
        }
        Plugin plugin = Bukkit.getPluginManager().getPlugin(name);
        return plugin != null && plugin.isEnabled();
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
        @Override public boolean isAvailable() { return isPluginEnabled("CraftEngine"); }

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

    private static final class ItemsAdderBlockProvider implements CustomBlockProvider {
        private record Handles(
                MethodHandle byAlreadyPlaced,
                MethodHandle getNamespacedId,
                MethodHandle getInstance,
                MethodHandle place,
                MethodHandle remove,
                @Nullable MethodHandle getLoot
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
                Class<?> cbCls = Class.forName("dev.lone.itemsadder.api.CustomBlock");
                MethodHandle byPlaced = lookup.findStatic(cbCls, "byAlreadyPlaced", MethodType.methodType(cbCls, Block.class));
                MethodHandle getId = lookup.findVirtual(cbCls, "getNamespacedID", MethodType.methodType(String.class));
                MethodHandle getInst = lookup.findStatic(cbCls, "getInstance", MethodType.methodType(cbCls, String.class));
                MethodHandle place = lookup.unreflect(cbCls.getMethod("place", Location.class));
                MethodHandle remove = lookup.findStatic(cbCls, "remove", MethodType.methodType(boolean.class, Location.class));
                MethodHandle getLoot = null;
                try {
                    getLoot = lookup.unreflect(cbCls.getMethod("getLoot", ItemStack.class, boolean.class));
                } catch (Throwable ignored) {
                }
                Handles created = new Handles(byPlaced, getId, getInst, place, remove, getLoot);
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
        public @Nullable String identifyBlock(Block block) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object cb = h.byAlreadyPlaced.invoke(block);
                return cb != null ? (String) h.getNamespacedId.invoke(cb) : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public boolean placeBlock(Location location, String blockId) {
            Handles h = resolve();
            if (h == null) return false;
            try {
                Object cb = h.getInstance.invoke(blockId);
                if (cb == null) return false;
                h.place.invoke(cb, location);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public boolean removeBlock(Block block) {
            Handles h = resolve();
            if (h == null) return false;
            try {
                return (boolean) h.remove.invoke(block.getLocation());
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public List<ItemStack> resolveDrops(Block block, String blockId, @Nullable ItemStack tool) {
            Handles h = resolve();
            if (h != null && h.getLoot != null) {
                try {
                    Object cb = h.byAlreadyPlaced.invoke(block);
                    if (cb != null) {
                        Object raw = h.getLoot.invoke(cb, tool != null ? tool : ItemStack.empty(), false);
                        if (raw instanceof Collection<?> col && !col.isEmpty()) {
                            List<ItemStack> out = new ArrayList<>(col.size());
                            for (Object o : col) {
                                if (o instanceof ItemStack s && !s.getType().isAir()) {
                                    out.add(s);
                                }
                            }
                            if (!out.isEmpty()) {
                                return out;
                            }
                        }
                    }
                } catch (Throwable ignored) {
                }
            }
            return CustomBlockProvider.super.resolveDrops(block, blockId, tool);
        }
    }

    private static final class NexoBlockProvider implements CustomBlockProvider {
        private record Handles(
                MethodHandle customBlockMechanic,
                MethodHandle getItemId,
                MethodHandle place,
                @Nullable MethodHandle remove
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
                Class<?> blocksCls = Class.forName("com.nexomc.nexo.api.NexoBlocks");
                Method mechM = blocksCls.getMethod("customBlockMechanic", Block.class);
                Class<?> mechCls = mechM.getReturnType();
                MethodHandle getItemId = lookup.unreflect(mechCls.getMethod("getItemID"));
                MethodHandle place = lookup.unreflect(blocksCls.getMethod("place", String.class, Location.class));
                MethodHandle remove = null;
                try {
                    remove = lookup.unreflect(blocksCls.getMethod("remove", Location.class));
                } catch (Throwable ignored) {
                }
                Handles created = new Handles(lookup.unreflect(mechM), getItemId, place, remove);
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
        public @Nullable String identifyBlock(Block block) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object mech = h.customBlockMechanic.invoke(block);
                if (mech == null) return null;
                Object id = h.getItemId.invoke(mech);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public boolean placeBlock(Location location, String blockId) {
            Handles h = resolve();
            if (h == null) return false;
            try {
                h.place.invoke(blockId, location);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public boolean removeBlock(Block block) {
            Handles h = resolve();
            if (h != null && h.remove != null) {
                try {
                    h.remove.invoke(block.getLocation());
                    return true;
                } catch (Throwable ignored) {
                }
            }
            block.setType(Material.AIR);
            return true;
        }
    }

    private static final class OraxenBlockProvider implements CustomBlockProvider {
        private record Handles(
                MethodHandle getMechanic,
                MethodHandle getItemId,
                MethodHandle place,
                @Nullable MethodHandle remove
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
                Class<?> blocksCls = Class.forName("io.th0rgal.oraxen.api.OraxenBlocks");
                Method mechM = blocksCls.getMethod("getOraxenBlock", Block.class);
                Class<?> mechCls = mechM.getReturnType();
                MethodHandle getItemId = lookup.unreflect(mechCls.getMethod("getItemID"));
                MethodHandle place = lookup.unreflect(blocksCls.getMethod("place", String.class, Location.class));
                MethodHandle remove = null;
                try {
                    remove = lookup.unreflect(blocksCls.getMethod("remove", Location.class, org.bukkit.entity.Player.class));
                } catch (Throwable ignored) {
                }
                Handles created = new Handles(lookup.unreflect(mechM), getItemId, place, remove);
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
        public @Nullable String identifyBlock(Block block) {
            Handles h = resolve();
            if (h == null) return null;
            try {
                Object mech = h.getMechanic.invoke(block);
                if (mech == null) return null;
                Object id = h.getItemId.invoke(mech);
                return id != null ? id.toString() : null;
            } catch (Throwable ignored) {
                return null;
            }
        }

        @Override
        public boolean placeBlock(Location location, String blockId) {
            Handles h = resolve();
            if (h == null) return false;
            try {
                h.place.invoke(blockId, location);
                return true;
            } catch (Throwable ignored) {
                return false;
            }
        }

        @Override
        public boolean removeBlock(Block block) {
            Handles h = resolve();
            if (h != null && h.remove != null) {
                try {
                    h.remove.invoke(block.getLocation(), null);
                    return true;
                } catch (Throwable ignored) {
                }
            }
            block.setType(Material.AIR);
            return true;
        }
    }
}
