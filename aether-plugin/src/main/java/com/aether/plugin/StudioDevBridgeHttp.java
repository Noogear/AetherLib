package com.aether.plugin;

import com.aether.registry.StudioManifestHub;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;

/**
 * HTTP transport helpers (strict localhost CORS, constant-time bearer auth, bounded JSON body
 * parsing, and JSON responses) extracted from {@link StudioDevBridge}.
 */
final class StudioDevBridgeHttp {

    private static final int MAX_BODY_BYTES = 512 * 1024;
    private static final Pattern ALLOWED_ORIGIN = Pattern.compile(
            "^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?$", Pattern.CASE_INSENSITIVE);

    private StudioDevBridgeHttp() {}

    static boolean handleCorsAndAuth(HttpExchange exchange, String expectedMethod, String expectedToken) throws IOException {
        applyCorsHeaders(exchange);
        String method = exchange.getRequestMethod();
        if ("OPTIONS".equalsIgnoreCase(method)) {
            exchange.sendResponseHeaders(204, -1);
            exchange.close();
            return true;
        }
        if (!expectedMethod.equalsIgnoreCase(method)) {
            sendError(exchange, 405, "Method not allowed; expected " + expectedMethod);
            return true;
        }
        if (!isAuthorized(exchange.getRequestHeaders(), expectedToken)) {
            sendError(exchange, 401, "Unauthorized: invalid or missing bearer token");
            return true;
        }
        return false;
    }

    private static void applyCorsHeaders(HttpExchange exchange) {
        Headers resp = exchange.getResponseHeaders();
        String origin = exchange.getRequestHeaders().getFirst("Origin");
        if (origin != null && ALLOWED_ORIGIN.matcher(origin.trim()).matches()) {
            resp.set("Access-Control-Allow-Origin", origin.trim());
            resp.set("Vary", "Origin");
        }
        resp.set("Access-Control-Allow-Methods", "GET, POST, OPTIONS");
        resp.set("Access-Control-Allow-Headers", "Content-Type, Authorization, X-Aether-Token");
        resp.set("Access-Control-Allow-Private-Network", "true");
    }

    private static boolean isAuthorized(Headers headers, String expectedToken) {
        String supplied = headers.getFirst("X-Aether-Token");
        if (supplied == null || supplied.isBlank()) {
            String auth = headers.getFirst("Authorization");
            if (auth != null && auth.regionMatches(true, 0, "Bearer ", 0, 7)) {
                supplied = auth.substring(7);
            }
        }
        if (supplied == null || supplied.isBlank()) {
            return false;
        }
        byte[] expectedBytes = expectedToken.getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = supplied.trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, actualBytes);
    }

    static @Nullable JsonObject readJsonBody(HttpExchange exchange) throws IOException {
        try (InputStream in = exchange.getRequestBody()) {
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int total = 0;
            int n;
            while ((n = in.read(buf)) != -1) {
                total += n;
                if (total > MAX_BODY_BYTES) {
                    sendError(exchange, 413, "Request body exceeds 512 KB limit");
                    return null;
                }
                out.write(buf, 0, n);
            }
            String text = out.toString(StandardCharsets.UTF_8).trim();
            if (text.isEmpty()) {
                return new JsonObject();
            }
            JsonElement parsed = JsonParser.parseString(text);
            if (!parsed.isJsonObject()) {
                sendError(exchange, 400, "Expected JSON object body");
                return null;
            }
            return parsed.getAsJsonObject();
        } catch (RuntimeException ex) {
            sendError(exchange, 400, "Malformed JSON body: " + ex.getMessage());
            return null;
        }
    }

    static @Nullable String getString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    static void sendError(HttpExchange exchange, int status, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", message == null ? "Unknown error" : message);
        sendJson(exchange, status, body);
    }

    static void sendJson(HttpExchange exchange, int status, Map<String, Object> payload) throws IOException {
        byte[] bytes = StudioManifestHub.toJson(payload).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        } finally {
            exchange.close();
        }
    }

    static String rootMessage(Throwable ex) {
        Throwable cur = ex;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() != null && !cur.getMessage().isBlank()
                ? cur.getMessage()
                : cur.getClass().getSimpleName();
    }
}
