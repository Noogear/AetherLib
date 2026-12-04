package com.aether.extension;

import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Objects;

/**
 * Immutable metadata descriptor for an addon loaded from {@code addon.yml} or registered externally.
 */
public record AddonManifest(
        String id,
        String name,
        String version,
        String apiVersion,
        String mainClass,
        List<String> depend,
        List<String> softDepend,
        List<String> authors
) {
    public AddonManifest {
        Objects.requireNonNull(id, "id");
        if (id.isBlank()) {
            throw new IllegalArgumentException("Addon id must not be blank");
        }
        Objects.requireNonNull(mainClass, "mainClass");
        if (mainClass.isBlank()) {
            throw new IllegalArgumentException("Addon mainClass must not be blank");
        }
        name = (name == null || name.isBlank()) ? id : name;
        version = (version == null || version.isBlank()) ? "1.0.0" : version;
        apiVersion = (apiVersion == null || apiVersion.isBlank()) ? "1.0" : apiVersion;
        depend = depend != null ? List.copyOf(depend) : List.of();
        softDepend = softDepend != null ? List.copyOf(softDepend) : List.of();
        authors = authors != null ? List.copyOf(authors) : List.of();
    }

    /**
     * Checks semantic major.minor compatibility against the host's {@code hostApiVersion}:
     * major versions must match and addon's required minor version must not exceed host's minor version.
     */
    public boolean isApiCompatible(@Nullable String hostApiVersion) {
        if (hostApiVersion == null || hostApiVersion.isBlank()) {
            return true;
        }
        int[] req = parseMajorMinor(this.apiVersion);
        int[] host = parseMajorMinor(hostApiVersion);
        if (req == null || host == null) {
            return true;
        }
        return req[0] == host[0] && req[1] <= host[1];
    }

    private static int @Nullable [] parseMajorMinor(String ver) {
        String cleaned = ver.trim();
        int dash = cleaned.indexOf('-');
        if (dash > 0) {
            cleaned = cleaned.substring(0, dash);
        }
        String[] parts = cleaned.split("\\.");
        if (parts.length == 0) {
            return null;
        }
        try {
            int major = Integer.parseInt(parts[0]);
            int minor = parts.length > 1 ? Integer.parseInt(parts[1]) : 0;
            return new int[]{major, minor};
        } catch (NumberFormatException ex) {
            return null;
        }
    }
}
