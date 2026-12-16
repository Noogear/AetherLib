package com.aether.plugin;

import com.aether.runtime.studio.StudioDevBridgeRegistry;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

final class StudioDevBridgeTest {

    @Test
    void enforcesAuthCorsAndHandlesStatusAndReloadOverLoopback() throws Exception {
        var registry = new StudioDevBridgeRegistry();
        var lastScope = new AtomicReference<String>();
        registry.register(StudioDevBridgeRegistry.PluginEndpoint.builder("AetherQuests")
                .dialogIds(() -> List.of("quest_detail", "claim_confirm"))
                .menuIds(() -> List.of("quests_main"))
                .reloadHandler(scope -> {
                    lastScope.set(scope);
                    return StudioDevBridgeRegistry.ReloadOutcome.success("Reloaded " + scope);
                })
                .build());

        try (var bridge = new StudioDevBridge(null, registry, 0, "secret-token-123")) {
            assertTrue(bridge.start());
            assertTrue(bridge.isRunning());
            int port = bridge.boundPort();
            assertTrue(port > 0);

            HttpClient client = HttpClient.newHttpClient();
            String base = "http://127.0.0.1:" + port;

            // Missing token -> 401
            HttpResponse<String> unauth = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/status")).GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, unauth.statusCode());

            // Wrong token -> 401
            HttpResponse<String> badTok = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/status"))
                            .header("X-Aether-Token", "wrong")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(401, badTok.statusCode());

            // Valid token + localhost Origin -> 200 + echoed CORS
            HttpResponse<String> status = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/status"))
                            .header("Authorization", "Bearer secret-token-123")
                            .header("Origin", "http://localhost:4179")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, status.statusCode());
            assertEquals("http://localhost:4179", status.headers().firstValue("Access-Control-Allow-Origin").orElse(null));
            assertTrue(status.body().contains("\"AetherQuests\""));
            assertTrue(status.body().contains("\"quest_detail\""));
            assertTrue(status.body().contains("\"quests_main\""));

            // Evil Origin -> NOT echoed in Access-Control-Allow-Origin
            HttpResponse<String> evil = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/status"))
                            .header("X-Aether-Token", "secret-token-123")
                            .header("Origin", "https://evil.example")
                            .GET().build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, evil.statusCode());
            assertTrue(evil.headers().firstValue("Access-Control-Allow-Origin").isEmpty());

            // POST /api/reload invokes registered reloadHandler
            HttpResponse<String> reload = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/reload"))
                            .header("X-Aether-Token", "secret-token-123")
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"plugin\":\"AetherQuests\",\"scope\":\"ui\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(200, reload.statusCode());
            assertEquals("ui", lastScope.get());
            assertTrue(reload.body().contains("\"Reloaded ui\""));

            // POST /api/preview/dialog with missing player returns 400
            HttpResponse<String> badPreview = client.send(
                    HttpRequest.newBuilder(URI.create(base + "/api/preview/dialog"))
                            .header("X-Aether-Token", "secret-token-123")
                            .header("Content-Type", "application/json")
                            .POST(HttpRequest.BodyPublishers.ofString("{\"yaml\":\"title: Test\"}"))
                            .build(),
                    HttpResponse.BodyHandlers.ofString());
            assertEquals(400, badPreview.statusCode());
        }
    }
}
