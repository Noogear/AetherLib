package com.aether.hologram;

import com.aether.packet.PacketDispatcher;
import com.aether.packet.VisibilityMode;
import com.aether.runtime.spatial.ChunkKey;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.util.Vector3d;
import com.github.retrooper.packetevents.util.Vector3f;
import com.github.retrooper.packetevents.wrapper.PacketWrapper;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerDestroyEntities;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityTeleport;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSpawnEntity;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * Base packet-driven Display hologram using {@link PacketDispatcher} for version-bucketed
 * zero-copy broadcasts and atomic bundle spawning.
 */
public abstract sealed class AetherHologram permits TextHologram, ItemHologram, InteractionHologram {

    // Delegates to MetadataSchemaRegistry for MC 26.3+ Display SynchedEntityData layout.
    protected static final int IDX_INTERPOLATION_DELAY = com.aether.packet.MetadataSchemaRegistry.DISPLAY_INTERPOLATION_DELAY;
    protected static final int IDX_INTERPOLATION_DURATION = com.aether.packet.MetadataSchemaRegistry.DISPLAY_TRANSFORM_INTERP_DURATION;
    protected static final int IDX_TELEPORT_DURATION = com.aether.packet.MetadataSchemaRegistry.DISPLAY_POS_ROT_INTERP_DURATION;
    protected static final int IDX_TRANSLATION = com.aether.packet.MetadataSchemaRegistry.DISPLAY_TRANSLATION;
    protected static final int IDX_SCALE = com.aether.packet.MetadataSchemaRegistry.DISPLAY_SCALE;
    protected static final int IDX_LEFT_ROTATION = com.aether.packet.MetadataSchemaRegistry.DISPLAY_LEFT_ROTATION;
    protected static final int IDX_RIGHT_ROTATION = com.aether.packet.MetadataSchemaRegistry.DISPLAY_RIGHT_ROTATION;
    protected static final int IDX_BILLBOARD = com.aether.packet.MetadataSchemaRegistry.DISPLAY_BILLBOARD;
    protected static final int IDX_BRIGHTNESS = com.aether.packet.MetadataSchemaRegistry.DISPLAY_BRIGHTNESS;
    protected static final int IDX_VIEW_RANGE = com.aether.packet.MetadataSchemaRegistry.DISPLAY_VIEW_RANGE;
    protected static final int IDX_SHADOW_RADIUS = com.aether.packet.MetadataSchemaRegistry.DISPLAY_SHADOW_RADIUS;

    private static final Optional<Vector3d> ZERO_VELOCITY = Optional.of(Vector3d.zero());

    protected final String id;
    protected final int entityId;
    protected final UUID entityUuid;

    protected volatile String worldName;
    protected volatile double x;
    protected volatile double y;
    protected volatile double z;
    protected volatile ChunkKey chunkKey;

    protected volatile RenderMode renderMode = RenderMode.NEARBY;
    protected volatile double viewDistance = 48.0;
    protected volatile double viewDistanceSq = 48.0 * 48.0;
    protected volatile HologramDisplayOptions options;
    private volatile VisibilityMode visibilityMode = VisibilityMode.NEAR_RADIUS;
    protected volatile boolean destroyed;
    private volatile @Nullable WrapperPlayServerDestroyEntities cachedDestroyPacket;
    private volatile @Nullable WrapperPlayServerSpawnEntity cachedSpawnPacket;
    private volatile @Nullable WrapperPlayServerEntityMetadata cachedStaticMetaPacket;

    protected final ConcurrentHashMap<UUID, User> viewerUsers = new ConcurrentHashMap<>();
    private final Set<UUID> viewerIds = Collections.unmodifiableSet(viewerUsers.keySet());
    protected final Set<UUID> explicitViewers = ConcurrentHashMap.newKeySet();
    protected final Set<UUID> blacklistedViewers = ConcurrentHashMap.newKeySet();

    protected AetherHologram(
            String id,
            int entityId,
            String worldName,
            double x,
            double y,
            double z,
            HologramDisplayOptions options
    ) {
        this.id = Objects.requireNonNull(id, "id");
        this.entityId = entityId;
        this.entityUuid = UUID.randomUUID();
        this.worldName = Objects.requireNonNull(worldName, "worldName");
        this.x = x;
        this.y = y;
        this.z = z;
        this.chunkKey = new ChunkKey(worldName, ((int) Math.floor(x)) >> 4, ((int) Math.floor(z)) >> 4);
        this.options = options != null ? options : HologramDisplayOptions.DEFAULT;
    }

