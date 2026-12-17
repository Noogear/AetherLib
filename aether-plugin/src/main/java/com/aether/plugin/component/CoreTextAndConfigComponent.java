package com.aether.plugin.component;

import com.aether.config.core.ConfigManager;
import com.aether.config.paper.MessageBundle;
import com.aether.config.yaml.YamlFormat;
import com.aether.dialog.canvas.CanvasModule;
import com.aether.hook.permission.UnifiedPermissionService;
import com.aether.hook.placeholder.AetherPlaceholders;
import com.aether.hook.skin.SkinService;
import com.aether.item.CustomContentReloadBridge;
import com.aether.kernel.ComponentContext;
import com.aether.kernel.ComponentLifecycle;
import com.aether.plugin.AetherLibPlugin;
import com.aether.registry.StudioManifestHub;
import com.aether.runtime.PlayerIdentityCache;
import com.aether.runtime.diagnostics.DiagnosticsRegistry;
import com.aether.text.AetherText;

/**
 * Bootstraps shared configuration, localization, identity cache, text/placeholder/skin/permission
 * services, canvas glyph module, and {@link StudioManifestHub}.
 */
public final class CoreTextAndConfigComponent implements ComponentLifecycle.Loadable, ComponentLifecycle.Disposable {

    private final AetherLibPlugin plugin;

    public CoreTextAndConfigComponent(AetherLibPlugin plugin) {
        this.plugin = plugin;
    }

    @Override
    public void load(ComponentContext ctx) {
        plugin.saveDefaultConfig();
        ConfigManager configManager = ConfigManager.builder().format(YamlFormat.create()).build();
        MessageBundle messages = MessageBundle.loadDefault(
                configManager,
                plugin.getDataPath(),
                plugin::getResource,
                plugin.getConfig().getString("locale", "zh_CN"),
                "lang/zh_CN.yml",
                "lang/en_US.yml"
        );
        ctx.register(ConfigManager.class, configManager);
        ctx.register(MessageBundle.class, messages);
        ctx.register(DiagnosticsRegistry.class, DiagnosticsRegistry.sharedOrLocal(plugin));
        ctx.register(PlayerIdentityCache.class, PlayerIdentityCache.sharedOrLocal(plugin));

        AetherText.setPlugin(plugin);
        ctx.register(AetherPlaceholders.class, AetherPlaceholders.runtime(plugin));
        ctx.register(UnifiedPermissionService.class, UnifiedPermissionService.shared(plugin));
        ctx.register(CanvasModule.class, CanvasModule.shared(plugin));
        CustomContentReloadBridge.attach(plugin);
        ctx.register(SkinService.class, SkinService.sharedOrLocal(plugin));

        StudioManifestHub manifestHub = StudioManifestHub.sharedOrLocal(plugin);
        ctx.register(StudioManifestHub.class, manifestHub);
        CanvasModule canvas = ctx.get(CanvasModule.class);
        ctx.track(manifestHub.registerContributor("aetherlib-canvas",
                builder -> builder.addUniqueStrings("canvasGlyphs", canvas.registeredGlyphIds())));
    }

    @Override
    public void disable() {
        AetherText.setPlugin(null);
        AetherText.setExternalPlaceholderBackend(null);
        if (plugin.getServer() != null && plugin.getServer().getServicesManager() != null) {
            plugin.getServer().getServicesManager().unregisterAll(plugin);
        }
    }
}
