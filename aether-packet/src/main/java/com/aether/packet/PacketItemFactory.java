package com.aether.packet;

import com.aether.gui.item.GuiItemSpec;
import com.aether.gui.item.GuiItems;
import com.aether.hook.skin.SkinService;
import com.aether.hook.skin.SkinSource;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.item.type.ItemType;
import com.github.retrooper.packetevents.protocol.item.type.ItemTypes;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemFlag;
import org.bukkit.inventory.meta.ItemMeta;
import org.bukkit.inventory.meta.SkullMeta;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Locale;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Shared declarative {@link GuiItemSpec} compiler producing both Bukkit and PacketEvents
 * {@link ItemStack}s, with static caching and {@link SkinService} async skull resolution.
 */
public final class PacketItemFactory {

    private final ConcurrentHashMap<GuiItemSpec, org.bukkit.inventory.ItemStack> bukkitCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<GuiItemSpec, ItemStack> packetCache = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, org.bukkit.inventory.ItemStack> skullCache = new ConcurrentHashMap<>();
    private volatile @Nullable SkinService skinService;

    public PacketItemFactory() {
    }

    public PacketItemFactory(@Nullable SkinService skinService) {
        this.skinService = skinService;
    }

    public void bindSkinService(@Nullable SkinService skinService) {
        this.skinService = skinService;
    }

    public void clearCache() {
        bukkitCache.clear();
        packetCache.clear();
        skullCache.clear();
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
        if (resolvers == null || resolvers.length == 0) {
            SkinSource source = spec.head() != null ? SkinSource.parse(spec.head()) : null;
            if (source instanceof SkinSource.Mirror && ownerId != null) {
                String key = spec.hashCode() + ":" + ownerId;
                return skullCache.computeIfAbsent(key, ignored -> buildBukkitUncached(spec, mat, ownerId, ownerName)).clone();
            }
            if (!(source instanceof SkinSource.Named) && !(source instanceof SkinSource.Mirror)) {
                return bukkitCache.computeIfAbsent(spec, s -> buildBukkitUncached(s, mat, null, null)).clone();
            }
        }
        return buildBukkitUncached(spec, mat, ownerId, ownerName, resolvers);
    }

    public ItemStack toPacket(@Nullable GuiItemSpec spec, @Nullable Player owner) {
        return toPacket(spec, owner != null ? owner.getUniqueId() : null, owner != null ? owner.getName() : null);
    }

    public ItemStack toPacket(@Nullable GuiItemSpec spec, @Nullable UUID ownerId, @Nullable String ownerName) {
        if (spec == null) {
            return ItemStack.EMPTY;
        }
        Material mat = GuiItems.resolveMaterial(spec.material(), Material.STONE);
        if (mat == Material.AIR) {
            return ItemStack.EMPTY;
        }
        if (spec.isPlainMaterial() || Bukkit.getServer() == null) {
            return packetCache.computeIfAbsent(spec, s -> toSimplePacket(mat));
        }
        SkinSource source = spec.head() != null ? SkinSource.parse(spec.head()) : null;
        if (source instanceof SkinSource.Mirror || source instanceof SkinSource.Named) {
            return SpigotConversionUtil.fromBukkitItemStack(toBukkit(spec, ownerId, ownerName));
        }
        return packetCache.computeIfAbsent(spec, s -> SpigotConversionUtil.fromBukkitItemStack(toBukkit(s, null, null)));
    }

    private org.bukkit.inventory.ItemStack buildBukkitUncached(
            GuiItemSpec spec,
            Material mat,
            @Nullable UUID ownerId,
            @Nullable String ownerName,
            TagResolver... resolvers
    ) {
        org.bukkit.inventory.ItemStack stack = GuiItems.fromSpec(spec, mat, null, List.of(), false, null, resolvers);
        ItemMeta meta = stack.getItemMeta();
        if (meta != null) {
            if (spec.head() != null && !spec.head().isBlank() && meta instanceof SkullMeta skullMeta) {
                SkinSource source = SkinSource.parse(spec.head());
                if (source != null) {
                    applySkullSkin(skullMeta, source, ownerId, ownerName);
                }
            }
            meta.addItemFlags(ItemFlag.HIDE_ATTRIBUTES, ItemFlag.HIDE_ADDITIONAL_TOOLTIP);
            stack.setItemMeta(meta);
        }
        return stack;
    }

    private static ItemStack toSimplePacket(Material material) {
        ItemType type = ItemTypes.getByName("minecraft:" + material.name().toLowerCase(Locale.ROOT));
        return type != null ? ItemStack.builder().type(type).build() : ItemStack.EMPTY;
    }

    private void applySkullSkin(
            SkullMeta meta,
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
                meta.setPlayerProfile(resolved.toBukkitProfile(seedUuid, seedName));
                return;
            }
            if (source instanceof SkinSource.Named named) {
                String raw = named.identifier();
                if (!raw.startsWith("http://") && !raw.startsWith("https://") && raw.length() <= 16) {
                    meta.setPlayerProfile(Bukkit.createProfile(raw));
                }
                service.resolveByNameAsync(raw);
            } else if (source instanceof SkinSource.Mirror && ownerId != null) {
                meta.setPlayerProfile(Bukkit.createProfile(ownerId, seedName));
                service.resolveAsync(source, ownerId, seedName);
            }
            return;
        }
        if (source instanceof SkinSource.Mirror && ownerId != null && Bukkit.getServer() != null) {
            meta.setPlayerProfile(Bukkit.createProfile(ownerId, seedName));
        } else if (source instanceof SkinSource.Named named && Bukkit.getServer() != null) {
            String raw = named.identifier();
            if (!raw.startsWith("http://") && !raw.startsWith("https://") && raw.length() <= 16) {
                meta.setPlayerProfile(Bukkit.createProfile(raw));
            }
        }
    }
}
