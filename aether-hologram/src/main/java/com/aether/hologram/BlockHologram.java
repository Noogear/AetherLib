package com.aether.hologram;

import com.aether.packet.MetadataSchemaRegistry;
import com.aether.packet.PacketDispatcher;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import io.github.retrooper.packetevents.util.SpigotConversionUtil;
import org.bukkit.block.data.BlockData;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;

/** Packet-driven {@code BLOCK_DISPLAY} hologram for 3D shop pedestals and showcases. */
public final class BlockHologram extends AetherHologram {

    private volatile int globalBlockStateId;

    public BlockHologram(
            String id,
            int entityId,
            String worldName,
            double x,
            double y,
            double z,
            HologramDisplayOptions options,
            @Nullable BlockData blockData
    ) {
        super(id, entityId, worldName, x, y, z, options);
        this.globalBlockStateId = blockData != null ? SpigotConversionUtil.fromBukkitBlockData(blockData).getGlobalId() : 0;
    }

    public boolean setBlockData(@Nullable BlockData blockData, @Nullable PacketDispatcher dispatcher) {
        int next = blockData != null ? SpigotConversionUtil.fromBukkitBlockData(blockData).getGlobalId() : 0;
        if (this.globalBlockStateId == next) {
            return false;
        }
        this.globalBlockStateId = next;
        if (dispatcher != null && !destroyed) {
            Collection<User> users = resolveActiveViewerUsers();
            if (!users.isEmpty()) {
                dispatcher.broadcastSharedPacket(users, new WrapperPlayServerEntityMetadata(
                        entityId,
                        List.of(new EntityData<>(MetadataSchemaRegistry.BLOCK_DISPLAY_STATE, EntityDataTypes.BLOCK_STATE, next))
                ));
            }
        }
        return true;
    }

    @Override
    protected EntityType entityType() {
        return EntityTypes.BLOCK_DISPLAY;
    }

    @Override
    protected List<EntityData<?>> buildFullMetadata(@Nullable Player viewer) {
        List<EntityData<?>> meta = buildCommonDisplayMetadata();
        meta.add(new EntityData<>(MetadataSchemaRegistry.BLOCK_DISPLAY_STATE, EntityDataTypes.BLOCK_STATE, globalBlockStateId));
        return meta;
    }
}
