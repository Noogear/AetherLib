package com.aether.packet.advancement;

import com.aether.packet.AetherNettyIngress;
import com.aether.packet.PacketDispatcher;
import com.aether.runtime.hub.AetherServiceHub;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.retrooper.packetevents.PacketEvents;
import com.github.retrooper.packetevents.event.EventManager;
import com.github.retrooper.packetevents.event.PacketListenerAbstract;
import com.github.retrooper.packetevents.event.PacketListenerCommon;
import com.github.retrooper.packetevents.event.PacketListenerPriority;
import com.github.retrooper.packetevents.event.PacketReceiveEvent;
import com.github.retrooper.packetevents.protocol.advancements.Advancement;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementDisplay;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementHolder;
import com.github.retrooper.packetevents.protocol.advancements.AdvancementProgress;
import com.github.retrooper.packetevents.protocol.item.ItemStack;
import com.github.retrooper.packetevents.protocol.packettype.PacketType;
import com.github.retrooper.packetevents.protocol.player.User;
import com.github.retrooper.packetevents.resources.ResourceLocation;
import com.github.retrooper.packetevents.wrapper.play.client.WrapperPlayClientAdvancementTab;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerSelectAdvancementsTab;
import com.github.retrooper.packetevents.wrapper.play.server.WrapperPlayServerUpdateAdvancements;
import net.kyori.adventure.text.Component;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Consumer;

/**
 * Pure packet-based dynamic advancement tree, progress delta, toast, and tab-event service.
 *
 * <p>Always sends {@code reset = false} packets so vanilla advancements and other plugins'
 * namespaces are never affected. Session snapshots live purely in memory and require no database.
 */
public final class PacketAdvancementService implements AutoCloseable {

    private static final int PRECOMPUTED_STEPS = 100;
    private static final String[] CRITERION_KEYS = new String[PRECOMPUTED_STEPS];
    private static final List<List<String>> CRITERIA_BY_STEPS = new ArrayList<>(PRECOMPUTED_STEPS + 1);
    private static final List<List<List<String>>> REQUIREMENTS_BY_STEPS = new ArrayList<>(PRECOMPUTED_STEPS + 1);
    private static final Cache<HolderKey, AdvancementHolder> HOLDER_CACHE = Caffeine.newBuilder()
            .maximumSize(4_096)
            .build();

    private record HolderKey(
            String id,
            @Nullable String parentId,
            Component title,
            Component description,
            @Nullable ItemStack icon,
            AdvancementFrame frame,
            @Nullable String background,
            float x,
            float y,
            boolean showToast,
            boolean hidden,
            int requiredSteps
    ) {
        static HolderKey of(AdvancementNodeSpec node) {
            return new HolderKey(node.id(), node.parentId(), node.title(), node.description(), node.icon(),
                    node.frame(), node.background(), node.x(), node.y(), node.showToast(), node.hidden(),
                    node.requiredSteps());
        }
    }

    static {
        CRITERIA_BY_STEPS.add(List.of());
        REQUIREMENTS_BY_STEPS.add(List.of());
        var criteria = new ArrayList<String>(PRECOMPUTED_STEPS);
        var requirements = new ArrayList<List<String>>(PRECOMPUTED_STEPS);
        for (int i = 0; i < PRECOMPUTED_STEPS; i++) {
            String key = "s" + i;
            CRITERION_KEYS[i] = key;
            criteria.add(key);
            requirements.add(List.of(key));
            CRITERIA_BY_STEPS.add(List.copyOf(criteria));
            REQUIREMENTS_BY_STEPS.add(List.copyOf(requirements));
        }
    }

    private final PacketDispatcher dispatcher;
    private final ConcurrentHashMap<UUID, ConcurrentHashMap<String, Map<String, AdvancementNodeSpec>>> snapshots =
            new ConcurrentHashMap<>();
    private final CopyOnWriteArrayList<Consumer<AdvancementTabEvent>> tabListeners = new CopyOnWriteArrayList<>();
    private volatile @Nullable EventManager attachedManager;
    private volatile @Nullable PacketListenerCommon registeredListener;

    public PacketAdvancementService(PacketDispatcher dispatcher) {
        this.dispatcher = Objects.requireNonNull(dispatcher, "dispatcher");
    }

    public static PacketAdvancementService sharedOrLocal(@Nullable Plugin owner) {
        if (owner == null) {
            return new PacketAdvancementService(new PacketDispatcher());
        }
        var hub = AetherServiceHub.forPlugin(owner);
        var dispatcher = PacketDispatcher.sharedOrLocal(owner);
        return hub.engine(PacketAdvancementService.class, _ -> new PacketAdvancementService(dispatcher));
    }

