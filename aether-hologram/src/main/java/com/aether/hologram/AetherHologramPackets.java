package com.aether.hologram;

import com.aether.packet.EntityIdAllocator;
import com.aether.packet.MetadataSchemaRegistry;
import com.aether.packet.PacketDispatcher;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.manager.player.PlayerManager;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.entity.Player;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Shared PacketEvents-backed Display hologram packet engine powered by {@link EntityIdAllocator},
 * {@link MetadataSchemaRegistry}, and {@link PacketDispatcher} for atomic bundled spawning and
 * smooth client-side interpolation.
 */
public final class AetherHologramPackets {

    private static final int IDX_INTERPOLATION_DELAY = MetadataSchemaRegistry.DISPLAY_INTERPOLATION_DELAY;
    private static final int IDX_INTERPOLATION_DURATION = MetadataSchemaRegistry.DISPLAY_INTERPOLATION_DELAY + 1;
    private static final int IDX_DISPLAY_SCALE = MetadataSchemaRegistry.DISPLAY_SCALE;
    private static final int IDX_DISPLAY_BILLBOARD = MetadataSchemaRegistry.DISPLAY_BILLBOARD;
    private static final int IDX_DISPLAY_BRIGHTNESS = MetadataSchemaRegistry.DISPLAY_BRIGHTNESS;
    private static final int IDX_DISPLAY_VIEW_RANGE = MetadataSchemaRegistry.DISPLAY_VIEW_RANGE;
    private static final int IDX_DISPLAY_SHADOW_RADIUS = MetadataSchemaRegistry.DISPLAY_SHADOW_RADIUS;

    private static final int IDX_TEXT_CONTENT = MetadataSchemaRegistry.TEXT_DISPLAY_TEXT;
    private static final int IDX_TEXT_LINE_WIDTH = MetadataSchemaRegistry.TEXT_DISPLAY_LINE_WIDTH;
    private static final int IDX_TEXT_BACKGROUND = MetadataSchemaRegistry.TEXT_DISPLAY_BACKGROUND_COLOR;
    private static final int IDX_TEXT_OPACITY = MetadataSchemaRegistry.TEXT_DISPLAY_OPACITY;
    private static final int IDX_TEXT_STYLE_FLAGS = MetadataSchemaRegistry.TEXT_DISPLAY_FLAGS;

    private static final int IDX_ITEM_STACK = MetadataSchemaRegistry.ITEM_DISPLAY_ITEM;
    private static final int IDX_ITEM_TRANSFORM = 24;

    private static final Optional<Vector3d> ZERO_VELOCITY = Optional.of(Vector3d.zero());

    private final PlayerManager playerManager;
    private final EntityIdAllocator entityIdAllocator = new EntityIdAllocator();
    private final PacketDispatcher dispatcher = new PacketDispatcher();
    private volatile int interpolationTicks = 2;

    public AetherHologramPackets() {
        var api = PacketEvents.getAPI();
        if (api == null || !api.isLoaded()) {
            throw new IllegalStateException("PacketEvents API is not loaded.");
        }
        this.playerManager = api.getPlayerManager();
    }

    public boolean isAvailable() {
        var api = PacketEvents.getAPI();
        return api != null && api.isLoaded();
    }

    public void setInterpolationTicks(int ticks) {
        this.interpolationTicks = Math.max(0, Math.min(20, ticks));
    }

    public int allocateEntityId() {
        return entityIdAllocator.nextEntityId();
    }

    public @Nullable Object convertItemStack(@Nullable ItemStack bukkitItem) {
        if (bukkitItem == null || bukkitItem.getType().isAir()) {
            return null;
        }
        return SpigotConversionUtil.fromBukkitItemStack(bukkitItem);
    }

