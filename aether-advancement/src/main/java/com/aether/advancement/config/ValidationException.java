package com.aether.advancement.config;

import java.util.List;
import java.util.stream.Collectors;

public final class ValidationException extends IllegalArgumentException {
    private final List<ValidationDiagnostic> diagnostics;

    public ValidationException(List<ValidationDiagnostic> diagnostics) {
        super(formatMessage(diagnostics));
        this.diagnostics = diagnostics == null ? List.of() : List.copyOf(diagnostics);
    }

    public List<ValidationDiagnostic> diagnostics() {
        return diagnostics;
    }

    private static String formatMessage(List<ValidationDiagnostic> diagnostics) {
        if (diagnostics == null || diagnostics.isEmpty()) return "Validation failed";
        return diagnostics.stream().map(ValidationDiagnostic::format).collect(Collectors.joining("; "));
    }
}