    public String id() {
        return id;
    }

    public int entityId() {
        return entityId;
    }

    public UUID entityUuid() {
        return entityUuid;
    }

    public String worldName() {
        return worldName;
    }

    public double x() {
        return x;
    }

    public double y() {
        return y;
    }

    public double z() {
        return z;
    }

    public ChunkKey chunkKey() {
        return chunkKey;
    }

    public RenderMode renderMode() {
        return renderMode;
    }

    public AetherHologram renderMode(RenderMode mode) {
        this.renderMode = Objects.requireNonNull(mode, "mode");
        return this;
    }

    public double viewDistance() {
        return viewDistance;
    }

    public double viewDistanceSq() {
        return viewDistanceSq;
    }

    public AetherHologram viewDistance(double blocks) {
        double clamped = Math.max(4.0, blocks);
        this.viewDistance = clamped;
        this.viewDistanceSq = clamped * clamped;
        return this;
    }

    public HologramDisplayOptions options() {
        return options;
    }

    public AetherHologram options(HologramDisplayOptions options) {
        this.options = Objects.requireNonNull(options, "options");
        this.cachedSpawnPacket = null;
        this.cachedStaticMetaPacket = null;
        return this;
    }

    /**
     * Updates display options and pushes refreshed metadata to all active viewers.
     */
    public void setOptions(HologramDisplayOptions options, @Nullable PacketDispatcher dispatcher) {
        this.options = Objects.requireNonNull(options, "options");
        this.cachedSpawnPacket = null;
        this.cachedStaticMetaPacket = null;
        if (dispatcher == null || destroyed || viewerUsers.isEmpty() || Bukkit.getServer() == null) {
            return;
        }
        if (isStaticMetadataCacheable()) {
            WrapperPlayServerEntityMetadata shared = staticMetaPacket();
            if (shared != null) {
                dispatcher.broadcastSharedPacket(resolveActiveViewerUsers(), shared);
            }
            return;
        }
        viewerUsers.forEach((id, user) -> {
            Player viewer = Bukkit.getPlayer(id);
            if (viewer != null && viewer.isOnline()) {
                dispatcher.writeOrSend(user, new WrapperPlayServerEntityMetadata(entityId, buildFullMetadata(viewer)));
            }
        });
    }

    protected boolean isStaticMetadataCacheable() {
        return true;
    }

    protected final void invalidateStaticMeta() {
        this.cachedStaticMetaPacket = null;
    }

    private @Nullable WrapperPlayServerEntityMetadata staticMetaPacket() {
        WrapperPlayServerEntityMetadata packet = cachedStaticMetaPacket;
        if (packet != null) return packet;
        List<EntityData<?>> meta = buildFullMetadata(null);
        if (meta.isEmpty()) return null;
        packet = new WrapperPlayServerEntityMetadata(entityId, List.copyOf(meta));
        cachedStaticMetaPacket = packet;
        return packet;
    }

    public AetherHologram visibilityMode(VisibilityMode mode) {
        visibilityMode = Objects.requireNonNull(mode);
        return this;
    }

    public VisibilityMode visibilityMode() {
        return switch (renderMode) {
            case NEARBY, NONE -> visibilityMode;
            default -> VisibilityMode.CHUNK_ONLY;
        };
    }

    public void addExplicitViewer(UUID playerId) {
        explicitViewers.add(playerId);
    }

    public void removeExplicitViewer(UUID playerId) {
        explicitViewers.remove(playerId);
    }

    public void blacklistViewer(UUID playerId) {
        blacklistedViewers.add(playerId);
    }

    public void unblacklistViewer(UUID playerId) {
        blacklistedViewers.remove(playerId);
    }

    public Set<UUID> viewers() {
        return viewerIds;
    }

    public boolean hasViewer(UUID playerId) {
        return viewerUsers.containsKey(playerId);
    }

    public boolean isDestroyed() {
        return destroyed;
    }

