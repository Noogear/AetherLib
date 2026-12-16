package com.aether.plugin;

import com.aether.dialog.DialogRegistry;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSession;
import com.aether.runtime.studio.StudioDevBridgeRegistry;
import com.aether.trigger.meta.StudioManifestJson;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.sun.net.httpserver.Headers;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import org.bukkit.Bukkit;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Optional localhost-only ({@code 127.0.0.1}) HTTP bridge for AetherStudio live hot-reload
 * and in-game Dialog / Chest Menu YAML draft preview.
 * <p>
 * Disabled by default. Protected by a secret bearer token and strict localhost CORS.
 */
public final class StudioDevBridge implements AutoCloseable {
    public static final int DEFAULT_PORT = 17890;
    private static final int MAX_BODY_BYTES = 512 * 1024;
    private static final long DISPATCH_TIMEOUT_SECONDS = 10L;
    private static final Pattern ALLOWED_ORIGIN = Pattern.compile("^https?://(localhost|127\\.0\\.0\\.1)(:\\d+)?$", Pattern.CASE_INSENSITIVE);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final @Nullable AetherLibPlugin plugin;
    private final StudioDevBridgeRegistry registry;
    private volatile int configuredPort;
    private volatile String token;
    private volatile @Nullable HttpServer server;
    private volatile @Nullable ExecutorService executor;

    public StudioDevBridge(
            @Nullable AetherLibPlugin plugin,
            StudioDevBridgeRegistry registry,
            int port,
            @Nullable String initialToken
    ) {
        this.plugin = plugin;
        this.registry = Objects.requireNonNull(registry, "registry");
        this.configuredPort = port >= 0 && port <= 65535 ? port : DEFAULT_PORT;
        this.token = (initialToken == null || initialToken.isBlank()) ? generateToken() : initialToken.trim();
    }

    public static String generateToken() {
        byte[] bytes = new byte[16];
        RANDOM.nextBytes(bytes);
        return HexFormat.of().formatHex(bytes);
    }

    public synchronized boolean start() throws IOException {
        if (server != null) {
            return false;
        }
        InetSocketAddress addr = new InetSocketAddress(InetAddress.getLoopbackAddress(), configuredPort);
        HttpServer http = HttpServer.create(addr, 16);
        ExecutorService exec = Executors.newVirtualThreadPerTaskExecutor();
        http.setExecutor(exec);
        http.createContext("/api/status", this::handleStatus);
        http.createContext("/api/reload", this::handleReload);
        http.createContext("/api/preview/dialog", this::handlePreviewDialog);
        http.createContext("/api/preview/menu", this::handlePreviewMenu);
        http.start();
        this.server = http;
        this.executor = exec;
        return true;
    }

    public synchronized void stop() {
        HttpServer http = this.server;
        this.server = null;
        if (http != null) {
            http.stop(0);
        }
        ExecutorService exec = this.executor;
        this.executor = null;
        if (exec != null) {
            exec.shutdownNow();
        }
    }

    public boolean isRunning() {
        return server != null;
    }

    public int configuredPort() {
        return configuredPort;
    }

    public int boundPort() {
        HttpServer http = server;
        return http != null ? http.getAddress().getPort() : configuredPort;
    }

    public String token() {
        return token;
    }

    public synchronized String rotateToken() {
        this.token = generateToken();
        return this.token;
    }

