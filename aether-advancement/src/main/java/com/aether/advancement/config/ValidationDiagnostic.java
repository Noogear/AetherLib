package com.aether.advancement.config;

import java.util.Objects;

public record ValidationDiagnostic(String severity, String source, String path, String message) {
    public static final String ERROR = "ERROR";
    public static final String WARN = "WARN";

    public ValidationDiagnostic {
        severity = Objects.requireNonNull(severity, "severity");
        source = source == null ? "" : source;
        path = path == null ? "" : path;
        message = Objects.requireNonNull(message, "message");
    }

    public static ValidationDiagnostic error(String source, String path, String message) {
        return new ValidationDiagnostic(ERROR, source, path, message);
    }

    public static ValidationDiagnostic warn(String source, String path, String message) {
        return new ValidationDiagnostic(WARN, source, path, message);
    }

    public String format() {
        String loc = source.isEmpty() ? path : (path.isEmpty() ? source : source + " @ " + path);
        return "[" + severity + "] " + (loc.isEmpty() ? "" : loc + ": ") + message;
    }
}