    boolean canView(UUID viewer) {
        RenderMode mode = renderMode;
        return !destroyed && !blacklistedViewers.contains(viewer) && mode != RenderMode.NONE
                && (mode != RenderMode.VIEWER_LIST || explicitViewers.contains(viewer));
    }

    void markDestroyed() { destroyed = true; }

    void spawnFor(UUID viewerId, User user, PacketDispatcher dispatcher) {
        spawnFor(viewerId, user, dispatcher, null);
    }

    void spawnFor(UUID viewerId, User user, PacketDispatcher dispatcher, @Nullable org.bukkit.plugin.Plugin ownerPlugin) {
        if (destroyed || viewerUsers.putIfAbsent(viewerId, user) != null) return;
        Player viewer = Bukkit.getServer() != null ? Bukkit.getPlayer(viewerId) : null;
        if (viewer != null && requiresEntityThreadForDynamicText() && !Bukkit.isOwnedByCurrentRegion(viewer)) {
            List<PacketWrapper<?>> packets = new ArrayList<>(2);
            appendSpawnPackets(null, packets);
            dispatcher.writeAtomicBundle(user, packets);
            org.bukkit.plugin.Plugin plugin = ownerPlugin != null && ownerPlugin.isEnabled()
                    ? ownerPlugin : Bukkit.getPluginManager().getPlugin("AetherLib");
            if (plugin != null && plugin.isEnabled()) {
                viewer.getScheduler().run(plugin, _ -> onEntityThreadSpawnRefresh(viewer, dispatcher), null);
            }
            return;
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(2);
        appendSpawnPackets(viewer, packets);
        dispatcher.writeAtomicBundle(user, packets);
    }

    protected boolean requiresEntityThreadForDynamicText() {
        return false;
    }

    protected void onEntityThreadSpawnRefresh(Player viewer, PacketDispatcher dispatcher) {
    }

    public void appendSpawnPackets(@Nullable Player viewer, List<PacketWrapper<?>> out) {
        WrapperPlayServerSpawnEntity spawn = cachedSpawnPacket;
        if (spawn == null) {
            HologramDisplayOptions opt = this.options;
            spawn = new WrapperPlayServerSpawnEntity(
                    entityId, Optional.of(entityUuid), entityType(),
                    new Vector3d(x, y, z), opt.pitch(), opt.yaw(), opt.yaw(), 0, ZERO_VELOCITY);
            cachedSpawnPacket = spawn;
        }
        out.add(spawn);
        if (viewer == null || isStaticMetadataCacheable()) {
            WrapperPlayServerEntityMetadata metaPacket = staticMetaPacket();
            if (metaPacket != null) out.add(metaPacket);
            return;
        }
        List<EntityData<?>> meta = buildFullMetadata(viewer);
        if (!meta.isEmpty()) {
            out.add(new WrapperPlayServerEntityMetadata(entityId, meta));
        }
    }

    public PacketWrapper<?> buildDestroyPacket() {
        WrapperPlayServerDestroyEntities pkt = cachedDestroyPacket;
        if (pkt == null) {
            pkt = new WrapperPlayServerDestroyEntities(entityId);
            cachedDestroyPacket = pkt;
        }
        return pkt;
    }

    public void spawnFor(Player player, PacketDispatcher dispatcher) {
        if (destroyed || player == null) {
            return;
        }
        User user = resolveUser(player);
        if (user == null) {
            return;
        }
        spawnFor(player, user, dispatcher);
    }

    void spawnFor(Player player, User user, PacketDispatcher dispatcher) {
        if (destroyed || viewerUsers.putIfAbsent(player.getUniqueId(), user) != null) {
            return;
        }
        List<PacketWrapper<?>> packets = new ArrayList<>(2);
        appendSpawnPackets(player, packets);
        dispatcher.writeAtomicBundle(user, packets);
    }

    public void despawnFor(Player player, PacketDispatcher dispatcher) {
        if (player != null) {
            despawnFor(player.getUniqueId(), dispatcher);
        }
    }

    public void despawnFor(UUID playerId, PacketDispatcher dispatcher) {
        User user = viewerUsers.remove(playerId);
        if (user != null) {
            onViewerRemoved(playerId);
            dispatcher.writeOrSend(user, buildDestroyPacket());
        }
    }

    public void teleport(String newWorldName, double newX, double newY, double newZ, PacketDispatcher dispatcher) {
        this.worldName = Objects.requireNonNull(newWorldName, "newWorldName");
        this.x = newX;
        this.y = newY;
        this.z = newZ;
        this.chunkKey = new ChunkKey(newWorldName, ((int) Math.floor(newX)) >> 4, ((int) Math.floor(newZ)) >> 4);
        this.cachedSpawnPacket = null;
        Collection<User> users = resolveActiveViewerUsers();
        if (!users.isEmpty()) {
            HologramDisplayOptions opt = this.options;
            PacketWrapper<?> tp = new WrapperPlayServerEntityTeleport(
                    entityId,
                    new Vector3d(newX, newY, newZ),
                    opt.yaw(), opt.pitch(),
                    false
            );
            dispatcher.broadcastSharedPacket(users, tp);
        }
    }

    public void destroy(PacketDispatcher dispatcher) {
        this.destroyed = true;
        Collection<User> users = List.copyOf(viewerUsers.values());
        viewerUsers.clear();
        clearViewerState();
        if (!users.isEmpty()) {
            dispatcher.broadcastSharedPacket(users, buildDestroyPacket());
        }
    }

    protected List<EntityData<?>> buildCommonDisplayMetadata() {
        HologramDisplayOptions opt = this.options;
        List<EntityData<?>> meta = new ArrayList<>(10);
        if (opt.interpolationDuration() > 0) {
            meta.add(new EntityData<>(IDX_INTERPOLATION_DELAY, EntityDataTypes.INT, 0));
            meta.add(new EntityData<>(IDX_INTERPOLATION_DURATION, EntityDataTypes.INT, opt.interpolationDuration()));
        }
        if (opt.teleportDuration() > 0) {
            meta.add(new EntityData<>(IDX_TELEPORT_DURATION, EntityDataTypes.INT, opt.teleportDuration()));
        }
        if (opt.hasTranslation()) {
            meta.add(new EntityData<>(IDX_TRANSLATION, EntityDataTypes.VECTOR3F,
                    new Vector3f(opt.translationX(), opt.translationY(), opt.translationZ())));
        }
        if (opt.scaleX() != 1.0f || opt.scaleY() != 1.0f || opt.scaleZ() != 1.0f) {
            meta.add(new EntityData<>(IDX_SCALE, EntityDataTypes.VECTOR3F,
                    new Vector3f(opt.scaleX(), opt.scaleY(), opt.scaleZ())));
        }
        if (opt.hasLeftRotation()) {
            meta.add(new EntityData<>(IDX_LEFT_ROTATION, EntityDataTypes.QUATERNION,
                    new com.github.retrooper.packetevents.util.Quaternion4f(
                            opt.leftRotX(), opt.leftRotY(), opt.leftRotZ(), opt.leftRotW())));
        }
        if (opt.hasRightRotation()) {
            meta.add(new EntityData<>(IDX_RIGHT_ROTATION, EntityDataTypes.QUATERNION,
                    new com.github.retrooper.packetevents.util.Quaternion4f(
                            opt.rightRotX(), opt.rightRotY(), opt.rightRotZ(), opt.rightRotW())));
        }
        meta.add(new EntityData<>(IDX_BILLBOARD, EntityDataTypes.BYTE, opt.billboard()));
        if (opt.brightness() >= 0) {
            meta.add(new EntityData<>(IDX_BRIGHTNESS, EntityDataTypes.INT, opt.brightness()));
        }
        meta.add(new EntityData<>(IDX_VIEW_RANGE, EntityDataTypes.FLOAT, opt.viewRange()));
        meta.add(new EntityData<>(IDX_SHADOW_RADIUS, EntityDataTypes.FLOAT, 0.0f));
        return meta;
    }

    protected Collection<User> resolveActiveViewerUsers() {
        return viewerUsers.values();
    }

    protected static @Nullable User resolveUser(Player player) {
        var api = PacketEvents.getAPI();
        if (api == null || !api.isLoaded()) {
            return null;
        }
        return api.getPlayerManager().getUser(player);
    }

    protected abstract EntityType entityType();

    protected abstract List<EntityData<?>> buildFullMetadata(@Nullable Player viewer);

    protected void onViewerRemoved(UUID playerId) {
    }

    protected void clearViewerState() {
    }
}
