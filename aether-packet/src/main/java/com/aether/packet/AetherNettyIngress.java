package com.aether.packet;

import com.aether.hook.DeferredPluginHook;
import com.aether.runtime.PlayerVisibility;
import com.aether.runtime.hub.AetherServiceHub;
import com.aether.runtime.spatial.AsyncSpatialEngine;
import com.aether.runtime.spatial.HighFreqPoseChannel;
import com.aether.runtime.spatial.PlayerPose;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.event.PacketSendEvent;
import com.github.retrooper.packetevents.event.UserDisconnectEvent;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientEntityAction;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientInteractEntity;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerFlying;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientPlayerInput;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientVehicleMove;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientTeleportConfirm;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoRemove;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerInfoUpdate;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerPlayerPositionAndLook;
import io.netty.buffer.ByteBuf;
import org.bukkit.plugin.Plugin;

import it.unimi.dsi.fastutil.ints.Int2ObjectOpenHashMap;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArraySet;
import java.util.concurrent.atomic.LongAdder;

public final class AetherNettyIngress extends PacketListenerAbstract implements AutoCloseable {
    private static final Int2ObjectOpenHashMap<PacketInteractionRouter<?>> EMPTY_ROUTES = new Int2ObjectOpenHashMap<>(0);
    private final AsyncSpatialEngine spatial;
    private final PlayerVisibility visibility;
    private final Object routeLock = new Object();
    private volatile Int2ObjectOpenHashMap<PacketInteractionRouter<?>> routes = EMPTY_ROUTES;
    private final Set<PacketInteractionRouter<?>> pulseRouters = new CopyOnWriteArraySet<>();
    private final LongAdder decoded = new LongAdder();
    private final LongAdder skipped = new LongAdder();
    private EventManager manager;
    private PacketListenerCommon registered;

    public static void installBootstrap(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        hub.engine(Bootstrap.class, host -> new Bootstrap(hub, host));
    }

    private static final class Bootstrap implements AutoCloseable {
        private final AutoCloseable hook;

        Bootstrap(AetherServiceHub hub, Plugin host) {
            this.hook = DeferredPluginHook.whenEnabled(host, "packetevents",
                    () -> sharedOrLocal(host).attach(),
                    () -> {
                        var ingress = hub.findEngine(AetherNettyIngress.class);
                        if (ingress != null) ingress.detach();
                    });
        }

        @Override
        public void close() {
            try {
                hook.close();
            } catch (Exception ignored) {
            }
        }
    }

    public static AetherNettyIngress sharedOrLocal(Plugin owner) {
        var hub = AetherServiceHub.forPlugin(owner);
        PacketDispatcher.eventLoops(owner, 0);
        var spatial = AsyncSpatialEngine.sharedOrLocal(owner);
        var visibility = PlayerVisibility.sharedOrLocal(owner);
        return hub.engine(AetherNettyIngress.class, host -> new AetherNettyIngress(spatial, visibility));
    }

    private AetherNettyIngress(AsyncSpatialEngine spatial, PlayerVisibility visibility) {
        super(PacketListenerPriority.NORMAL);
        this.spatial = spatial;
        this.visibility = visibility;
    }

    void add(PacketInteractionRouter<?> router) {
        if (router.hasOwnerPulseSink()) pulseRouters.add(router);
    }

    void remove(PacketInteractionRouter<?> router) {
        pulseRouters.remove(router);
    }

    void setPulseEnabled(PacketInteractionRouter<?> router, boolean enabled) {
        if (enabled) pulseRouters.add(router);
        else pulseRouters.remove(router);
    }
    void execute(UUID id, Runnable work) { spatial.execute(id, work); }
    void runOnPlayer(Plugin owner, UUID id, java.util.function.Consumer<org.bukkit.entity.Player> work) {
        spatial.runOnPlayer(owner, id, work, () -> {});
    }