    /**
     * Synchronizes all nodes belonging to {@code namespace} for a player using a minimal diff.
     *
     * @param showToasts when {@code false}, suppresses vanilla toast popups (recommended on login/reload)
     * @return the computed diff (empty if no packet was needed)
     */
    public AdvancementDiff syncNamespace(
            @Nullable Player player,
            String namespace,
            Collection<AdvancementNodeSpec> desiredNodes,
            boolean showToasts
    ) {
        if (player == null) {
            return AdvancementDiff.EMPTY;
        }
        User user = AetherNettyIngress.user(player.getUniqueId());
        if (user == null) {
            return AdvancementDiff.EMPTY;
        }
        return syncNamespace(user, namespace, desiredNodes, showToasts);
    }

    public AdvancementDiff syncNamespace(
            @Nullable User user,
            String namespace,
            Collection<AdvancementNodeSpec> desiredNodes,
            boolean showToasts
    ) {
        if (user == null || user.getUUID() == null) {
            return AdvancementDiff.EMPTY;
        }
        String ns = normalizeNamespace(namespace);
        Map<String, AdvancementNodeSpec> ordered = new LinkedHashMap<>(Math.max(16, desiredNodes.size() * 2));
        for (AdvancementNodeSpec node : desiredNodes) {
            ordered.put(node.id(), node);
        }
        var playerNamespaces = snapshots.computeIfAbsent(user.getUUID(), _ -> new ConcurrentHashMap<>());
        Map<String, AdvancementNodeSpec> previous = playerNamespaces.getOrDefault(ns, Map.of());
        if (sameSnapshot(previous, ordered)) {
            return AdvancementDiff.EMPTY;
        }
        AdvancementDiff diff = AdvancementDiff.compute(previous, ordered);
        if (diff.isEmpty()) {
            return diff;
        }
        Map<String, AdvancementNodeSpec> sorted;
        if (diff.addedOrUpdated().isEmpty() && diff.removedIds().isEmpty()) {
            // Progress-only delta: skip topological sorting of the entire tree.
            sorted = Collections.unmodifiableMap(ordered);
        } else {
            // Topological parent-before-child ordering protects the vanilla client tree builder.
            sorted = topologicalOrder(ordered);
            diff = AdvancementDiff.compute(previous, sorted);
            if (diff.isEmpty()) {
                return diff;
            }
        }
        playerNamespaces.put(ns, sorted);
        WrapperPlayServerUpdateAdvancements packet = buildUpdatePacket(diff, showToasts);
        dispatcher.writeOrSend(user, packet);
        return diff;
    }

    /**
     * Removes all tracked nodes for {@code namespace} from the viewer's client advancement tree.
     */
    public void clearNamespace(@Nullable Player player, String namespace) {
        if (player == null) return;
        User user = AetherNettyIngress.user(player.getUniqueId());
        if (user != null) {
            clearNamespace(user, namespace);
        } else {
            var map = snapshots.get(player.getUniqueId());
            if (map != null) map.remove(normalizeNamespace(namespace));
        }
    }

    public void clearNamespace(@Nullable User user, String namespace) {
        if (user == null || user.getUUID() == null) return;
        String ns = normalizeNamespace(namespace);
        var playerNamespaces = snapshots.get(user.getUUID());
        if (playerNamespaces == null) return;
        Map<String, AdvancementNodeSpec> removed = playerNamespaces.remove(ns);
        if (removed == null || removed.isEmpty()) return;
        Set<ResourceLocation> ids = new LinkedHashSet<>(removed.size());
        for (String id : removed.keySet()) {
            ids.add(new ResourceLocation(id));
        }
        dispatcher.writeOrSend(user, new WrapperPlayServerUpdateAdvancements(false, List.of(), ids, Map.of(), false));
    }

    /**
     * Drops cached session snapshots for a disconnected player without sending packets.
     */
    public void clearPlayer(@Nullable UUID playerId) {
        if (playerId != null) {
            snapshots.remove(playerId);
        }
    }

    /**
     * Displays a transient vanilla advancement toast without persisting any node in the client tree.
     */
    public void sendToast(
            @Nullable Player player,
            String transientId,
            Component title,
            Component description,
            ItemStack icon,
            AdvancementFrame frame
    ) {
        if (player == null) return;
        User user = AetherNettyIngress.user(player.getUniqueId());
        if (user != null) {
            sendToast(user, transientId, title, description, icon, frame);
        }
    }

