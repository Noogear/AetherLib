package com.aether.packet;

import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import com.aether.item.ItemComponents;
import com.aether.hook.skin.SkinService;
import com.aether.hook.skin.SkinSource;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;

/**
 * Shared declarative {@link GuiItemSpec} compiler producing both Bukkit and PacketEvents
 * {@link ItemStack}s, with static caching and {@link SkinService} async skull resolution.
 */
public final class PacketItemFactory {

    private record SkullKey(GuiItemSpec spec, UUID ownerId) {}

    private static final java.time.Duration PENDING_SKULL_TTL = java.time.Duration.ofSeconds(5);

    private final Cache<GuiItemSpec, org.bukkit.inventory.ItemStack> bukkitCache = Caffeine.newBuilder().maximumSize(2_048).build();
    private final Cache<GuiItemSpec, ItemStack> packetCache = Caffeine.newBuilder().maximumSize(2_048).build();
    private final Cache<SkullKey, org.bukkit.inventory.ItemStack> skullCache = Caffeine.newBuilder().maximumSize(2_048).build();
    private final Cache<SkullKey, org.bukkit.inventory.ItemStack> pendingSkullCache = Caffeine.newBuilder()
            .maximumSize(2_048).expireAfterWrite(PENDING_SKULL_TTL).build();
    private final Cache<SkullKey, ItemStack> packetSkullCache = Caffeine.newBuilder().maximumSize(2_048).build();
    private final Cache<SkullKey, ItemStack> pendingPacketSkullCache = Caffeine.newBuilder()
            .maximumSize(2_048).expireAfterWrite(PENDING_SKULL_TTL).build();
    private final Cache<GuiItemSpec, ItemStack> namedPacketSkullCache = Caffeine.newBuilder()
            .maximumSize(2_048)
            .expireAfterWrite(PENDING_SKULL_TTL)
            .build();
    private final Cache<GuiItemSpec, ItemStack> namedResolvedPacketSkullCache = Caffeine.newBuilder()
            .maximumSize(2_048)
            .build();
    private volatile @Nullable SkinService skinService;

    public PacketItemFactory() {
    }

    public PacketItemFactory(@Nullable SkinService skinService) {
        this.skinService = skinService;
    }

    public static com.github.retrooper.packetevents.protocol.player.TextureProperty toTextureProperty(SkinService.ResolvedSkin skin) {
        return new com.github.retrooper.packetevents.protocol.player.TextureProperty("textures", skin.value(), skin.signature());
    }

    public static com.github.retrooper.packetevents.protocol.player.UserProfile buildUserProfile(
            UUID entityUuid, @Nullable SkinService.ResolvedSkin skin) {
        return new com.github.retrooper.packetevents.protocol.player.UserProfile(
                entityUuid, "", skin != null ? List.of(toTextureProperty(skin)) : List.of());
    }

    public void bindSkinService(@Nullable SkinService skinService) {
        this.skinService = skinService;
    }

    public void clearCache() {
        bukkitCache.invalidateAll();
        packetCache.invalidateAll();
        skullCache.invalidateAll();
        pendingSkullCache.invalidateAll();
        packetSkullCache.invalidateAll();
        pendingPacketSkullCache.invalidateAll();
        namedPacketSkullCache.invalidateAll();
        namedResolvedPacketSkullCache.invalidateAll();
    }

    public org.bukkit.inventory.ItemStack toBukkit(@Nullable GuiItemSpec spec, @Nullable Player owner, TagResolver... resolvers) {
        return toBukkit(spec, owner != null ? owner.getUniqueId() : null, owner != null ? owner.getName() : null, resolvers);
    }

    public org.bukkit.inventory.ItemStack toBukkit(
            @Nullable GuiItemSpec spec,
            @Nullable UUID ownerId,
            @Nullable String ownerName,
            TagResolver... resolvers
    ) {
        if (spec == null) {
            return org.bukkit.inventory.ItemStack.empty();
        }
        Material mat = GuiItems.resolveMaterial(spec.material(), Material.STONE, resolvers);
        if (mat == Material.AIR) {
            return org.bukkit.inventory.ItemStack.empty();
        }
        SkinSource source = spec.head() != null && !spec.head().isBlank() ? SkinSource.parse(spec.head()) : null;
        if (resolvers == null || resolvers.length == 0) {
            if (source instanceof SkinSource.Mirror && ownerId != null) {
                SkullKey key = new SkullKey(spec, ownerId);
                boolean ready = isSkinReady(source, ownerId, ownerName);
                return (ready ? skullCache : pendingSkullCache)
                        .get(key, ignored -> buildBukkitUncached(spec, mat, source, ownerId, ownerName)).clone();
            }
            if (!(source instanceof SkinSource.Named) && !(source instanceof SkinSource.Mirror)) {
                return bukkitCache.get(spec, s -> buildBukkitUncached(s, mat, source, null, null)).clone();
            }
        }
        return buildBukkitUncached(spec, mat, source, ownerId, ownerName, resolvers);
    }

    public ItemStack toPacket(@Nullable GuiItemSpec spec, @Nullable Player owner) {
        return toPacket(spec, owner != null ? owner.getUniqueId() : null, owner != null ? owner.getName() : null);
    }

