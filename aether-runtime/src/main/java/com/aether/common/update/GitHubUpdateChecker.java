package com.aether.common.update;

import com.google.gson.JsonParser;
import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;

/**
 * Lightweight asynchronous GitHub Releases update checker parameterized by {@code owner/repo}.
 */
public final class GitHubUpdateChecker implements AutoCloseable {

    private final String repoSlug;
    private final String currentVersion;
    private final Executor ioExecutor;
    private volatile @Nullable HttpClient client;
    private volatile boolean closed;
    private volatile @Nullable String latestVersion;

    public GitHubUpdateChecker(String owner, String repo, String currentVersion, Executor ioExecutor) {
        this(Objects.requireNonNull(owner, "owner") + "/" + Objects.requireNonNull(repo, "repo"), currentVersion, ioExecutor);
    }

    public GitHubUpdateChecker(String repoSlug, String currentVersion, Executor ioExecutor) {
        this.repoSlug = Objects.requireNonNull(repoSlug, "repoSlug");
        this.currentVersion = currentVersion != null ? currentVersion : "unknown";
        this.ioExecutor = Objects.requireNonNull(ioExecutor, "ioExecutor");
    }

    public String repoSlug() {
        return repoSlug;
    }

    public String currentVersion() {
        return currentVersion;
    }

    public @Nullable String latestVersion() {
        return latestVersion;
    }

    public boolean isUpdateAvailable() {
        String latest = latestVersion;
        if (latest == null || latest.isBlank()) {
            return false;
        }
        return isNewerVersion(latest, currentVersion);
    }

    public static boolean isNewerVersion(String candidate, String current) {
        String a = stripPrefix(candidate);
        String b = stripPrefix(current);
        if (a.equalsIgnoreCase(b)) {
            return false;
        }
        String[] aCore = a.split("[-+]", 2)[0].split("\\.");
        String[] bCore = b.split("[-+]", 2)[0].split("\\.");
        int max = Math.max(aCore.length, bCore.length);
        for (int i = 0; i < max; i++) {
            int av = i < aCore.length ? parseIntSafe(aCore[i]) : 0;
            int bv = i < bCore.length ? parseIntSafe(bCore[i]) : 0;
            if (av != bv) {
                return av > bv;
            }
        }
        // Release version (no prerelease suffix) is newer than a prerelease/SNAPSHOT of the same numeric tuple.
        boolean aPre = a.contains("-");
        boolean bPre = b.contains("-");
        return !aPre && bPre;
    }

    private static int parseIntSafe(String part) {
        try {
            return Integer.parseInt(part);
        } catch (NumberFormatException ex) {
            return 0;
        }
    }

    public CompletableFuture<@Nullable String> checkAsync() {
        String apiUrl = "https://api.github.com/repos/" + repoSlug + "/releases/latest";
        return CompletableFuture.supplyAsync(() -> {
            try {
                HttpRequest request = HttpRequest.newBuilder(URI.create(apiUrl))
                        .timeout(Duration.ofSeconds(5))
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", repoSlug + "/" + currentVersion)
                        .GET()
                        .build();
                HttpResponse<String> response = httpClient().send(request, HttpResponse.BodyHandlers.ofString());
                if (response.statusCode() != 200) {
                    return null;
                }
                var tagValue = JsonParser.parseString(response.body()).getAsJsonObject().get("tag_name");
                if (tagValue != null && tagValue.isJsonPrimitive() && tagValue.getAsJsonPrimitive().isString()) {
                    String tag = tagValue.getAsString();
                    this.latestVersion = tag;
                    return tag;
                }
            } catch (Throwable ignored) {
                return null;
            }
            return null;
        }, ioExecutor);
    }

    private HttpClient httpClient() {
        HttpClient current = this.client;
        if (current != null) {
            return current;
        }
        synchronized (this) {
            if (closed) {
                throw new IllegalStateException("GitHubUpdateChecker is closed");
            }
            if (this.client == null) {
                this.client = HttpClient.newBuilder()
                        .connectTimeout(Duration.ofSeconds(4))
                        .executor(ioExecutor)
                        .build();
            }
            return this.client;
        }
    }

    @Override
    public void close() {
        HttpClient toClose;
        synchronized (this) {
            closed = true;
            toClose = this.client;
            this.client = null;
        }
        if (toClose != null) {
            toClose.close();
        }
    }

    private static String stripPrefix(String version) {
        String trimmed = version.trim();
        return (trimmed.startsWith("v") || trimmed.startsWith("V")) ? trimmed.substring(1) : trimmed;
    }
}
