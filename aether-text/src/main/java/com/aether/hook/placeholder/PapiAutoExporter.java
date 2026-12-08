package com.aether.hook.placeholder;

import com.aether.text.placeholder.registry.CompiledExpansion;
import me.clip.placeholderapi.events.ExpansionsLoadedEvent;
import me.clip.placeholderapi.expansion.Cacheable;
import me.clip.placeholderapi.expansion.Cleanable;
import me.clip.placeholderapi.expansion.PlaceholderExpansion;
import me.clip.placeholderapi.expansion.Relational;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.HandlerList;
import org.bukkit.event.Listener;

import java.util.HashMap;
import java.util.List;
import java.util.Map;

final class PapiAutoExporter implements Listener {
    private final AetherPlaceholders runtime;
    private final Map<String, Adapter> adapters = new HashMap<>();

    private PapiAutoExporter(AetherPlaceholders runtime) {
        this.runtime = runtime;
    }

    static void install(AetherPlaceholders runtime) {
        var exporter = new PapiAutoExporter(runtime);
        runtime.host().getServer().getPluginManager().registerEvents(exporter, runtime.host());
        runtime.exports(exporter::sync, exporter::isExported, exporter::close);
    }

    private synchronized boolean isExported(String identifier) {
        Adapter adapter = adapters.get(identifier);
        return adapter != null && adapter.isRegistered();
    }

    private synchronized void sync() {
        List<CompiledExpansion> wanted = runtime.hub().expansions().stream()
                .filter(CompiledExpansion::exportToPapi).filter(expansion -> !expansion.documents().isEmpty()).toList();
        adapters.values().removeIf(adapter -> {
            if (wanted.contains(adapter.expansion)) {
                return false;
            }
            if (adapter.isRegistered()) adapter.unregister();
            return true;
        });
        for (CompiledExpansion expansion : wanted) {
            Adapter adapter = adapters.computeIfAbsent(expansion.identifier(), ignored -> new Adapter(expansion));
            if (!adapter.isRegistered()) {
                adapter.register();
            }
        }
    }

    @EventHandler
    public void onExpansionsLoaded(ExpansionsLoadedEvent event) {
        runtime.requestExportSync();
    }

    private synchronized void close() {
        HandlerList.unregisterAll(this);
        for (Adapter adapter : adapters.values()) {
            if (adapter.isRegistered()) adapter.unregister();
        }
        adapters.clear();
    }

    static final class Adapter extends PlaceholderExpansion implements Relational, Cacheable, Cleanable {
        private final CompiledExpansion expansion;

        Adapter(CompiledExpansion expansion) {
            this.expansion = expansion;
        }

        @Override public String getIdentifier() { return expansion.identifier(); }
        @Override public String getAuthor() { return expansion.author(); }
        @Override public String getVersion() { return expansion.version(); }
        @Override public List<String> getPlaceholders() { return expansion.documents(); }
        @Override public boolean persist() { return true; }
        @Override public void clear() { expansion.clearCache(); }

        @Override
        public void cleanup(Player player) {
            // AetherPlaceholders invalidates every registered expansion on quit.
        }

        @Override
        public String onRequest(OfflinePlayer player, String params) {
            return expansion.resolve(player, params);
        }

        @Override
        public String onPlaceholderRequest(Player viewer, Player target, String params) {
            return expansion.resolveRelational(viewer, target, params);
        }
    }
}