    public ItemStack toPacket(@Nullable GuiItemSpec spec, @Nullable UUID ownerId, @Nullable String ownerName) {
        if (spec == null) {
            return ItemStack.EMPTY;
        }
        ItemStack cachedPlain = packetCache.getIfPresent(spec);
        if (cachedPlain != null) {
            return cachedPlain;
        }
        if (spec.isPlainMaterial() || Bukkit.getServer() == null) {
            Material mat = GuiItems.resolveMaterial(spec.material(), Material.STONE);
            if (mat == Material.AIR) {
                return ItemStack.EMPTY;
            }
            return packetCache.get(spec, s -> toSimplePacket(mat));
        }
        Material mat = GuiItems.resolveMaterial(spec.material(), Material.STONE);
        if (mat == Material.AIR) {
            return ItemStack.EMPTY;
        }
        if (spec.head() == null || spec.head().isBlank()) {
            return packetCache.get(spec, s -> SpigotConversionUtil.fromBukkitItemStack(
                    bukkitCache.get(s, k -> buildBukkitUncached(k, mat, null, null, null))));
        }
        SkinSource source = SkinSource.parse(spec.head());
        if (source instanceof SkinSource.Mirror mirror) {
            if (ownerId != null) {
                SkullKey key = new SkullKey(spec, ownerId);
                ItemStack cachedPacket = packetSkullCache.getIfPresent(key);
                if (cachedPacket != null) return cachedPacket;
                boolean ready = isSkinReady(mirror, ownerId, ownerName);
                if (ready) {
                    return packetSkullCache.get(key, ignored -> SpigotConversionUtil.fromBukkitItemStack(
                            skullCache.get(key, k -> buildBukkitUncached(spec, mat, mirror, ownerId, ownerName))));
                }
                return pendingPacketSkullCache.get(key, ignored -> SpigotConversionUtil.fromBukkitItemStack(
                        pendingSkullCache.get(key, k -> buildBukkitUncached(spec, mat, mirror, ownerId, ownerName))));
            }
            return SpigotConversionUtil.fromBukkitItemStack(buildBukkitUncached(spec, mat, mirror, ownerId, ownerName));
        }
        if (source instanceof SkinSource.Named named) {
            ItemStack resolvedCached = namedResolvedPacketSkullCache.getIfPresent(spec);
            if (resolvedCached != null) {
                return resolvedCached;
            }
            if (isSkinReady(named, ownerId, ownerName)) {
                return namedResolvedPacketSkullCache.get(spec, s -> SpigotConversionUtil.fromBukkitItemStack(
                        buildBukkitUncached(s, mat, named, ownerId, ownerName)));
            }
            return namedPacketSkullCache.get(spec, s -> SpigotConversionUtil.fromBukkitItemStack(
                    buildBukkitUncached(s, mat, named, ownerId, ownerName)));
        }
        return packetCache.get(spec, s -> SpigotConversionUtil.fromBukkitItemStack(
                bukkitCache.get(s, k -> buildBukkitUncached(k, mat, source, null, null))));
    }

    private boolean isSkinReady(SkinSource source, @Nullable UUID ownerId, @Nullable String ownerName) {
        SkinService service = this.skinService;
        if (service == null) {
            return true;
        }
        UUID seedUuid = ownerId != null ? ownerId : UUID.nameUUIDFromBytes("aether-head".getBytes());
        String seedName = ownerName != null ? ownerName : "Aether";
        return service.resolveInstant(source, seedUuid, seedName) != null;
    }

    private org.bukkit.inventory.ItemStack buildBukkitUncached(
            GuiItemSpec spec,
            Material mat,
            @Nullable SkinSource source,
            @Nullable UUID ownerId,
            @Nullable String ownerName,
            TagResolver... resolvers
    ) {
        org.bukkit.inventory.ItemStack stack = GuiItems.fromSpec(spec, mat, null, List.of(), false, null, resolvers);
        if (stack.getType() == Material.PLAYER_HEAD && source != null) {
            applySkullSkin(stack, source, ownerId, ownerName);
        }
        if (!stack.getType().isAir()) {
            ItemComponents.applyTooltip(stack, false, List.of("HIDE_ATTRIBUTES", "HIDE_ADDITIONAL_TOOLTIP"));
        }
        return stack;
    }

    private static ItemStack toSimplePacket(Material material) {
        ItemType type = ItemTypes.getByName("minecraft:" + material.name().toLowerCase(Locale.ROOT));
        return type != null ? ItemStack.builder().type(type).build() : ItemStack.EMPTY;
    }

    private void applySkullSkin(
            org.bukkit.inventory.ItemStack stack,
            SkinSource source,
            @Nullable UUID ownerId,
            @Nullable String ownerName
    ) {
        SkinService service = this.skinService;
        UUID seedUuid = ownerId != null ? ownerId : UUID.nameUUIDFromBytes("aether-head".getBytes());
        String seedName = ownerName != null ? ownerName : "Aether";
        if (service != null) {
            SkinService.ResolvedSkin resolved = service.resolveInstant(source, seedUuid, seedName);
            if (resolved != null) {
                ItemComponents.setProfile(stack, resolved.toBukkitProfile(seedUuid, seedName));
                return;
            }
            if (source instanceof SkinSource.Named named) {
                String raw = named.identifier();
                if (!raw.startsWith("http://") && !raw.startsWith("https://") && raw.length() <= 16) {
                    ItemComponents.setProfile(stack, Bukkit.createProfile(raw));
                }
                service.resolveByNameAsync(raw);
            } else if (source instanceof SkinSource.Mirror && ownerId != null) {
                ItemComponents.setProfile(stack, Bukkit.createProfile(ownerId, seedName));
                service.resolveAsync(source, ownerId, seedName);
            }
            return;
        }
        if (source instanceof SkinSource.Mirror && ownerId != null && Bukkit.getServer() != null) {
            ItemComponents.setProfile(stack, Bukkit.createProfile(ownerId, seedName));
        } else if (source instanceof SkinSource.Named named && Bukkit.getServer() != null) {
            String raw = named.identifier();
            if (!raw.startsWith("http://") && !raw.startsWith("https://") && raw.length() <= 16) {
                ItemComponents.setProfile(stack, Bukkit.createProfile(raw));
            }
        }
    }
}
