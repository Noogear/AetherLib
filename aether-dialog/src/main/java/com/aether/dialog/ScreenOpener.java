package com.aether.dialog;

import com.aether.runtime.hub.AetherServiceHub;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Predicate;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;

@FunctionalInterface
public interface ScreenOpener {
    boolean open(Player player, String id, Map<String, ?> variables, Runnable back);

    final class Registry {
        private record Scope(Plugin owner, String channel) {}
        private final ConcurrentHashMap<Scope, CopyOnWriteArrayList<Entry>> openers = new ConcurrentHashMap<>();
        private record Entry(ScreenOpener opener, Predicate<String> exists) {}

        public static Registry forPlugin(Plugin plugin) {
            return AetherServiceHub.forPlugin(plugin).engine(Registry.class, _ -> new Registry());
        }

        public AutoCloseable register(Plugin owner, String channel, ScreenOpener opener, Predicate<String> exists) {
            var scope = new Scope(owner, channel);
            var entry = new Entry(opener, exists);
            openers.compute(scope, (_, current) -> {
                var list = current == null ? new CopyOnWriteArrayList<Entry>() : current;
                list.add(entry);
                return list;
            });
            return () -> openers.computeIfPresent(scope, (_, current) -> {
                current.remove(entry);
                return current.isEmpty() ? null : current;
            });
        }

        public boolean open(Plugin owner, Player player, String channel, String id, Map<String, ?> vars, Runnable back) {
            var entries = openers.get(new Scope(owner, channel));
            if (entries == null) return false;
            for (var entry : entries) if (entry.opener().open(player, id, vars, back)) return true;
            return false;
        }

        public boolean exists(Plugin owner, String channel, String id) {
            var entries = openers.get(new Scope(owner, channel));
            return entries != null && entries.stream().anyMatch(entry -> entry.exists().test(id));
        }

        public boolean hasChannel(Plugin owner, String channel) {
            var entries = openers.get(new Scope(owner, channel));
            return entries != null && !entries.isEmpty();
        }
    }
}
