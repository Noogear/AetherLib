package com.aether.trigger.builtin;

import com.aether.runtime.scheduler.AetherScheduler;
import com.aether.trigger.bus.FactExtractor;
import com.aether.trigger.bus.MutableSignal;
import com.aether.trigger.bus.TriggerBus;
import io.papermc.paper.threadedregions.scheduler.ScheduledTask;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CopyOnWriteArrayList;

public final class RepetitiveChannel implements AutoCloseable {
    public static final String PLAYER = "repetitive:player";
    public static final String SERVER = "repetitive:server";

    private static final Set<String> PLAYER_KEYS = Set.of("world", "x", "y", "z");

    static final FactExtractor<Player> PLAYER_LOCATION_EXTRACTOR = new FactExtractor<>() {
        @Override
        public @Nullable Object raw(Player player, MutableSignal signal, String key) {
            if (player == null) return null;
            return switch (key) {
                case "world" -> player.getWorld();
                case "x" -> player.getX();
                case "y" -> player.getY();
                case "z" -> player.getZ();
                default -> null;
            };
        }

        @Override
        public double numeric(Player player, MutableSignal signal, String key) {
            if (player == null) return Double.NaN;
            return switch (key) {
                case "x" -> player.getX();
                case "y" -> player.getY();
                case "z" -> player.getZ();
                default -> Double.NaN;
            };
        }

        @Override
        public @Nullable String string(Player player, MutableSignal signal, String key) {
            if (player == null) return null;
            return switch (key) {
                case "world" -> player.getWorld().getName();
                case "x" -> Integer.toString((int) Math.floor(player.getX()));
                case "y" -> Integer.toString((int) Math.floor(player.getY()));
                case "z" -> Integer.toString((int) Math.floor(player.getZ()));
                default -> null;
            };
        }

        @Override
        public Set<String> keys() {
            return PLAYER_KEYS;
        }
    };

    private final TriggerBus bus;
    private final AetherScheduler scheduler;
    private final ScheduledTask task;
    private final CopyOnWriteArrayList<String> playerChannels = new CopyOnWriteArrayList<>();
    private List<? extends Player> round = List.of();
    private int next;

    public RepetitiveChannel(Plugin host, TriggerBus bus) {
        this.bus = bus;
        this.scheduler = new AetherScheduler(host);
        playerChannels.add(PLAYER);
        task = scheduler.runGlobalTimer(_ -> tick(), 10, 10);
    }

    public AutoCloseable samplePlayers(String id) {
        TriggerBus.validateId(id);
        if (!playerChannels.addIfAbsent(id)) throw new IllegalArgumentException("Already sampled: " + id);
        return () -> playerChannels.remove(id);
    }

    private void tick() {
        if (bus.demand(SERVER) != 0) {
            bus.publish(SERVER, null, null, 1.0, null, FactExtractor.empty());
        }
        boolean active = false;
        for (String channel : playerChannels) {
            if (bus.demand(channel) != 0) {
                active = true;
                break;
            }
        }
        if (!active) {
            round = List.of();
            next = 0;
            return;
        }
        if (next >= round.size()) {
            round = new ArrayList<>(Bukkit.getOnlinePlayers());
            next = 0;
        }
        for (int checked = 0; checked < 2 && next < round.size(); checked++) {
            Player player = round.get(next++);
            scheduler.runForEntity(player, () -> {
                for (String channel : playerChannels) {
                    if (bus.demand(channel) != 0) {
                        bus.publish(channel, player, null, 1.0, player, PLAYER_LOCATION_EXTRACTOR);
                    }
                }
            }, null);
        }
    }

    @Override
    public void close() {
        task.cancel();
        playerChannels.clear();
    }
}
