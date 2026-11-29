package com.aether.protection;

/**
 * Tri-state outcome returned by a {@link ProtectionProvider}.
 * Distinguishes an authoritative allow from "this location is outside my jurisdiction".
 */
public enum ProviderDecision {

    /** Explicitly allowed by this provider; skips synthetic event probes unless another provider denies. */
    ALLOW,

    /** Explicitly denied by this provider; immediately blocks the action. */
    DENY,

    /** Outside this provider's scope; defer to remaining providers and synthetic event probes. */
    ABSTAIN
}