    private void handleStatus(HttpExchange exchange) throws IOException {
        if (handleCorsAndAuth(exchange, "GET")) return;
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", true);
        body.put("port", boundPort());
        body.put("version", plugin != null && plugin.getPluginMeta() != null ? plugin.getPluginMeta().getVersion() : "dev");

        List<Map<String, Object>> players = new ArrayList<>();
        if (Bukkit.getServer() != null) {
            for (Player online : Bukkit.getOnlinePlayers()) {
                Map<String, Object> p = new LinkedHashMap<>();
                p.put("name", online.getName());
                p.put("uuid", online.getUniqueId().toString());
                players.add(p);
            }
        }
        body.put("players", players);

        Map<String, Object> endpointsMap = new LinkedHashMap<>();
        for (var ep : registry.endpoints()) {
            Map<String, Object> info = new LinkedHashMap<>();
            info.put("canReload", ep.reloadHandler() != null);
            info.put("canPreviewDialog", ep.dialogPreviewer() != null);
            info.put("canPreviewMenu", ep.menuPreviewer() != null);
            info.put("dialogs", ep.snapshotDialogIds());
            info.put("menus", ep.snapshotMenuIds());
            endpointsMap.put(ep.pluginName(), info);
        }
        body.put("plugins", registry.pluginNames());
        body.put("endpoints", endpointsMap);
        sendJson(exchange, 200, body);
    }

    private void handleReload(HttpExchange exchange) throws IOException {
        if (handleCorsAndAuth(exchange, "POST")) return;
        JsonObject req = readJsonBody(exchange);
        if (req == null) return;

        String targetPlugin = getString(req, "plugin");
        String scope = getString(req, "scope");
        if (scope == null || scope.isBlank()) scope = "all";

        List<StudioDevBridgeRegistry.PluginEndpoint> targets = new ArrayList<>();
        if (targetPlugin != null && !targetPlugin.isBlank()) {
            var ep = registry.find(targetPlugin);
            if (ep == null) {
                sendError(exchange, 404, "Plugin not registered with StudioDevBridge: " + targetPlugin);
                return;
            }
            if (ep.reloadHandler() == null) {
                sendError(exchange, 400, "Plugin does not expose a reload handler: " + ep.pluginName());
                return;
            }
            targets.add(ep);
        } else {
            for (var ep : registry.endpoints()) {
                if (ep.reloadHandler() != null) {
                    targets.add(ep);
                }
            }
        }

        if (targets.isEmpty()) {
            sendError(exchange, 404, "No plugins with reload handlers are registered.");
            return;
        }

        final String finalScope = scope;
        try {
            List<Map<String, Object>> results = runOnServer(() -> {
                List<Map<String, Object>> list = new ArrayList<>();
                for (var ep : targets) {
                    Map<String, Object> item = new LinkedHashMap<>();
                    item.put("plugin", ep.pluginName());
                    try {
                        var outcome = ep.reloadHandler().apply(finalScope);
                        item.put("ok", outcome != null && outcome.ok());
                        item.put("message", outcome != null ? outcome.message() : "OK");
                    } catch (Throwable ex) {
                        item.put("ok", false);
                        item.put("message", ex.getMessage() != null ? ex.getMessage() : ex.getClass().getSimpleName());
                    }
                    list.add(item);
                }
                return list;
            });
            boolean allOk = results.stream().allMatch(r -> Boolean.TRUE.equals(r.get("ok")));
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ok", allOk);
            resp.put("results", results);
            sendJson(exchange, allOk ? 200 : 500, resp);
        } catch (Throwable ex) {
            sendError(exchange, 500, rootMessage(ex));
        }
    }

