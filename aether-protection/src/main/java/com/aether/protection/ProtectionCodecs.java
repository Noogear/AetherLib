package com.aether.protection;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.codec.ConfigCodec;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Bidirectional {@link ConfigCodec} for {@link ProtectionConfig}.
 */
public final class ProtectionCodecs {

    private ProtectionCodecs() {
    }

    public static final ConfigCodec<ProtectionConfig> PROTECTION_CONFIG = ConfigCodec.of(
            val -> {
                if (val.isNull()) {
                    return ProtectionConfig.DEFAULT;
                }
                return parse(val.asSection());
            },
            (cfg, ctx) -> encode(cfg != null ? cfg : ProtectionConfig.DEFAULT)
    );

    public static CodecRegistry registerDefaults(CodecRegistry registry) {
        return registry.register(ProtectionConfig.class, PROTECTION_CONFIG);
    }

    public static ProtectionConfig parse(ConfigSection sec) {
        ProtectionConfig d = ProtectionConfig.DEFAULT;
        boolean disabled = sec.has("disabled")
                ? sec.getBoolean("disabled", d.disabled())
                : !sec.getBoolean("enabled", !d.disabled());
        ProbeMode mode = parseEnum(ProbeMode.class, sec.getString("probe-mode", null), d.probeMode());
        ProbePolicy policy = parseEnum(ProbePolicy.class, sec.getString("probe-policy", null), d.probePolicy());
        List<String> ignoredWorlds = sec.has("ignored-worlds") ? sec.getStringList("ignored-worlds") : d.ignoredWorlds();
        List<String> ignoredListeners = sec.has("ignored-listeners") ? sec.getStringList("ignored-listeners") : d.ignoredListeners();
        boolean reportCulprit = sec.getBoolean("report-culprit", d.reportCulprit());
        int cacheSeconds = Math.max(0, sec.getInt("cache-seconds", d.cacheSeconds()));
        boolean logDenials = sec.getBoolean("log-denials", d.logDenials());
        List<String> excludedPlugins = sec.has("excluded-plugins") ? sec.getStringList("excluded-plugins") : d.excludedPlugins();
        return new ProtectionConfig(
                disabled, mode, policy, ignoredWorlds, ignoredListeners,
                reportCulprit, cacheSeconds, logDenials, excludedPlugins
        );
    }

    public static ConfigNode encode(ProtectionConfig cfg) {
        List<ConfigNode.MapEntry> entries = new ArrayList<>();
        entries.add(ConfigNode.MapEntry.of("disabled", ConfigNode.ScalarNode.of(cfg.disabled())));
        entries.add(ConfigNode.MapEntry.of("probe-mode", ConfigNode.ScalarNode.of(cfg.probeMode().name())));
        entries.add(ConfigNode.MapEntry.of("probe-policy", ConfigNode.ScalarNode.of(cfg.probePolicy().name())));
        entries.add(ConfigNode.MapEntry.of("ignored-worlds", stringListNode(cfg.ignoredWorlds())));
        entries.add(ConfigNode.MapEntry.of("ignored-listeners", stringListNode(cfg.ignoredListeners())));
        entries.add(ConfigNode.MapEntry.of("report-culprit", ConfigNode.ScalarNode.of(cfg.reportCulprit())));
        entries.add(ConfigNode.MapEntry.of("cache-seconds", ConfigNode.ScalarNode.of(cfg.cacheSeconds())));
        entries.add(ConfigNode.MapEntry.of("log-denials", ConfigNode.ScalarNode.of(cfg.logDenials())));
        entries.add(ConfigNode.MapEntry.of("excluded-plugins", stringListNode(cfg.excludedPlugins())));
        return ConfigNode.MapNode.ofEntries(entries);
    }

    private static ConfigNode.ListNode stringListNode(List<String> items) {
        List<ConfigNode> nodes = items.stream().<ConfigNode>map(ConfigNode.ScalarNode::of).toList();
        return ConfigNode.ListNode.of(nodes);
    }

    private static <E extends Enum<E>> E parseEnum(Class<E> type, String raw, E fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return Enum.valueOf(type, raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }
}