    public void sendToast(
            @Nullable User user,
            String transientId,
            Component title,
            Component description,
            ItemStack icon,
            AdvancementFrame frame
    ) {
        if (user == null) return;
        AdvancementNodeSpec toastNode = AdvancementNodeSpec.builder(transientId)
                .title(title)
                .description(description)
                .icon(icon)
                .frame(frame)
                .showToast(true)
                .hidden(true)
                .progress(1, 1)
                .completedEpochMs(System.currentTimeMillis())
                .build();
        ResourceLocation loc = new ResourceLocation(toastNode.id());
        WrapperPlayServerUpdateAdvancements grant = new WrapperPlayServerUpdateAdvancements(
                false,
                List.of(buildHolder(toastNode)),
                Set.of(),
                Map.of(loc, toProgress(toastNode)),
                true
        );
        WrapperPlayServerUpdateAdvancements revoke = new WrapperPlayServerUpdateAdvancements(
                false,
                List.of(),
                Set.of(loc),
                Map.of(),
                false
        );
        dispatcher.writeOrSendBatch(user, List.of(grant, revoke));
    }

    /**
     * Instructs the viewer's client to focus the specified advancement tab (or default if {@code null}).
     */
    public void selectTab(@Nullable Player player, @Nullable String rootNodeId) {
        if (player == null) return;
        User user = AetherNettyIngress.user(player.getUniqueId());
        if (user != null) {
            selectTab(user, rootNodeId);
        }
    }

    public void selectTab(@Nullable User user, @Nullable String rootNodeId) {
        if (user == null) return;
        ResourceLocation loc = rootNodeId == null || rootNodeId.isBlank() ? null : new ResourceLocation(rootNodeId);
        dispatcher.writeOrSend(user, new WrapperPlayServerSelectAdvancementsTab(loc));
    }

    /**
     * Subscribes to client advancement tab open/close packets. Lazily registers a single shared
     * PacketEvents listener when PacketEvents is available.
     */
    public AutoCloseable registerTabListener(Consumer<AdvancementTabEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        tabListeners.add(listener);
        ensureTabListenerAttached();
        return () -> {
            tabListeners.remove(listener);
            if (tabListeners.isEmpty()) {
                detachTabListener();
            }
        };
    }

    public int trackedPlayerCount() {
        return snapshots.size();
    }

    /**
     * Builds the PacketEvents {@link WrapperPlayServerUpdateAdvancements} for a computed diff.
     * Exposed package/publicly for deterministic serialization and unit testing.
     */
    public static WrapperPlayServerUpdateAdvancements buildUpdatePacket(AdvancementDiff diff, boolean showToasts) {
        List<AdvancementHolder> added = new ArrayList<>(diff.addedOrUpdated().size());
        for (AdvancementNodeSpec node : diff.addedOrUpdated()) {
            added.add(toHolder(showToasts ? node : node.withShowToast(false)));
        }
        Set<ResourceLocation> removed = new LinkedHashSet<>(diff.removedIds().size());
        for (String id : diff.removedIds()) {
            removed.add(new ResourceLocation(id));
        }
        Map<ResourceLocation, AdvancementProgress> progress = new LinkedHashMap<>(diff.progressUpdates().size() * 2);
        for (AdvancementNodeSpec node : diff.progressUpdates()) {
            progress.put(new ResourceLocation(node.id()), toProgress(node));
        }
        return new WrapperPlayServerUpdateAdvancements(false, added, removed, progress, showToasts);
    }

    public static AdvancementHolder toHolder(AdvancementNodeSpec node) {
        return HOLDER_CACHE.get(HolderKey.of(node), _ -> buildHolder(node));
    }

    private static AdvancementHolder buildHolder(AdvancementNodeSpec node) {
        ResourceLocation id = new ResourceLocation(node.id());
        ResourceLocation parent = node.parentId() != null && !node.parentId().isBlank()
                ? new ResourceLocation(node.parentId())
                : null;
        ResourceLocation background = node.background() != null && !node.background().isBlank()
                ? new ResourceLocation(node.background())
                : null;
        AdvancementDisplay display = new AdvancementDisplay(
                node.title(),
                node.description(),
                node.icon() != null ? node.icon() : defaultEmptyIcon(),
                node.frame().toPacketType(),
                background,
                node.showToast(),
                node.hidden(),
                node.x(),
                node.y()
        );
        int steps = node.requiredSteps();
        List<String> criteria;
        List<List<String>> requirements;
        if (steps <= PRECOMPUTED_STEPS) {
            criteria = CRITERIA_BY_STEPS.get(steps);
            requirements = REQUIREMENTS_BY_STEPS.get(steps);
        } else {
            criteria = new ArrayList<>(steps);
            requirements = new ArrayList<>(steps);
            for (int i = 0; i < steps; i++) {
                String key = criterionKey(i);
                criteria.add(key);
                requirements.add(List.of(key));
            }
        }
        Advancement advancement = new Advancement(parent, display, criteria, requirements, false);
        return new AdvancementHolder(id, advancement, node.x(), node.y());
    }