    private void handlePreviewDialog(HttpExchange exchange) throws IOException {
        if (handleCorsAndAuth(exchange, "POST")) return;
        JsonObject req = readJsonBody(exchange);
        if (req == null) return;

        String playerRef = getString(req, "player");
        String dialogId = getString(req, "id");
        String yaml = getString(req, "yaml");
        String pluginName = getString(req, "plugin");

        if (playerRef == null || playerRef.isBlank()) {
            sendError(exchange, 400, "Missing required field: player");
            return;
        }
        if (yaml == null || yaml.isBlank()) {
            sendError(exchange, 400, "Missing required field: yaml");
            return;
        }

        Player player = findOnlinePlayer(playerRef);
        if (player == null) {
            sendError(exchange, 404, "Player is not online: " + playerRef);
            return;
        }

        Map<String, Object> variables = new LinkedHashMap<>();
        if (req.has("variables") && req.get("variables").isJsonObject()) {
            for (var entry : req.getAsJsonObject("variables").entrySet()) {
                JsonElement v = entry.getValue();
                if (v.isJsonPrimitive()) {
                    var prim = v.getAsJsonPrimitive();
                    if (prim.isBoolean()) variables.put(entry.getKey(), prim.getAsBoolean());
                    else if (prim.isNumber()) variables.put(entry.getKey(), prim.getAsNumber());
                    else variables.put(entry.getKey(), prim.getAsString());
                }
            }
        }

        var endpoint = resolveEndpoint(pluginName, true);
        String safeId = (dialogId == null || dialogId.isBlank()) ? "studio_preview" : dialogId.trim();

        try {
            runOnPlayer(player, () -> {
                if (endpoint != null && endpoint.dialogPreviewer() != null) {
                    endpoint.dialogPreviewer().preview(player, safeId, yaml, variables);
                } else {
                    var fallback = new DialogRegistry(null);
                    var dialog = fallback.previewYaml(safeId, yaml, player, player.locale(), variables);
                    player.showDialog(dialog);
                }
            });
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ok", true);
            resp.put("player", player.getName());
            resp.put("id", safeId);
            resp.put("plugin", endpoint != null ? endpoint.pluginName() : "AetherLib");
            sendJson(exchange, 200, resp);
        } catch (Throwable ex) {
            sendError(exchange, 400, rootMessage(ex));
        }
    }

    private void handlePreviewMenu(HttpExchange exchange) throws IOException {
        if (handleCorsAndAuth(exchange, "POST")) return;
        JsonObject req = readJsonBody(exchange);
        if (req == null) return;

        String playerRef = getString(req, "player");
        String menuId = getString(req, "id");
        String yaml = getString(req, "yaml");
        String pluginName = getString(req, "plugin");

        if (playerRef == null || playerRef.isBlank()) {
            sendError(exchange, 400, "Missing required field: player");
            return;
        }
        if (yaml == null || yaml.isBlank()) {
            sendError(exchange, 400, "Missing required field: yaml");
            return;
        }

        Player player = findOnlinePlayer(playerRef);
        if (player == null) {
            sendError(exchange, 404, "Player is not online: " + playerRef);
            return;
        }

        var endpoint = resolveEndpoint(pluginName, false);
        String safeId = (menuId == null || menuId.isBlank()) ? "studio_preview" : menuId.trim();

        try {
            runOnPlayer(player, () -> {
                if (endpoint != null && endpoint.menuPreviewer() != null) {
                    endpoint.menuPreviewer().preview(player, safeId, yaml);
                } else {
                    var fallback = new MenuRegistry();
                    fallback.compileDraftYaml(safeId, yaml).open(player, MenuSession.EMPTY);
                }
            });
            Map<String, Object> resp = new LinkedHashMap<>();
            resp.put("ok", true);
            resp.put("player", player.getName());
            resp.put("id", safeId);
            resp.put("plugin", endpoint != null ? endpoint.pluginName() : "AetherLib");
            sendJson(exchange, 200, resp);
        } catch (Throwable ex) {
            sendError(exchange, 400, rootMessage(ex));
        }
    }

    private @Nullable StudioDevBridgeRegistry.PluginEndpoint resolveEndpoint(@Nullable String pluginName, boolean dialog) {
        if (pluginName != null && !pluginName.isBlank()) {
            return registry.find(pluginName);
        }
        for (var ep : registry.endpoints()) {
            if (dialog ? ep.dialogPreviewer() != null : ep.menuPreviewer() != null) {
                return ep;
            }
        }
        return null;
    }

