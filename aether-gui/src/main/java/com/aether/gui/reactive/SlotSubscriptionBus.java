package com.aether.gui.reactive;

import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Event-driven, tick-debounced subscription bus for zero-polling dynamic GUI updates.
 * Open shop/market GUIs subscribe to topic keys (e.g. {@code pool:mineral_diamond}, {@code shop:minerals})
 * and receive targeted refresh callbacks debounced by {@code debounceTicks} (default 3 ticks) on
 * each viewer's owning Paper/Folia entity scheduler.
 */
public final class SlotSubscriptionBus {

    public record Subscriber(UUID viewerId, Runnable refreshOnEntity) {}

    private final Plugin plugin;
    private final long debounceTicks;
    private final ConcurrentHashMap<String, Set<Subscriber>> topics = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, AtomicBoolean> scheduled = new ConcurrentHashMap<>();

    public SlotSubscriptionBus(Plugin plugin, long debounceTicks) {
        this.plugin = plugin;
        this.debounceTicks = Math.max(1L, debounceTicks);
    }

    public AutoCloseable subscribe(String topic, UUID viewerId, Runnable refreshOnEntity) {
        Subscriber sub = new Subscriber(viewerId, refreshOnEntity);
        topics.computeIfAbsent(topic, _ -> ConcurrentHashMap.newKeySet()).add(sub);
        return () -> {
            Set<Subscriber> set = topics.get(topic);
            if (set != null) {
                set.remove(sub);
                if (set.isEmpty()) {
                    topics.remove(topic, set);
                }
            }
        };
    }

    public void publish(String topic) {
        Set<Subscriber> subs = topics.get(topic);
        if (subs == null || subs.isEmpty() || !plugin.isEnabled() || Bukkit.getServer() == null) {
            return;
        }
        AtomicBoolean flag = scheduled.computeIfAbsent(topic, _ -> new AtomicBoolean(false));
        if (!flag.compareAndSet(false, true)) {
            return;
        }
        Bukkit.getGlobalRegionScheduler().runDelayed(plugin, _ -> {
            flag.set(false);
            Set<Subscriber> current = topics.get(topic);
            if (current == null || current.isEmpty() || !plugin.isEnabled()) {
                return;
            }
            for (Subscriber sub : current) {
                Player viewer = Bukkit.getPlayer(sub.viewerId());
                if (viewer == null || !viewer.isOnline()) {
                    current.remove(sub);
                    continue;
                }
                viewer.getScheduler().run(plugin, _ -> {
                    if (viewer.isOnline() && plugin.isEnabled()) {
                        sub.refreshOnEntity().run();
                    }
                }, null);
            }
        }, debounceTicks);
    }

    public void clear() {
        topics.clear();
        scheduled.clear();
    }
}
