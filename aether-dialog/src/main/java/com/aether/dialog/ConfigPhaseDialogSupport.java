package com.aether.dialog;

import com.aether.runtime.scheduler.AetherScheduler;
import com.destroystokyo.paper.event.player.PlayerConnectionCloseEvent;
import io.papermc.paper.connection.PlayerConfigurationConnection;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.time.Duration;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.LongSupplier;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.plugin.Plugin;

public final class ConfigPhaseDialogSupport implements Listener, AutoCloseable {
    @FunctionalInterface
    public interface ClickCallback {
        void handle(PlayerConfigurationConnection connection, Key key,
                    BinaryTagHolder tag, DialogResponseView response);
    }

    private record State(PlayerConfigurationConnection owner, String prefix, long deadline, ClickCallback handler) {}

    private final ConcurrentHashMap<UUID, State> sessions = new ConcurrentHashMap<>();
    private final LongSupplier nanoClock;
    private final BiConsumer<Runnable, Long> delayedRunner;
    private final Consumer<Runnable> asyncRunner;

    public ConfigPhaseDialogSupport(Plugin plugin) {
        var scheduler = new AetherScheduler(plugin);
        this.nanoClock = System::nanoTime;
        this.delayedRunner = (task, delayMs) -> scheduler.runAsyncLater(task, delayMs, TimeUnit.MILLISECONDS);
        this.asyncRunner = scheduler::runAsync;
        plugin.getServer().getPluginManager().registerEvents(this, plugin);
    }

    ConfigPhaseDialogSupport(LongSupplier nanoClock, BiConsumer<Runnable, Long> delayedRunner, Consumer<Runnable> asyncRunner) {
        this.nanoClock = Objects.requireNonNull(nanoClock, "nanoClock");
        this.delayedRunner = Objects.requireNonNull(delayedRunner, "delayedRunner");
        this.asyncRunner = Objects.requireNonNull(asyncRunner, "asyncRunner");
    }

    public void open(PlayerConfigurationConnection connection, Duration lifetime, Function<Key, Dialog> factory,
                     BiConsumer<PlayerConfigurationConnection, DialogResponseView> handler) {
        Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(handler, "handler");
        openMulti(connection, lifetime, prefix -> factory.apply(Key.key("aether_dialog", prefix)),
                (conn, _, _, view) -> handler.accept(conn, view));
    }

    public void openMulti(PlayerConfigurationConnection connection, Duration lifetime,
                          Function<String, Dialog> factory, ClickCallback handler) {
        Objects.requireNonNull(connection, "connection");
        Objects.requireNonNull(lifetime, "lifetime");
        Objects.requireNonNull(factory, "factory");
        Objects.requireNonNull(handler, "handler");
        UUID id = connection.getProfile().getId();
        if (id == null) throw new IllegalArgumentException("Configuration dialog requires an identified profile");
        if (lifetime.isNegative() || lifetime.isZero() || lifetime.compareTo(Duration.ofDays(1)) > 0) {
            throw new IllegalArgumentException("Configuration dialog lifetime must be within one day");
        }
        String prefix = "configuration/" + UUID.randomUUID();
        var dialog = factory.apply(prefix);
        var state = new State(connection, prefix, nanoClock.getAsLong() + lifetime.toNanos(), handler);
        sessions.put(id, state);
        delayedRunner.accept(() -> sessions.remove(id, state), Math.max(1L, lifetime.toMillis()));
        connection.getAudience().showDialog(dialog);
    }

    @EventHandler public void click(PlayerCustomClickEvent event) {
        if (!(event.getCommonConnection() instanceof PlayerConfigurationConnection connection)) return;
        handleClick(connection, event.getIdentifier(), event.getTag(), event.getDialogResponseView());
    }

    boolean handleClick(PlayerConfigurationConnection connection, Key key,
                        BinaryTagHolder tag, DialogResponseView view) {
        UUID id = connection.getProfile().getId();
        if (id == null) return false;
        var state = sessions.get(id);
        if (state == null || state.owner() != connection) return false;
        boolean matched = "aether_dialog".equals(key.namespace())
                && (key.value().equals(state.prefix()) || key.value().startsWith(state.prefix() + "/"));
        if (!matched || nanoClock.getAsLong() - state.deadline() >= 0 || !sessions.remove(id, state)) {
            return false;
        }
        asyncRunner.accept(() -> state.handler().handle(connection, key, tag, view));
        return true;
    }

    @EventHandler public void disconnect(PlayerConnectionCloseEvent event) {
        forget(event.getPlayerUniqueId());
    }

    void forget(UUID playerId) {
        if (playerId != null) sessions.remove(playerId);
    }

    int activeSessionCount() {
        return sessions.size();
    }

    @Override public void close() {
        HandlerList.unregisterAll(this);
        sessions.clear();
    }
}
