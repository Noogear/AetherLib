package com.aether.hologram;

import com.aether.packet.MetadataSchemaRegistry;
import com.aether.packet.PacketDispatcher;
import com.aether.packet.PacketInteractionRouter;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Packet-driven {@code INTERACTION} hitbox hologram composable inside {@link CompositeHologram}
 * and auto-wired to a {@link PacketInteractionRouter} for zero-world-entity clickable shops.
 */
public final class InteractionHologram extends AetherHologram {

    private final float width;
    private final float height;
    private final boolean responsive;
    private volatile @Nullable Runnable onDestroyCleanup;

    public InteractionHologram(
            String id,
            int entityId,
            String worldName,
            double x,
            double y,
            double z,
            float width,
            float height,
            boolean responsive
    ) {
        super(id, entityId, worldName, x, y, z, HologramDisplayOptions.DEFAULT);
        this.width = Math.max(0.1f, width);
        this.height = Math.max(0.1f, height);
        this.responsive = responsive;
    }

    public <T> InteractionHologram bindRouter(PacketInteractionRouter<T> router, T targetKey) {
        router.registerEntity(entityId, targetKey);
        this.onDestroyCleanup = () -> router.unregisterEntity(entityId);
        return this;
    }

    public float width() { return width; }
    public float height() { return height; }
    public boolean responsive() { return responsive; }

    @Override
    public void destroy(PacketDispatcher dispatcher) {
        Runnable cleanup = onDestroyCleanup;
        onDestroyCleanup = null;
        if (cleanup != null) {
            cleanup.run();
        }
        super.destroy(dispatcher);
    }

    @Override
    void markDestroyed() {
        Runnable cleanup = onDestroyCleanup;
        onDestroyCleanup = null;
        if (cleanup != null) {
            cleanup.run();
        }
        super.markDestroyed();
    }

    @Override
    protected EntityType entityType() {
        return EntityTypes.INTERACTION;
    }

    @Override
    protected List<EntityData<?>> buildFullMetadata(@Nullable Player viewer) {
        return List.of(
                new EntityData<>(MetadataSchemaRegistry.INTERACTION_WIDTH, EntityDataTypes.FLOAT, width),
                new EntityData<>(MetadataSchemaRegistry.INTERACTION_HEIGHT, EntityDataTypes.FLOAT, height),
                new EntityData<>(MetadataSchemaRegistry.INTERACTION_RESPONSIVE, EntityDataTypes.BOOLEAN, responsive)
        );
    }
}
