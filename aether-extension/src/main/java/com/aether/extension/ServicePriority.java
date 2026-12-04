package com.aether.extension;

/**
 * Resolution priority for implementations registered in a {@link ServiceRegistry}.
 * Higher priorities take precedence when resolving a single active provider.
 */
public enum ServicePriority {
    LOWEST,
    LOW,
    NORMAL,
    HIGH,
    HIGHEST
}
