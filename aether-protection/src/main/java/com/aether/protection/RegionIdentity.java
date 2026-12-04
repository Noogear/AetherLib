package com.aether.protection;

import java.util.Objects;

/**
 * Stable identifier for an island, claim, or plot region returned by a {@link RegionQuotaProvider}.
 */
public record RegionIdentity(String provider, String id) {

    public RegionIdentity {
        Objects.requireNonNull(provider, "provider");
        Objects.requireNonNull(id, "id");
        provider = provider.trim();
        id = id.trim();
        if (provider.isEmpty() || id.isEmpty()) {
            throw new IllegalArgumentException("RegionIdentity provider and id must not be blank");
        }
    }

    public String compositeKey() {
        return provider + ":" + id;
    }
}
