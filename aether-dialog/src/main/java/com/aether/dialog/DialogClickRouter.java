package com.aether.dialog;

import com.aether.runtime.scheduler.AetherScheduler;
import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.plugin.Plugin;

public final class DialogClickRouter implements Listener, AutoCloseable {
    @FunctionalInterface
    public interface ClickHandler {
        void handle(Player player, BinaryTagHolder tag, io.papermc.paper.dialog.DialogResponseView response);
    }

    private final AetherScheduler scheduler;
    private final ClickGuard guard = new ClickGuard();
    private final ConcurrentHashMap<Key, ClickHandler> registryClicks = new ConcurrentHashMap<>();

    public DialogClickRouter(Plugin plugin) {
        scheduler = new AetherScheduler(plugin);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public AutoCloseable register(Key key, BiConsumer<Player, BinaryTagHolder> handler) {
        return registerWithResponse(key, (player, tag, _) -> handler.accept(player, tag));
    }

    public AutoCloseable registerWithResponse(Key key, ClickHandler handler) {
        if (registryClicks.putIfAbsent(key, handler) != null) throw new IllegalArgumentException("Duplicate dialog click ID " + key);
        return () -> registryClicks.remove(key, handler);
    }

    @EventHandler public void click(PlayerCustomClickEvent event) {
        Key key = event.getIdentifier();
        var handler = registryClicks.get(key);
        if (handler == null || !(event.getCommonConnection() instanceof PlayerGameConnection connection)) return;
        Player player = connection.getPlayer();
        var release = guard.acquire(player.getUniqueId(), System.nanoTime());
        if (release == null) return;
        var tag = event.getTag();
        var response = event.getDialogResponseView();
        scheduler.runHereOrForEntity(player, () -> {
            try {
                if (player.isOnline() && registryClicks.get(key) == handler) handler.handle(player, tag, response);
            } finally {
                release.run();
            }
        }, release);
    }

    @EventHandler public void quit(PlayerQuitEvent event) { guard.forget(event.getPlayer().getUniqueId()); }

    @Override public void close() {
        HandlerList.unregisterAll(this);
        registryClicks.clear();
    }

    static final class ClickGuard {
        private static final int PRUNE_THRESHOLD = 4096;
        private record Entry(long start, AtomicBoolean inFlight) {}
        private final long interval;
        private final ConcurrentHashMap<UUID, Entry> entries = new ConcurrentHashMap<>();

        ClickGuard() { this(Duration.ofMillis(250)); }

        ClickGuard(Duration cooldown) {
            this.interval = Math.max(0L, cooldown.toNanos());
        }

        Runnable acquire(UUID player, long now) {
            if (entries.size() >= PRUNE_THRESHOLD) {
                entries.entrySet().removeIf(e -> !e.getValue().inFlight().get() && now - e.getValue().start() >= interval);
            }
            var next = new Entry(now, new AtomicBoolean(true));
            var found = entries.compute(player, (_, old) -> old == null
                    || !old.inFlight().get() && now - old.start() >= interval ? next : old);
            return found == next ? () -> next.inFlight().set(false) : null;
        }

        void forget(UUID player) { entries.remove(player); }
    }
}