    boolean register(int entityId, PacketInteractionRouter<?> router) {
        synchronized (routeLock) {
            var current = this.routes;
            var existing = current.get(entityId);
            if (existing != null) {
                return existing == router;
            }
            var next = current.isEmpty() ? new Int2ObjectOpenHashMap<PacketInteractionRouter<?>>(8) : current.clone();
            next.put(entityId, router);
            this.routes = next;
            return true;
        }
    }

    boolean registerAll(int[] entityIds, PacketInteractionRouter<?> router) {
        if (entityIds == null || entityIds.length == 0) return false;
        synchronized (routeLock) {
            var current = this.routes;
            var next = current.isEmpty()
                    ? new Int2ObjectOpenHashMap<PacketInteractionRouter<?>>(Math.max(8, entityIds.length))
                    : current.clone();
            boolean changed = false;
            for (int entityId : entityIds) {
                var existing = next.get(entityId);
                if (existing == null) {
                    next.put(entityId, router);
                    changed = true;
                } else if (existing != router) {
                    throw new IllegalArgumentException("Duplicate virtual entity ID " + entityId);
                }
            }
            if (changed) this.routes = next;
            return changed;
        }
    }

    void unregister(int entityId, PacketInteractionRouter<?> router) {
        synchronized (routeLock) {
            var current = this.routes;
            if (current.get(entityId) != router) {
                return;
            }
            if (current.size() == 1) {
                this.routes = EMPTY_ROUTES;
                return;
            }
            var next = current.clone();
            next.remove(entityId);
            this.routes = next;
        }
    }

    void unregisterAll(int[] entityIds, PacketInteractionRouter<?> router) {
        if (entityIds == null || entityIds.length == 0) return;
        synchronized (routeLock) {
            var current = this.routes;
            if (current.isEmpty()) return;
            Int2ObjectOpenHashMap<PacketInteractionRouter<?>> next = null;
            for (int entityId : entityIds) {
                if (current.get(entityId) == router) {
                    if (next == null) next = current.clone();
                    next.remove(entityId);
                }
            }
            if (next != null) {
                this.routes = next.isEmpty() ? EMPTY_ROUTES : next;
            }
        }
    }

    void unregisterAll(Collection<Integer> entityIds, PacketInteractionRouter<?> router) {
        if (entityIds == null || entityIds.isEmpty()) return;
        synchronized (routeLock) {
            var current = this.routes;
            if (current.isEmpty()) return;
            Int2ObjectOpenHashMap<PacketInteractionRouter<?>> next = null;
            for (Integer entityId : entityIds) {
                if (entityId == null) continue;
                int id = entityId;
                if (current.get(id) == router) {
                    if (next == null) next = current.clone();
                    next.remove(id);
                }
            }
            if (next != null) {
                this.routes = next.isEmpty() ? EMPTY_ROUTES : next;
            }
        }
    }

    public int routeCount() { return routes.size(); }
    public synchronized int listenerCount() { return registered == null ? 0 : 1; }

    public double skipRate() {
        long count = skipped.sum();
        long total = count + decoded.sum();
        return total == 0 ? 0 : (double) count / total;
    }

    public static User user(UUID id) {
        var api = PacketEvents.getAPI();
        if (api == null) return null;
        var protocol = api.getProtocolManager();
        var channel = protocol.getChannel(id);
        return channel == null ? null : protocol.getUser(channel);
    }

    synchronized void attach() {
        var api = PacketEvents.getAPI();
        if (api == null || manager == api.getEventManager()) return;
        detach();
        manager = api.getEventManager();
        registered = manager.registerListener(this);
        spatial.setNettyAvailable(true);
    }

    synchronized void detach() {
        if (manager != null && registered != null) {
            spatial.setNettyAvailable(false);
            manager.unregisterListener(registered);
        }
        registered = null;
        manager = null;
    }