    private @Nullable Player findOnlinePlayer(String ref) {
        if (Bukkit.getServer() == null) return null;
        try {
            UUID uuid = UUID.fromString(ref.trim());
            Player byUuid = Bukkit.getPlayer(uuid);
            if (byUuid != null && byUuid.isOnline()) return byUuid;
        } catch (IllegalArgumentException ignored) {
        }
        String trimmed = ref.trim();
        Player exact = Bukkit.getPlayerExact(trimmed);
        if (exact != null && exact.isOnline()) return exact;
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (p.getName().equalsIgnoreCase(trimmed)) return p;
        }
        return null;
    }

    @FunctionalInterface
    private interface ThrowingSupplier<T> {
        T get() throws Exception;
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }

    private <T> T runOnServer(ThrowingSupplier<T> action) throws Exception {
        if (plugin == null || Bukkit.getServer() == null) {
            return action.get();
        }
        CompletableFuture<T> future = new CompletableFuture<>();
        plugin.getServer().getGlobalRegionScheduler().execute(plugin, () -> {
            try {
                future.complete(action.get());
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        });
        return future.get(DISPATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    private void runOnPlayer(Player player, ThrowingRunnable action) throws Exception {
        if (plugin == null || Bukkit.getServer() == null) {
            action.run();
            return;
        }
        CompletableFuture<Void> future = new CompletableFuture<>();
        var task = player.getScheduler().run(plugin, _ -> {
            try {
                action.run();
                future.complete(null);
            } catch (Throwable t) {
                future.completeExceptionally(t);
            }
        }, () -> future.completeExceptionally(new IllegalStateException("Player disconnected before preview opened")));
        if (task == null) {
            throw new IllegalStateException("Player scheduler rejected preview task");
        }
        future.get(DISPATCH_TIMEOUT_SECONDS, TimeUnit.SECONDS);
    }

    /**
     * Applies strict localhost CORS headers, handles OPTIONS preflight, enforces method & token auth.
     *
     * @return {@code true} if the response has already been sent and the caller should return.
     */
    private boolean handleCorsAndAuth(HttpExchange exchange, String expectedMethod) throws IOException {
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
        if (!isAuthorized(exchange.getRequestHeaders())) {
            sendError(exchange, 401, "Unauthorized: invalid or missing bearer token");
            return true;
        }
        return false;
    }

    private void applyCorsHeaders(HttpExchange exchange) {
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

    private boolean isAuthorized(Headers headers) {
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
        byte[] expectedBytes = token.getBytes(StandardCharsets.UTF_8);
        byte[] actualBytes = supplied.trim().getBytes(StandardCharsets.UTF_8);
        return MessageDigest.isEqual(expectedBytes, actualBytes);
    }

    private @Nullable JsonObject readJsonBody(HttpExchange exchange) throws IOException {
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

    private static @Nullable String getString(JsonObject obj, String key) {
        JsonElement el = obj.get(key);
        return (el != null && el.isJsonPrimitive()) ? el.getAsString() : null;
    }

    private void sendError(HttpExchange exchange, int status, String message) throws IOException {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("ok", false);
        body.put("error", message == null ? "Unknown error" : message);
        sendJson(exchange, status, body);
    }

    private void sendJson(HttpExchange exchange, int status, Map<String, Object> payload) throws IOException {
        byte[] bytes = StudioManifestJson.toJson(payload).getBytes(StandardCharsets.UTF_8);
        exchange.getResponseHeaders().set("Content-Type", "application/json; charset=utf-8");
        exchange.sendResponseHeaders(status, bytes.length);
        try (OutputStream os = exchange.getResponseBody()) {
            os.write(bytes);
        } finally {
            exchange.close();
        }
    }

    private static String rootMessage(Throwable ex) {
        Throwable cur = ex;
        while (cur.getCause() != null && cur.getCause() != cur) {
            cur = cur.getCause();
        }
        return cur.getMessage() != null && !cur.getMessage().isBlank()
                ? cur.getMessage()
                : cur.getClass().getSimpleName();
    }

    @Override
    public void close() {
        stop();
    }
}
