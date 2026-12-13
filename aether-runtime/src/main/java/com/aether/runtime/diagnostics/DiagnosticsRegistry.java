package com.aether.runtime.diagnostics;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.plugin.Plugin;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Supplier;

/**
 * Shared diagnostic probe registry enabling every Aether plugin and module to publish structured
 * runtime health metrics into {@code /aetherlib status [plugin]} and per-plugin status commands.
 */
public final class DiagnosticsRegistry implements AutoCloseable {

    public record SectionKey(String plugin, String section) implements Comparable<SectionKey> {
        public SectionKey {
            plugin = Objects.requireNonNull(plugin, "plugin").trim();
            section = Objects.requireNonNull(section, "section").trim();
        }

        @Override
        public int compareTo(SectionKey other) {
            int cmp = plugin.compareToIgnoreCase(other.plugin);
            return cmp != 0 ? cmp : section.compareToIgnoreCase(other.section);
        }
    }

    public record Snapshot(String plugin, String section, Map<String, Object> metrics) {
        public Snapshot {
            metrics = Map.copyOf(metrics);
        }
    }

    private final ConcurrentHashMap<SectionKey, Supplier<Map<String, Object>>> probes = new ConcurrentHashMap<>();

    public static DiagnosticsRegistry sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(DiagnosticsRegistry.class, _ -> new DiagnosticsRegistry());
    }

    public AutoCloseable register(String pluginName, String sectionId, Supplier<Map<String, Object>> probe) {
        Objects.requireNonNull(probe, "probe");
        SectionKey key = new SectionKey(pluginName, sectionId);
        probes.put(key, probe);
        return () -> probes.remove(key, probe);
    }

    public AutoCloseable register(Plugin owner, String sectionId, Supplier<Map<String, Object>> probe) {
        AutoCloseable handle = register(owner.getName(), sectionId, probe);
        return AetherServiceHub.forPlugin(owner).track(owner, handle);
    }

    public List<Snapshot> collectAll() {
        return collectFiltered(null);
    }

    public List<Snapshot> collectForPlugin(String pluginName) {
        return collectFiltered(pluginName);
    }

    public List<String> registeredPlugins() {
        return probes.keySet().stream()
                .map(SectionKey::plugin)
                .distinct()
                .sorted(String.CASE_INSENSITIVE_ORDER)
                .toList();
    }

    private List<Snapshot> collectFiltered(String pluginFilter) {
        String norm = pluginFilter == null || pluginFilter.isBlank() ? null : pluginFilter.trim().toLowerCase(Locale.ROOT);
        List<SectionKey> keys = new ArrayList<>(probes.keySet());
        keys.sort(Comparator.naturalOrder());
        List<Snapshot> out = new ArrayList<>(keys.size());
        for (SectionKey key : keys) {
            if (norm != null && !key.plugin().toLowerCase(Locale.ROOT).equals(norm)) {
                continue;
            }
            Supplier<Map<String, Object>> probe = probes.get(key);
            if (probe == null) continue;
            try {
                Map<String, Object> raw = probe.get();
                Map<String, Object> safe = new LinkedHashMap<>();
                if (raw != null) {
                    raw.forEach((k, v) -> {
                        if (k != null && v != null) safe.put(k, v);
                    });
                }
                out.add(new Snapshot(key.plugin(), key.section(), safe));
            } catch (Throwable ex) {
                out.add(new Snapshot(key.plugin(), key.section(), Map.of("error", ex.getClass().getSimpleName() + ": " + ex.getMessage())));
            }
        }
        return List.copyOf(out);
    }

    @Override
    public void close() {
        probes.clear();
    }
}