    @Override
    public void onPacketSend(PacketSendEvent event) {
        if (event.isCancelled()) return;
        var type = event.getPacketType();
        if (type != PacketType.Play.Server.PLAYER_POSITION_AND_LOOK
                && type != PacketType.Play.Server.PLAYER_INFO_UPDATE
                && type != PacketType.Play.Server.PLAYER_INFO_REMOVE
                && type != PacketType.Play.Server.CONFIGURATION_START) return;
        var user = event.getUser();
        UUID id = user == null ? null : user.getUUID();
        if (id == null) return;
        if (type == PacketType.Play.Server.PLAYER_POSITION_AND_LOOK) {
            var slot = spatial.ingressSlot(id);
            if (slot != null) slot.awaitTeleport(new WrapperPlayServerPlayerPositionAndLook(event).getTeleportId());
        } else if (type == PacketType.Play.Server.CONFIGURATION_START) {
            visibility.forgetViewer(id);
        } else {
            trackTabVisibility(id, type, event);
        }
    }

    @Override
    public void onUserDisconnect(UserDisconnectEvent event) {
        var user = event.getUser();
        if (user != null && user.getUUID() != null) visibility.forgetViewer(user.getUUID());
    }

    void handleTabUpdate(UUID viewerId, WrapperPlayServerPlayerInfoUpdate update) {
        var actions = update.getActions();
        if (actions == null || !actions.contains(WrapperPlayServerPlayerInfoUpdate.Action.ADD_PLAYER)) return;
        for (var entry : update.getEntries()) {
            UUID tid = entry.getProfileId() != null ? entry.getProfileId()
                    : (entry.getGameProfile() != null ? entry.getGameProfile().getUUID() : null);
            visibility.setTabHidden(viewerId, tid, false);
        }
    }

    void handleTabRemove(UUID viewerId, WrapperPlayServerPlayerInfoRemove remove) {
        for (UUID tid : remove.getProfileIds()) visibility.setTabHidden(viewerId, tid, true);
    }

    private void trackTabVisibility(UUID viewerId, Object type, PacketSendEvent event) {
        var prev = event.getLastUsedWrapper();
        Object buf = event.getByteBuf();
        if (type == PacketType.Play.Server.PLAYER_INFO_UPDATE && !(prev instanceof WrapperPlayServerPlayerInfoUpdate)
                && buf instanceof ByteBuf nb && nb.isReadable() && (nb.getByte(nb.readerIndex()) & 0x01) == 0) {
            return;
        }
        int savedIdx = buf instanceof ByteBuf nb ? nb.readerIndex() : -1;
        try {
            if (type == PacketType.Play.Server.PLAYER_INFO_UPDATE) {
                var w = prev instanceof WrapperPlayServerPlayerInfoUpdate ex ? ex : new WrapperPlayServerPlayerInfoUpdate(event);
                handleTabUpdate(viewerId, w);
            } else {
                var w = prev instanceof WrapperPlayServerPlayerInfoRemove ex ? ex : new WrapperPlayServerPlayerInfoRemove(event);
                handleTabRemove(viewerId, w);
            }
        } catch (Throwable ignored) {
        } finally {
            if (savedIdx >= 0 && buf instanceof ByteBuf nb) nb.readerIndex(savedIdx);
            event.setLastUsedWrapper(prev);
        }
    }

