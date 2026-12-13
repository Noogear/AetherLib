package com.aether.kernel;

import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Structured outcome of an atomic {@link ReloadCoordinator} execution.
 */
public sealed interface ReloadReport permits ReloadReport.Success, ReloadReport.Failure, ReloadReport.AlreadyRunning {

    record Success(long durationMillis, List<String> reloadedModules) implements ReloadReport {
        public Success {
            reloadedModules = List.copyOf(reloadedModules);
        }
    }

    record Failure(String failedModuleId, String message, @Nullable Throwable cause, long durationMillis) implements ReloadReport {}

    record AlreadyRunning() implements ReloadReport {}

    default boolean isSuccess() {
        return this instanceof Success;
    }
}
