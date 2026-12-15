package com.aether.hologram;

import com.aether.packet.PacketDispatcher;
import com.github.retrooper.packetevents.protocol.entity.data.EntityData;
import com.github.retrooper.packetevents.protocol.entity.data.EntityDataTypes;
import com.github.retrooper.packetevents.protocol.entity.type.EntityType;
import com.github.retrooper.packetevents.protocol.entity.type.EntityTypes;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerEntityMetadata;
import net.kyori.adventure.text.Component;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;

/**
 * Packet-driven {@code TEXT_DISPLAY} hologram supporting two optimal paths:
 * <ul>
 *     <li><b>Static / Global text</b> ({@link #setText(Component, PacketDispatcher)}): skips sending
 *     if unchanged and broadcasts a single pre-serialized packet via {@link PacketDispatcher#broadcastSharedPacket}.</li>
 *     <li><b>Per-viewer dynamic text</b> ({@link #setTextProvider(Function)} + {@link #refreshDynamic(PacketDispatcher)}):
 *     tracks each viewer's last sent {@link Component} and only sends incremental metadata packets to
 *     viewers whose rendered text actually changed.</li>
 * </ul>
 */
public final class TextHologram extends AetherHologram {

    private static final int IDX_TEXT_CONTENT = com.aether.packet.MetadataSchemaRegistry.TEXT_DISPLAY_TEXT;
    private static final int IDX_TEXT_LINE_WIDTH = com.aether.packet.MetadataSchemaRegistry.TEXT_DISPLAY_LINE_WIDTH;
    private static final int IDX_TEXT_BACKGROUND = com.aether.packet.MetadataSchemaRegistry.TEXT_DISPLAY_BACKGROUND_COLOR;
    private static final int IDX_TEXT_OPACITY = com.aether.packet.MetadataSchemaRegistry.TEXT_DISPLAY_OPACITY;
    private static final int IDX_TEXT_STYLE_FLAGS = com.aether.packet.MetadataSchemaRegistry.TEXT_DISPLAY_FLAGS;

    private volatile Component staticText = Component.empty();
    private volatile @Nullable Function<Player, Component> textProvider;
    private volatile boolean asyncSafeProvider;
    private final ConcurrentHashMap<UUID, Component> lastSentPerViewer = new ConcurrentHashMap<>();
    private final java.util.concurrent.CopyOnWriteArrayList<java.util.function.Consumer<UUID>> viewerRemovedListeners =
            new java.util.concurrent.CopyOnWriteArrayList<>();

    public TextHologram addViewerRemovedListener(@Nullable java.util.function.Consumer<UUID> listener) {
        if (listener != null) viewerRemovedListeners.add(listener);
        return this;
    }

    public TextHologram(
            String id,
            int entityId,
            String worldName,
            double x,
            double y,
            double z,
            HologramDisplayOptions options,
            Component initialText
    ) {
        super(id, entityId, worldName, x, y, z, options);
        this.staticText = initialText != null ? initialText : Component.empty();
    }

    public Component staticText() {
        return staticText;
    }

    public boolean isPerViewerDynamic() {
        return textProvider != null;
    }

    public TextHologram setTextProvider(@Nullable Function<Player, Component> provider) {
        return setTextProvider(provider, false);
    }

    public TextHologram setTextProvider(@Nullable Function<Player, Component> provider, boolean asyncSafe) {
        this.textProvider = provider;
        this.asyncSafeProvider = asyncSafe;
        this.lastSentPerViewer.clear();
        invalidateStaticMeta();
        return this;
    }

    @Override
    protected boolean isStaticMetadataCacheable() {
        return textProvider == null;
    }

    @Override
    protected boolean requiresEntityThreadForDynamicText() {
        return textProvider != null && !asyncSafeProvider;
    }

    @Override
    protected void onEntityThreadSpawnRefresh(Player viewer, PacketDispatcher dispatcher) {
        refreshDynamicForViewer(viewer, dispatcher);
    }

    public void invalidateViewerCache() {
        this.lastSentPerViewer.clear();
    }

