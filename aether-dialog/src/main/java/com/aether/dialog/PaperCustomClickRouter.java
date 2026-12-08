package com.aether.dialog;

import com.aether.runtime.hub.AetherServiceHub;
import com.github.benmanes.caffeine.cache.Cache;
import com.github.benmanes.caffeine.cache.Caffeine;
import com.github.benmanes.caffeine.cache.Expiry;
import io.papermc.paper.connection.PlayerGameConnection;
import io.papermc.paper.event.player.PlayerCustomClickEvent;
import net.kyori.adventure.key.Key;
import net.kyori.adventure.nbt.api.BinaryTagHolder;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.event.server.PluginDisableEvent;
import org.bukkit.plugin.Plugin;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.IntConsumer;

final class PaperCustomClickRouter implements Listener, AutoCloseable {
    private static final Key KEY = Key.key("aether", "choice");
    private static final int MAX_GROUPS = 16_384;

    private record Group(Plugin owner, UUID viewer, int size, long expiresAt, IntConsumer callback) {}

    private final ConcurrentHashMap<UUID, Set<UUID>> viewerTokens = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Plugin, Set<UUID>> ownerTokens = new ConcurrentHashMap<>();

    private final Cache<UUID, Group> groups = Caffeine.newBuilder()
            .maximumSize(MAX_GROUPS)
            .expireAfter(Expiry.<UUID, Group>writing((_, group) ->
                    Duration.ofMillis(Math.max(0L, group.expiresAt() - System.currentTimeMillis()))))
            .removalListener((token, group, _) -> {
                if (token != null && group != null) detachIndices(token, group);
            })
            .build();

    static PaperCustomClickRouter forPlugin(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(PaperCustomClickRouter.class, PaperCustomClickRouter::new);
    }

    private PaperCustomClickRouter(Plugin host) {
        host.getServer().getPluginManager().registerEvents(this, host);
    }

    List<ClickEvent> choices(Plugin owner, Player player, int size, Duration lifetime, IntConsumer callback) {
        UUID token = UUID.randomUUID();
        UUID viewer = player.getUniqueId();
        groups.put(token, new Group(owner, viewer, size,
                System.currentTimeMillis() + lifetime.toMillis(), callback));
        viewerTokens.computeIfAbsent(viewer, _ -> ConcurrentHashMap.newKeySet()).add(token);
        ownerTokens.computeIfAbsent(owner, _ -> ConcurrentHashMap.newKeySet()).add(token);
        var result = new ArrayList<ClickEvent>(size);
        for (int i = 0; i < size; i++) {
            result.add(ClickEvent.custom(KEY, BinaryTagHolder.binaryTagHolder("\"" + token + ":" + i + "\"")));
        }
        return result;
    }

    @EventHandler
    public void onCustomClick(PlayerCustomClickEvent event) {
        if (!KEY.equals(event.getIdentifier()) || !(event.getCommonConnection() instanceof PlayerGameConnection connection)
                || event.getTag() == null) {
            return;
        }
        String raw = event.getTag().string();
        String payload = unwrapSnbtString(raw);
        if (payload == null || payload.length() < 38 || payload.length() > 48 || payload.charAt(36) != ':') {
            return;
        }
        UUID token;
        int index;
        try {
            token = UUID.fromString(payload.substring(0, 36));
            index = Integer.parseInt(payload, 37, payload.length(), 10);
        } catch (IllegalArgumentException _) {
            return;
        }
        Player player = connection.getPlayer();
        Group group = groups.getIfPresent(token);
        if (group == null || !group.viewer().equals(player.getUniqueId()) || group.expiresAt() <= System.currentTimeMillis()
                || index < 0 || index >= group.size() || !groups.asMap().remove(token, group) || !group.owner().isEnabled()) {
            return;
        }
        player.getScheduler().run(group.owner(), _ -> {
            if (group.owner().isEnabled() && player.isOnline()) {
                group.callback().accept(index);
            }
        }, null);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent event) {
        Set<UUID> tokens = viewerTokens.remove(event.getPlayer().getUniqueId());
        if (tokens != null && !tokens.isEmpty()) {
            groups.invalidateAll(tokens);
        }
    }

    @EventHandler
    public void onDisable(PluginDisableEvent event) {
        Set<UUID> tokens = ownerTokens.remove(event.getPlugin());
        if (tokens != null && !tokens.isEmpty()) {
            groups.invalidateAll(tokens);
        }
    }

    private void detachIndices(UUID token, Group group) {
        viewerTokens.computeIfPresent(group.viewer(), (_, set) -> {
            set.remove(token);
            return set.isEmpty() ? null : set;
        });
        ownerTokens.computeIfPresent(group.owner(), (_, set) -> {
            set.remove(token);
            return set.isEmpty() ? null : set;
        });
    }

    static String unwrapSnbtString(String raw) {
        if (raw == null || raw.isEmpty()) {
            return null;
        }
        int len = raw.length();
        if (len >= 2) {
            char first = raw.charAt(0);
            char last = raw.charAt(len - 1);
            if ((first == '"' && last == '"') || (first == '\'' && last == '\'')) {
                return raw.substring(1, len - 1);
            }
        }
        return raw;
    }

    @Override
    public void close() {
        HandlerList.unregisterAll(this);
        groups.invalidateAll();
        viewerTokens.clear();
        ownerTokens.clear();
    }
}
