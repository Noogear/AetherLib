package com.aether.protection;

/**
 * How the verdicts of multiple probes are merged when {@link ProbeMode#BOTH} is used.
 */
public enum ProbePolicy {

    /** Allow if any probe allows. Lenient: one permissive probe is enough. */
    ANY_ALLOW,

    /** Allow only if every probe allows. Strict: a single denial wins. */
    ALL_ALLOW
}
