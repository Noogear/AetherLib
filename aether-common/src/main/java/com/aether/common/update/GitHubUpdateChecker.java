package com.aether.common.update;

import org.jetbrains.annotations.Nullable;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Lightweight asynchronous GitHub Releases update checker parameterized by {@code owner/repo}.
 */
public final class GitHubUpdateChecker {

    private static final Pattern TAG_PATTERN = Pattern.compile("\"tag_name\"\\s*:\\s*\"([^\"]+)\"");
    private static volatile @Nullable HttpClient sharedClient;

    private final String repoSlug;
    private final String currentVersion;
    private final Executor ioExecutor;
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
        return !stripPrefix(latest).equalsIgnoreCase(stripPrefix(currentVersion));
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
                Matcher matcher = TAG_PATTERN.matcher(response.body());
                if (matcher.find()) {
                    String tag = matcher.group(1);
                    this.latestVersion = tag;
                    return tag;
                }
            } catch (Throwable ignored) {
                return null;
            }
            return null;
        }, ioExecutor);
    }

    private static HttpClient httpClient() {
        HttpClient client = sharedClient;
        if (client == null) {
            synchronized (GitHubUpdateChecker.class) {
                client = sharedClient;
                if (client == null) {
                    client = HttpClient.newBuilder()
                            .connectTimeout(Duration.ofSeconds(4))
                            .build();
                    sharedClient = client;
                }
            }
        }
        return client;
    }

    private static String stripPrefix(String version) {
        String trimmed = version.trim();
        return (trimmed.startsWith("v") || trimmed.startsWith("V")) ? trimmed.substring(1) : trimmed;
    }
}