    public void spawnTextDisplay(
            Player player,
            int entityId,
            UUID entityUuid,
            double x,
            double y,
            double z,
            HologramDisplayOptions options,
            String textJson
    ) {
        User user = playerManager.getUser(player);
        if (user == null) {
            return;
        }
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(
                entityId, Optional.of(entityUuid), EntityTypes.TEXT_DISPLAY,
                new Vector3d(x, y, z), 0f, 0f, 0f, 0, ZERO_VELOCITY
        );
        List<EntityData<?>> meta = new ArrayList<>(12);
        int interp = this.interpolationTicks;
        if (interp > 0) {
            meta.add(new EntityData<>(IDX_INTERPOLATION_DELAY, EntityDataTypes.INT, 0));
            meta.add(new EntityData<>(IDX_INTERPOLATION_DURATION, EntityDataTypes.INT, interp));
        }
        meta.add(new EntityData<>(IDX_DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(options.scaleX(), options.scaleY(), options.scaleZ())));
        meta.add(new EntityData<>(IDX_DISPLAY_BILLBOARD, EntityDataTypes.BYTE, options.billboard()));
        if (options.brightness() >= 0) {
            meta.add(new EntityData<>(IDX_DISPLAY_BRIGHTNESS, EntityDataTypes.INT, options.brightness()));
        }
        meta.add(new EntityData<>(IDX_DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, options.viewRange()));
        meta.add(new EntityData<>(IDX_DISPLAY_SHADOW_RADIUS, EntityDataTypes.FLOAT, 0.0f));
        meta.add(new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.COMPONENT, textJson));
        meta.add(new EntityData<>(IDX_TEXT_LINE_WIDTH, EntityDataTypes.INT, options.lineWidth()));
        meta.add(new EntityData<>(IDX_TEXT_BACKGROUND, EntityDataTypes.INT, options.backgroundColor()));
        meta.add(new EntityData<>(IDX_TEXT_OPACITY, EntityDataTypes.BYTE, options.textOpacity()));
        meta.add(new EntityData<>(IDX_TEXT_STYLE_FLAGS, EntityDataTypes.BYTE, options.textStyleFlags()));
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(entityId, meta);
        dispatcher.writeAtomicBundle(user, List.of(spawn, metadata));
    }

    public void updateTextDisplay(Player player, int entityId, String textJson) {
        User user = playerManager.getUser(player);
        if (user == null) {
            return;
        }
        List<EntityData<?>> meta = List.of(new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.COMPONENT, textJson));
        user.sendPacket(new WrapperPlayServerEntityMetadata(entityId, meta));
    }

    public void spawnItemDisplay(
            Player player,
            int entityId,
            UUID entityUuid,
            double x,
            double y,
            double z,
            float itemScale,
            byte billboard,
            int brightnessOverride,
            float viewRange,
            Object convertedItem
    ) {
        User user = playerManager.getUser(player);
        if (user == null || !(convertedItem instanceof com.github.retrooper.packetevents.protocol.item.ItemStack peItem)) {
            return;
        }
        WrapperPlayServerSpawnEntity spawn = new WrapperPlayServerSpawnEntity(
                entityId, Optional.of(entityUuid), EntityTypes.ITEM_DISPLAY,
                new Vector3d(x, y, z), 0f, 0f, 0f, 0, ZERO_VELOCITY
        );
        List<EntityData<?>> meta = new ArrayList<>(8);
        int interp = this.interpolationTicks;
        if (interp > 0) {
            meta.add(new EntityData<>(IDX_INTERPOLATION_DELAY, EntityDataTypes.INT, 0));
            meta.add(new EntityData<>(IDX_INTERPOLATION_DURATION, EntityDataTypes.INT, interp));
        }
        meta.add(new EntityData<>(IDX_DISPLAY_SCALE, EntityDataTypes.VECTOR3F, new Vector3f(itemScale, itemScale, itemScale)));
        meta.add(new EntityData<>(IDX_DISPLAY_BILLBOARD, EntityDataTypes.BYTE, billboard));
        if (brightnessOverride >= 0) {
            meta.add(new EntityData<>(IDX_DISPLAY_BRIGHTNESS, EntityDataTypes.INT, brightnessOverride));
        }
        meta.add(new EntityData<>(IDX_DISPLAY_VIEW_RANGE, EntityDataTypes.FLOAT, viewRange));
        meta.add(new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, peItem));
        meta.add(new EntityData<>(IDX_ITEM_TRANSFORM, EntityDataTypes.BYTE, (byte) 7));
        WrapperPlayServerEntityMetadata metadata = new WrapperPlayServerEntityMetadata(entityId, meta);
        dispatcher.writeAtomicBundle(user, List.of(spawn, metadata));
    }

    public void updateItemDisplay(Player player, int entityId, Object convertedItem) {
        User user = playerManager.getUser(player);
        if (user == null || !(convertedItem instanceof com.github.retrooper.packetevents.protocol.item.ItemStack peItem)) {
            return;
        }
        List<EntityData<?>> meta = List.of(new EntityData<>(IDX_ITEM_STACK, EntityDataTypes.ITEMSTACK, peItem));
        user.sendPacket(new WrapperPlayServerEntityMetadata(entityId, meta));
    }

    public void destroyEntities(Player player, int[] entityIds, int count) {
        if (count <= 0) {
            return;
        }
        User user = playerManager.getUser(player);
        if (user == null) {
            return;
        }
        int[] trimmed = count == entityIds.length ? entityIds : Arrays.copyOf(entityIds, count);
        user.sendPacket(new WrapperPlayServerDestroyEntities(trimmed));
    }
}
