package com.aether.runtime.studio;

import com.aether.runtime.hub.AetherServiceHub;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.util.Collection;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Shared SPI registry allowing Aether plugins to expose live reload and in-game YAML draft
 * preview hooks to {@code AetherLib}'s optional localhost-only {@code StudioDevBridge}.
 */
public final class StudioDevBridgeRegistry implements AutoCloseable {

    public record ReloadOutcome(boolean ok, String message) {
        public static ReloadOutcome success(String message) {
            return new ReloadOutcome(true, message == null ? "OK" : message);
        }

        public static ReloadOutcome failure(String message) {
            return new ReloadOutcome(false, message == null ? "Reload failed" : message);
        }
    }

    @FunctionalInterface
    public interface DialogPreviewHandler {
        void preview(Player player, String dialogId, String yamlContent, Map<String, Object> variables) throws Exception;
    }

    @FunctionalInterface
    public interface MenuPreviewHandler {
        void preview(Player player, String menuId, String yamlContent) throws Exception;
    }

    public record PluginEndpoint(
            String pluginName,
            @Nullable Function<String, ReloadOutcome> reloadHandler,
            @Nullable DialogPreviewHandler dialogPreviewer,
            @Nullable MenuPreviewHandler menuPreviewer,
            @Nullable Supplier<Collection<String>> dialogIds,
            @Nullable Supplier<Collection<String>> menuIds
    ) {
        public PluginEndpoint {
            pluginName = Objects.requireNonNull(pluginName, "pluginName").trim();
            if (pluginName.isEmpty()) {
                throw new IllegalArgumentException("pluginName cannot be blank");
            }
        }

        public static Builder builder(String pluginName) {
            return new Builder(pluginName);
        }

        public List<String> snapshotDialogIds() {
            if (dialogIds == null) return List.of();
            Collection<String> raw = dialogIds.get();
            return raw == null ? List.of() : raw.stream().filter(Objects::nonNull).sorted().toList();
        }

        public List<String> snapshotMenuIds() {
            if (menuIds == null) return List.of();
            Collection<String> raw = menuIds.get();
            return raw == null ? List.of() : raw.stream().filter(Objects::nonNull).sorted().toList();
        }

        public static final class Builder {
            private final String pluginName;
            private @Nullable Function<String, ReloadOutcome> reloadHandler;
            private @Nullable DialogPreviewHandler dialogPreviewer;
            private @Nullable MenuPreviewHandler menuPreviewer;
            private @Nullable Supplier<Collection<String>> dialogIds;
            private @Nullable Supplier<Collection<String>> menuIds;

            private Builder(String pluginName) {
                this.pluginName = pluginName;
            }

            public Builder reloadHandler(@Nullable Function<String, ReloadOutcome> handler) {
                this.reloadHandler = handler;
                return this;
            }

            public Builder dialogPreviewer(@Nullable DialogPreviewHandler previewer) {
                this.dialogPreviewer = previewer;
                return this;
            }

            public Builder menuPreviewer(@Nullable MenuPreviewHandler previewer) {
                this.menuPreviewer = previewer;
                return this;
            }

            public Builder dialogIds(@Nullable Supplier<Collection<String>> supplier) {
                this.dialogIds = supplier;
                return this;
            }

            public Builder menuIds(@Nullable Supplier<Collection<String>> supplier) {
                this.menuIds = supplier;
                return this;
            }

            public PluginEndpoint build() {
                return new PluginEndpoint(pluginName, reloadHandler, dialogPreviewer, menuPreviewer, dialogIds, menuIds);
            }
        }
    }

    private final ConcurrentHashMap<String, PluginEndpoint> endpoints = new ConcurrentHashMap<>();

    public static StudioDevBridgeRegistry sharedOrLocal(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(StudioDevBridgeRegistry.class, _ -> new StudioDevBridgeRegistry());
    }

    public AutoCloseable register(PluginEndpoint endpoint) {
        Objects.requireNonNull(endpoint, "endpoint");
        String key = normalize(endpoint.pluginName());
        endpoints.put(key, endpoint);
        return () -> endpoints.remove(key, endpoint);
    }

    public AutoCloseable register(Plugin owner, PluginEndpoint endpoint) {
        AutoCloseable handle = register(endpoint);
        return AetherServiceHub.forPlugin(owner).track(owner, handle);
    }

    public @Nullable PluginEndpoint find(@Nullable String pluginName) {
        if (pluginName == null || pluginName.isBlank()) return null;
        return endpoints.get(normalize(pluginName));
    }

    public List<PluginEndpoint> endpoints() {
        return endpoints.values().stream()
                .sorted((a, b) -> a.pluginName().compareToIgnoreCase(b.pluginName()))
                .toList();
    }

    public List<String> pluginNames() {
        return endpoints().stream().map(PluginEndpoint::pluginName).toList();
    }

    private static String normalize(String name) {
        return name.trim().toLowerCase(Locale.ROOT);
    }

    @Override
    public void close() {
        endpoints.clear();
    }
}
