package com.aether.protection;

import java.util.List;

/**
 * Runtime settings for {@link ProtectionService}. Immutable and framework agnostic:
 * hosts bind their own configuration format and convert to this type.
 */
public record ProtectionConfig(
    boolean disabled,
    ProbeMode probeMode,
    ProbePolicy probePolicy,
    List<String> ignoredWorlds,
    List<String> ignoredListeners,
    boolean reportCulprit,
    int cacheSeconds,
    boolean logDenials,
    List<String> excludedPlugins
) {

    public static final ProtectionConfig DEFAULT = new ProtectionConfig(
        false,
        ProbeMode.BREAK,
        ProbePolicy.ANY_ALLOW,
        List.of(),
        List.of(),
        true,
        30,
        false,
        List.of()
    );

    public ProtectionConfig {
        if (probeMode == null) probeMode = ProbeMode.BREAK;
        if (probePolicy == null) probePolicy = ProbePolicy.ANY_ALLOW;
        ignoredWorlds = ignoredWorlds == null ? List.of() : List.copyOf(ignoredWorlds);
        ignoredListeners = ignoredListeners == null ? List.of() : List.copyOf(ignoredListeners);
        excludedPlugins = excludedPlugins == null ? List.of() : List.copyOf(excludedPlugins);
        if (cacheSeconds < 0) cacheSeconds = 0;
    }

    public ProtectionConfig(
        boolean disabled,
        ProbeMode probeMode,
        ProbePolicy probePolicy,
        List<String> ignoredWorlds,
        List<String> ignoredListeners,
        boolean reportCulprit,
        int cacheSeconds
    ) {
        this(disabled, probeMode, probePolicy, ignoredWorlds, ignoredListeners, reportCulprit, cacheSeconds, reportCulprit, List.of());
    }

    public boolean enabled() {
        return !disabled;
    }
}
