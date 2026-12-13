package com.aether.protection;

import org.jetbrains.annotations.Nullable;

/**
 * Outcome of a protection check. When denied, {@code culprit} and {@code listenerClass}
 * identify the denying plugin/provider and listener class so conflicts are immediately diagnosable.
 */
public record Verdict(
    boolean allowed,
    @Nullable String culprit,
    @Nullable String listenerClass,
    VerdictSource source,
    @Nullable VerdictReason reason
) {

    public Verdict {
        if (source == null) {
            source = VerdictSource.PROBE;
        }
    }

    public static Verdict allow() {
        return allow(VerdictSource.PROBE);
    }

    public static Verdict allow(VerdictSource source) {
        return new Verdict(true, null, null, source, null);
    }

    public static Verdict deny(VerdictSource source, VerdictReason reason) {
        return new Verdict(false, null, null, source, reason);
    }

    public static Verdict deny(
        VerdictSource source,
        @Nullable String culprit,
        @Nullable String listenerClass,
        VerdictReason reason
    ) {
        return new Verdict(false, culprit, listenerClass, source, reason);
    }

    /** Human-readable culprit description including listener class when available, falling back to {@link #reason}. */
    public @Nullable String describeCulprit() {
        if (culprit == null && listenerClass == null) {
            return reason != null ? reason.name() : null;
        }
        if (culprit != null && listenerClass != null && !listenerClass.isBlank()) {
            return culprit + " (" + listenerClass + ")";
        }
        return culprit != null ? culprit : listenerClass;
    }
}
