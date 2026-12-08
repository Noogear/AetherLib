package com.aether.dialog;

import com.aether.runtime.scheduler.AetherScheduler;
import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import java.util.concurrent.ConcurrentHashMap;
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
    private final RegistryClickGuard guard = new RegistryClickGuard();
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
}
