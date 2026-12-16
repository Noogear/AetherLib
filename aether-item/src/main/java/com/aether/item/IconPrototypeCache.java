package com.aether.item;

import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.List;

/**
 * Instance-scoped, bounded Caffeine prototype cache for Bukkit GUI/Dialog icons and
 * PacketEvents custom-item icons. Owned by a plugin runtime and invalidated on reload/disable.
 */
public final class IconPrototypeCache implements AutoCloseable {

    private record IconKey(String icon, boolean glow, @Nullable Integer customModelData, Material fallback) {}

    private final Cache<IconKey, ItemStack> prototypes;
    private final Cache<String, com.github.retrooper.packetevents.protocol.item.ItemStack> packetCustomIcons;

    public IconPrototypeCache() {
        this(512, 256, Duration.ofMinutes(15));
    }

    public IconPrototypeCache(int maxBukkitPrototypes, int maxPacketIcons, Duration expireAfterAccess) {
        this.prototypes = Caffeine.newBuilder()
                .maximumSize(Math.max(16, maxBukkitPrototypes))
                .expireAfterAccess(expireAfterAccess)
                .build();
        this.packetCustomIcons = Caffeine.newBuilder()
                .maximumSize(Math.max(16, maxPacketIcons))
                .expireAfterAccess(expireAfterAccess)
                .build();
    }

    /** Resolves and caches a PacketEvents custom item icon via {@link CustomItemRegistry}. */
    public @Nullable com.github.retrooper.packetevents.protocol.item.ItemStack packetCustomIcon(@Nullable String iconSpec) {
        if (iconSpec == null || iconSpec.isBlank()) return null;
        return packetCustomIcons.get(iconSpec, IconPrototypeCache::convertCustomIcon);
    }

    private static @Nullable com.github.retrooper.packetevents.protocol.item.ItemStack convertCustomIcon(String iconSpec) {
        ItemStack custom = CustomItemRegistry.build(iconSpec);
        if (custom == null || ItemComponents.isAir(custom.getType())) return null;
        return SpigotConversionUtil.fromBukkitItemStack(custom);
    }

    public ItemStack buildBukkitIcon(String iconSpec, boolean glow, @Nullable Integer customModelData) {
        return buildBukkitIcon(iconSpec, glow, customModelData, Material.BOOK);
    }

    public ItemStack buildBukkitIcon(String iconSpec, boolean glow, @Nullable Integer customModelData, Material fallback) {
        Material safeFallback = !ItemComponents.isAir(fallback) ? fallback : Material.BOOK;
        if (iconSpec != null && CustomItemRegistry.hasPrefix(iconSpec)) {
            ItemStack custom = CustomItemRegistry.build(iconSpec);
            if (custom != null && !ItemComponents.isAir(custom.getType())) {
                return custom;
            }
        }
        String safeSpec = iconSpec != null ? iconSpec : "";
        if (Bukkit.getServer() == null) {
            Material mat = Material.matchMaterial(safeSpec);
            return new ItemStack(!ItemComponents.isAir(mat) ? mat : safeFallback);
        }
        IconKey key = new IconKey(safeSpec, glow, customModelData, safeFallback);
        ItemStack proto = prototypes.get(key, IconPrototypeCache::createPrototype);
        return proto.clone();
    }

    public static ItemStack buildUncached(String iconSpec, boolean glow, @Nullable Integer customModelData) {
        return buildUncached(iconSpec, glow, customModelData, Material.BOOK);
    }

    public static ItemStack buildUncached(String iconSpec, boolean glow, @Nullable Integer customModelData, Material fallback) {
        Material safeFallback = !ItemComponents.isAir(fallback) ? fallback : Material.BOOK;
        if (iconSpec != null && CustomItemRegistry.hasPrefix(iconSpec)) {
            ItemStack custom = CustomItemRegistry.build(iconSpec);
            if (custom != null && !ItemComponents.isAir(custom.getType())) {
                return custom;
            }
        }
        String safeSpec = iconSpec != null ? iconSpec : "";
        if (Bukkit.getServer() == null) {
            Material mat = Material.matchMaterial(safeSpec);
            return new ItemStack(!ItemComponents.isAir(mat) ? mat : safeFallback);
        }
        return createPrototype(new IconKey(safeSpec, glow, customModelData, safeFallback));
    }

    public void clear() {
        prototypes.invalidateAll();
        packetCustomIcons.invalidateAll();
    }

    @Override
    public void close() {
        clear();
    }

    private static ItemStack createPrototype(IconKey k) {
        Material mat = Material.matchMaterial(k.icon());
        if (ItemComponents.isAir(mat)) mat = k.fallback();
        ItemStack stack = new ItemStack(mat);
        if (k.glow()) {
            stack.editMeta(meta -> meta.setEnchantmentGlintOverride(true));
        }
        if (k.customModelData() != null) {
            int cmd = k.customModelData();
            stack.editMeta(meta -> {
                var comp = meta.getCustomModelDataComponent();
                comp.setFloats(List.of((float) cmd));
                meta.setCustomModelDataComponent(comp);
            });
        }
        return stack;
    }
}