    @Override
    public void onPacketReceive(PacketReceiveEvent event) {
        var type = event.getPacketType();
        boolean vehicle = type == PacketType.Play.Client.VEHICLE_MOVE;
        boolean flying = WrapperPlayClientPlayerFlying.isFlying(type);
        if (!vehicle && !flying && type != PacketType.Play.Client.TELEPORT_CONFIRM
                && type != PacketType.Play.Client.INTERACT_ENTITY && type != PacketType.Play.Client.ANIMATION
                && type != PacketType.Play.Client.ENTITY_ACTION && type != PacketType.Play.Client.PLAYER_INPUT) return;
        var user = event.getUser();
        if (user == null || event.isCancelled()) return;
        UUID id = user.getUUID();
        if (id == null) return;

        if (type == PacketType.Play.Client.INTERACT_ENTITY) {
            var currentRoutes = this.routes;
            if (currentRoutes.isEmpty()) return;
            var packet = new WrapperPlayClientInteractEntity(event);
            var route = currentRoutes.get(packet.getEntityId());
            if (route != null) route.dispatchInteraction(event, packet);
            return;
        }
        if (type == PacketType.Play.Client.ANIMATION) {
            if (!pulseRouters.isEmpty()) execute(id, () -> pulseRouters.forEach(router -> router.dispatchAnimationPulse(id)));
            return;
        }

        var slot = spatial.ingressSlot(id);
        if (slot == null) return;
        long now = System.nanoTime();
        if (type == PacketType.Play.Client.TELEPORT_CONFIRM) {
            if (slot.awaitingTeleport(now) && slot.confirmTeleport(new WrapperPlayClientTeleportConfirm(event).getTeleportId())) {
                spatial.refreshAfterTeleport(id);
            }
            return;
        }
        if (slot.awaitingTeleport(now)) return;
        var anchor = slot.anchor();
        if (anchor == null) return;
        boolean high = slot.highFreq() != null;
        if (type == PacketType.Play.Client.ENTITY_ACTION && high) {
            switch (new WrapperPlayClientEntityAction(event).getAction()) {
                case START_SNEAKING -> spatial.ingestClientAction(slot, HighFreqPoseChannel.SNEAKING, 0, 0);
                case STOP_SNEAKING -> spatial.ingestClientAction(slot, 0, HighFreqPoseChannel.SNEAKING, 0);
                case START_SPRINTING -> spatial.ingestClientAction(slot, HighFreqPoseChannel.SPRINTING, 0, 0);
                case STOP_SPRINTING -> spatial.ingestClientAction(slot, 0, HighFreqPoseChannel.SPRINTING, 0);
                default -> { }
            }
            return;
        }
        if (type == PacketType.Play.Client.PLAYER_INPUT && high) {
            var input = new WrapperPlayClientPlayerInput(event);
            int controls = (input.isShift() ? HighFreqPoseChannel.SNEAKING : 0)
                    | (input.isSprint() ? HighFreqPoseChannel.SPRINTING : 0);
            int mask = HighFreqPoseChannel.SNEAKING | HighFreqPoseChannel.SPRINTING;
            spatial.ingestClientAction(slot, controls, mask & ~controls, input.isJump() ? HighFreqPoseChannel.JUMP : 0);
            return;
        }

        boolean position = vehicle || type == PacketType.Play.Client.PLAYER_POSITION
                || type == PacketType.Play.Client.PLAYER_POSITION_AND_ROTATION;
        if (!position && (!high || !flying)) return;
        boolean due = position && spatial.hasPoseSubscribers() && slot.spatialDue(now, spatial.ingressInterval(), anchor.seq());
        if (!high && !due) {
            skipped.increment();
            return;
        }
        if (!high) decoded.increment();
        if (vehicle) {
            var packet = new WrapperPlayClientVehicleMove(event);
            var at = packet.getPosition();
            spatial.ingestNettyPose(slot, anchor, at.getX(), at.getY(), at.getZ(), packet.getYaw(), packet.getPitch(),
                    true, true, PlayerPose.FLAG_VEHICLE | ground(packet.isOnGround()), due);
        } else {
            var packet = new WrapperPlayClientPlayerFlying(event);
            var at = packet.getLocation();
            spatial.ingestNettyPose(slot, anchor, at.getX(), at.getY(), at.getZ(), at.getYaw(), at.getPitch(),
                    packet.hasPositionChanged(), packet.hasRotationChanged(), ground(packet.isOnGround()), due);
        }
    }

    private static int ground(boolean ground) { return ground ? PlayerPose.FLAG_ON_GROUND : 0; }

    @Override
    public synchronized void close() {
        detach();
        routes.clear();
        pulseRouters.clear();
    }
}
