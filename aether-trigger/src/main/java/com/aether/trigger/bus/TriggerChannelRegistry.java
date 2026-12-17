package com.aether.trigger.bus;

import com.aether.registry.TypeRegistry;
import com.aether.trigger.meta.TriggerType;
import org.bukkit.event.Event;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Consumer;
import java.util.function.Function;

/**
 * Channel metadata, slot allocation, and open {@link TypeRegistry}{@code <TriggerType>} backing
 * {@link TriggerBus}.
 */
public final class TriggerChannelRegistry {

    record Subscriber(
            TriggerBus.EventOptions options,
            @Nullable Set<String> referencedKeys,
            @Nullable PlayerInterestIndex interest,
            Consumer<TriggerSignal> callback
    ) {}

    record Source(
            Class<? extends Event> type,
            @Nullable EventAdapter<Object> adapter,
            @Nullable FactExtractor<Object> extractor,
            @Nullable Function<Event, TriggerSignal> legacyCapture
    ) {}

    record Route(
            String id,
            int slot,
            Source source,
            Subscriber[] targets,
            boolean allIndexed,
            @Nullable Set<String> referencedKeys
    ) {}

    static final Subscriber[] EMPTY_SUBSCRIBERS = new Subscriber[0];
    static final Source[] EMPTY_SOURCES = new Source[0];
    static final Route[] EMPTY_ROUTES = new Route[0];

    static final class Channel {
        final int slot;
        boolean declared;
        @Nullable String ownerPlugin;
        @Nullable TriggerType triggerType;
        volatile Source[] sources = EMPTY_SOURCES;
        volatile Subscriber[] targets = EMPTY_SUBSCRIBERS;
        volatile boolean allIndexed;
        volatile @Nullable Set<String> referencedKeys;
        @Nullable List<Consumer<Boolean>> demandWatchers;

        Channel(int slot) { this.slot = slot; }
    }

    private final ConcurrentHashMap<String, Channel> channels = new ConcurrentHashMap<>();
    private final TypeRegistry<TriggerType> typeRegistry = new TypeRegistry<>();
    private volatile Channel[] channelsBySlot = new Channel[64];
    private int nextSlot;

    public TypeRegistry<TriggerType> typeRegistry() {
        return typeRegistry;
    }

    @Nullable Channel get(String id) {
        return channels.get(id);
    }

    Channel getOrCreate(String id) {
        Channel existing = channels.get(id);
        if (existing != null) return existing;
        int slot = nextSlot++;
        Channel created = new Channel(slot);
        Channel[] table = channelsBySlot;
        if (slot >= table.length) table = Arrays.copyOf(table, table.length << 1);
        table[slot] = created;
        channelsBySlot = table;
        channels.put(id, created);
        return created;
    }

    int demandBySlot(int slot) {
        Channel[] table = channelsBySlot;
        if (slot < 0 || slot >= table.length) return 0;
        Channel ch = table[slot];
        return ch == null ? 0 : ch.targets.length;
    }

    boolean isDeclared(String id) {
        Channel ch = channels.get(id);
        return ch != null && ch.declared;
    }

    Map<String, Integer> demands() {
        var result = new TreeMap<String, Integer>();
        channels.forEach((id, ch) -> { if (ch.declared) result.put(id, ch.targets.length); });
        return Collections.unmodifiableMap(result);
    }

    @Nullable TriggerType triggerType(String id) {
        Channel ch = channels.get(id);
        if (ch == null || !ch.declared) return null;
        return resolveTriggerType(id, ch);
    }

    Map<String, TriggerType> triggerTypes() {
        var result = new TreeMap<String, TriggerType>();
        channels.forEach((id, ch) -> {
            if (ch.declared) result.put(id, resolveTriggerType(id, ch));
        });
        return Collections.unmodifiableMap(result);
    }

    void syncRegistryEntry(String id, Channel channel) {
        if (channel.declared) {
            TriggerType resolved = resolveTriggerType(id, channel);
            typeRegistry.register(id, resolved, resolved.ownerPlugin(), TypeRegistry.DEFAULT_PRIORITY, List.of());
        } else {
            typeRegistry.findEntry(id).ifPresent(e -> typeRegistry.unregisterOwner(e.owner()));
        }
    }

    TriggerType resolveTriggerType(String id, Channel channel) {
        var factKeys = new LinkedHashSet<String>();
        for (Source source : channel.sources) {
            if (source.extractor() != null) factKeys.addAll(source.extractor().keys());
        }
        return channel.triggerType != null
                ? channel.triggerType.withMergedFacts(factKeys)
                : TriggerType.derive(id, channel.ownerPlugin, factKeys);
    }

    static void applySubscribers(Channel channel, Subscriber[] targets) {
        boolean wasActive = channel.targets.length > 0;
        boolean nowActive = targets.length > 0;
        channel.allIndexed = computeAllIndexed(targets);
        channel.referencedKeys = mergeReferencedKeys(targets);
        channel.targets = targets;
        if (wasActive != nowActive && channel.demandWatchers != null) {
            for (Consumer<Boolean> watcher : channel.demandWatchers) {
                watcher.accept(nowActive);
            }
        }
    }

    static boolean computeAllIndexed(Subscriber[] targets) {
        if (targets.length == 0) return false;
        for (Subscriber sub : targets) if (sub.interest() == null) return false;
        return true;
    }

    static @Nullable Set<String> mergeReferencedKeys(Subscriber[] targets) {
        if (targets.length == 0) return Set.of();
        Set<String> union = null;
        for (Subscriber sub : targets) {
            if (sub.referencedKeys() == null) return null;
            if (union == null) union = new HashSet<>(sub.referencedKeys());
            else union.addAll(sub.referencedKeys());
        }
        return union == null || union.isEmpty() ? Set.of() : Set.copyOf(union);
    }

    void notifyClosedAndClear() {
        channels.values().forEach(ch -> {
            if (ch.targets.length > 0 && ch.demandWatchers != null) {
                for (Consumer<Boolean> watcher : ch.demandWatchers) watcher.accept(Boolean.FALSE);
            }
        });
        channels.clear();
        typeRegistry.clear();
        channelsBySlot = new Channel[0];
    }
}