    private static boolean sameSnapshot(Map<String, AdvancementNodeSpec> previous, Map<String, AdvancementNodeSpec> desired) {
        if (previous.size() != desired.size()) {
            return false;
        }
        for (var entry : desired.entrySet()) {
            AdvancementNodeSpec old = previous.get(entry.getKey());
            AdvancementNodeSpec next = entry.getValue();
            if (old == null || !old.sameStructure(next) || !old.sameProgress(next)) {
                return false;
            }
        }
        return true;
    }

    private static @Nullable ItemStack defaultEmptyIcon() {
        return PacketEvents.getAPI() != null ? ItemStack.EMPTY : null;
    }

    /**
     * Builds protocol-safe progress containing only already-obtained criteria
     * ({@code [0, completedSteps)}). The vanilla client replaces the whole progress entry per
     * update and treats omitted criteria as unobtained, so incomplete criteria must be omitted
     * rather than sent as {@code null} entries and partial intervals must never be sent.
     */
    public static AdvancementProgress toProgress(AdvancementNodeSpec node) {
        int steps = Math.max(0, node.requiredSteps());
        int done = Math.max(0, Math.min(node.completedSteps(), steps));
        long ts = node.completedEpochMs();
        Map<String, AdvancementProgress.CriterionProgress> map = new LinkedHashMap<>(Math.max(1, done * 2));
        for (int i = 0; i < done; i++) {
            map.put(criterionKey(i), new AdvancementProgress.CriterionProgress(ts));
        }
        return new AdvancementProgress(map);
    }

    public static String criterionKey(int index) {
        return index >= 0 && index < PRECOMPUTED_STEPS ? CRITERION_KEYS[index] : "s" + index;
    }

    static Map<String, AdvancementNodeSpec> topologicalOrder(Map<String, AdvancementNodeSpec> input) {
        Map<String, AdvancementNodeSpec> result = new LinkedHashMap<>(input.size() * 2);
        Set<String> visiting = new LinkedHashSet<>();
        for (String id : input.keySet()) {
            visitNode(id, input, visiting, result);
        }
        return Collections.unmodifiableMap(result);
    }

    private static void visitNode(
            String id,
            Map<String, AdvancementNodeSpec> input,
            Set<String> visiting,
            Map<String, AdvancementNodeSpec> out
    ) {
        if (out.containsKey(id) || !visiting.add(id)) {
            return;
        }
        AdvancementNodeSpec node = input.get(id);
        if (node == null) {
            visiting.remove(id);
            return;
        }
        String parent = node.parentId();
        if (parent != null && input.containsKey(parent) && !out.containsKey(parent)) {
            visitNode(parent, input, visiting, out);
        }
        visiting.remove(id);
        out.put(id, node);
    }

    private static String normalizeNamespace(String namespace) {
        if (namespace == null || namespace.isBlank()) {
            throw new IllegalArgumentException("namespace must not be blank");
        }
        return namespace.trim().toLowerCase(java.util.Locale.ROOT);
    }

    private synchronized void ensureTabListenerAttached() {
        var api = PacketEvents.getAPI();
        if (api == null) return;
        EventManager manager = api.getEventManager();
        if (manager == null || attachedManager == manager) return;
        detachTabListener();
        PacketListenerAbstract listener = new PacketListenerAbstract(PacketListenerPriority.MONITOR) {
            @Override
            public void onPacketReceive(PacketReceiveEvent event) {
                if (event.isCancelled() || event.getPacketType() != PacketType.Play.Client.ADVANCEMENT_TAB) {
                    return;
                }
                if (tabListeners.isEmpty()) return;
                User user = event.getUser();
                if (user == null || user.getUUID() == null) return;
                WrapperPlayClientAdvancementTab wrapper = new WrapperPlayClientAdvancementTab(event);
                AdvancementTabEvent.Action action = wrapper.getAction() == WrapperPlayClientAdvancementTab.Action.OPENED_TAB
                        ? AdvancementTabEvent.Action.OPENED_TAB
                        : AdvancementTabEvent.Action.CLOSED_SCREEN;
                AdvancementTabEvent tabEvent = new AdvancementTabEvent(
                        user.getUUID(),
                        action,
                        wrapper.getTabId().orElse(null)
                );
                for (var consumer : tabListeners) {
                    consumer.accept(tabEvent);
                }
            }
        };
        attachedManager = manager;
        registeredListener = manager.registerListener(listener);
    }

    private synchronized void detachTabListener() {
        if (attachedManager != null && registeredListener != null) {
            attachedManager.unregisterListener(registeredListener);
        }
        registeredListener = null;
        attachedManager = null;
    }

    @Override
    public void close() {
        tabListeners.clear();
        detachTabListener();
        snapshots.clear();
    }
}