    /**
     * Updates global static text and broadcasts a single zero-copy metadata packet if changed.
     *
     * @return {@code true} if the text changed and an update was broadcast
     */
    public boolean setText(Component text, @Nullable PacketDispatcher dispatcher) {
        Component next = text != null ? text : Component.empty();
        if (Objects.equals(this.staticText, next)) {
            return false;
        }
        this.staticText = next;
        this.textProvider = null;
        this.lastSentPerViewer.clear();
        invalidateStaticMeta();
        if (dispatcher != null && !destroyed) {
            Collection<User> users = resolveActiveViewerUsers();
            if (!users.isEmpty()) {
                WrapperPlayServerEntityMetadata packet = new WrapperPlayServerEntityMetadata(
                        entityId,
                        List.of(new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.ADV_COMPONENT, next))
                );
                dispatcher.broadcastSharedPacket(users, packet);
            }
        }
        return true;
    }

    /**
     * Re-evaluates per-viewer text for all active viewers and sends incremental metadata only to
     * viewers whose rendered {@link Component} changed since the last send.
     *
     * @return number of viewers that received an update packet
     */
    public int refreshDynamic(PacketDispatcher dispatcher) {
        Function<Player, Component> provider = this.textProvider;
        if (provider == null || destroyed || viewerUsers.isEmpty() || Bukkit.getServer() == null) {
            return 0;
        }
        int updated = 0;
        org.bukkit.plugin.Plugin fallbackPlugin = null;
        for (UUID uuid : viewers()) {
            Player viewer = Bukkit.getPlayer(uuid);
            if (viewer == null || !viewer.isOnline()) continue;
            if (asyncSafeProvider || Bukkit.isOwnedByCurrentRegion(viewer)) {
                if (refreshDynamicForViewer(viewer, dispatcher)) updated++;
            } else {
                if (fallbackPlugin == null) fallbackPlugin = Bukkit.getPluginManager().getPlugin("AetherLib");
                if (fallbackPlugin != null && fallbackPlugin.isEnabled()) {
                    viewer.getScheduler().run(fallbackPlugin, _ -> refreshDynamicForViewer(viewer, dispatcher), null);
                    updated++;
                }
            }
        }
        return updated;
    }

    /**
     * Re-evaluates per-viewer dynamic text strictly for a single {@code viewer} (safe to invoke
     * on that viewer's Folia entity scheduler without touching other viewers).
     *
     * @return {@code true} if the rendered {@link Component} changed and a packet was sent
     */
    public boolean refreshDynamicForViewer(Player viewer, PacketDispatcher dispatcher) {
        Function<Player, Component> provider = this.textProvider;
        if (provider == null || destroyed || viewer == null || !viewer.isOnline()) {
            return false;
        }
        UUID uuid = viewer.getUniqueId();
        User user = viewerUsers.get(uuid);
        if (user == null) {
            return false;
        }
        Component rendered = Objects.requireNonNullElse(provider.apply(viewer), Component.empty());
        if (Objects.equals(lastSentPerViewer.get(uuid), rendered)) return false;
        dispatcher.executeForViewer(user, () -> {
            if (destroyed || textProvider != provider || viewerUsers.get(uuid) != user) return;
            Component previous = lastSentPerViewer.put(uuid, rendered);
            if (Objects.equals(previous, rendered)) return;
            dispatcher.writeOrSend(user, new WrapperPlayServerEntityMetadata(entityId,
                    List.of(new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.ADV_COMPONENT, rendered))));
        });
        return true;
    }

    public Component resolveTextFor(@Nullable Player viewer) {
        Function<Player, Component> provider = this.textProvider;
        if (provider != null && viewer != null) {
            Component rendered = provider.apply(viewer);
            Component safe = rendered != null ? rendered : Component.empty();
            lastSentPerViewer.put(viewer.getUniqueId(), safe);
            return safe;
        }
        return this.staticText;
    }

    @Override
    protected EntityType entityType() {
        return EntityTypes.TEXT_DISPLAY;
    }

    @Override
    protected List<EntityData<?>> buildFullMetadata(@Nullable Player viewer) {
        HologramDisplayOptions opt = this.options;
        List<EntityData<?>> meta = buildCommonDisplayMetadata();
        meta.add(new EntityData<>(IDX_TEXT_CONTENT, EntityDataTypes.ADV_COMPONENT, resolveTextFor(viewer)));
        meta.add(new EntityData<>(IDX_TEXT_LINE_WIDTH, EntityDataTypes.INT, opt.lineWidth()));
        meta.add(new EntityData<>(IDX_TEXT_BACKGROUND, EntityDataTypes.INT, opt.backgroundColor()));
        meta.add(new EntityData<>(IDX_TEXT_OPACITY, EntityDataTypes.BYTE, opt.textOpacity()));
        meta.add(new EntityData<>(IDX_TEXT_STYLE_FLAGS, EntityDataTypes.BYTE, opt.textStyleFlags()));
        return meta;
    }

    @Override
    protected void onViewerRemoved(UUID playerId) {
        lastSentPerViewer.remove(playerId);
        for (var listener : viewerRemovedListeners) {
            try {
                listener.accept(playerId);
            } catch (Throwable ignored) {
            }
        }
    }

    @Override
    protected void clearViewerState() {
        lastSentPerViewer.clear();
    }
}
