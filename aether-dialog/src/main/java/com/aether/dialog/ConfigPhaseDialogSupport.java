package com.aether.dialog;

import com.aether.runtime.scheduler.AetherScheduler;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.time.Duration;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Function;
import net.kyori.adventure.key.Key;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

public final class ConfigPhaseDialogSupport implements Listener, AutoCloseable {
    @FunctionalInterface
    public interface ClickCallback {
        void handle(PlayerConfigurationConnection connection, Key key,
                    net.kyori.adventure.nbt.api.BinaryTagHolder tag, DialogResponseView response);
    }

    private record State(PlayerConfigurationConnection owner, String prefix, long deadline, ClickCallback handler) {}

    private final ConcurrentHashMap<UUID, State> sessions = new ConcurrentHashMap<>();
    private final AetherScheduler scheduler;

    public ConfigPhaseDialogSupport(Plugin plugin) {
        scheduler = new AetherScheduler(plugin);
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    public void open(PlayerConfigurationConnection connection, Duration lifetime, Function<Key, Dialog> factory,
                     BiConsumer<PlayerConfigurationConnection, DialogResponseView> handler) {
        openMulti(connection, lifetime, prefix -> factory.apply(Key.key("aether_dialog", prefix)),
                (conn, _, _, view) -> handler.accept(conn, view));
    }

    public void openMulti(PlayerConfigurationConnection connection, Duration lifetime,
                          Function<String, Dialog> factory, ClickCallback handler) {
        UUID id = connection.getProfile().getUniqueId();
        if (id == null) throw new IllegalArgumentException("Configuration dialog requires an identified profile");
        if (lifetime.isNegative() || lifetime.isZero() || lifetime.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("Configuration dialog lifetime must be within one day");
        }
        String prefix = "configuration/" + UUID.randomUUID();
        var dialog = factory.apply(prefix);
        var state = new State(connection, prefix, System.nanoTime() + lifetime.toNanos(), handler);
        sessions.put(id, state);
        scheduler.runAsyncLater(() -> sessions.remove(id, state), Math.max(1, lifetime.toMillis()), TimeUnit.MILLISECONDS);
        connection.getAudience().showDialog(dialog);
    }

    @EventHandler public void click(PlayerCustomClickEvent event) {
        if (!(event.getCommonConnection() instanceof PlayerConfigurationConnection connection)) return;
        UUID id = connection.getProfile().getUniqueId();
        if (id == null) return;
        var state = sessions.get(id);
        Key key = event.getIdentifier();
        boolean matched = "aether_dialog".equals(key.namespace())
                && (key.value().equals(state == null ? null : state.prefix())
                || (state != null && key.value().startsWith(state.prefix() + "/")));
        if (state != null && state.owner() == connection && matched
                && System.nanoTime() - state.deadline() < 0 && sessions.remove(id, state)) {
            var tag = event.getTag();
            var view = event.getDialogResponseView();
            scheduler.runAsync(() -> state.handler().handle(connection, key, tag, view));
        }
    }

    @EventHandler public void disconnect(com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent event) {
        sessions.remove(event.getPlayerUniqueId());
    }

    @Override public void close() {
        HandlerList.unregisterAll(this);
        sessions.clear();
    }
}
