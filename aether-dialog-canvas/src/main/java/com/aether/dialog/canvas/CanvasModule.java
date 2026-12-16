package com.aether.dialog.canvas;

import com.aether.config.view.ConfigSection;
import com.aether.dialog.DeclarativeDialogHost;
import com.aether.dialog.DialogRegistry;
import com.aether.dialog.GlyphBridge;
import com.aether.runtime.hub.AetherServiceHub;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.key.Key;
import org.bukkit.Bukkit;
import org.bukkit.plugin.Plugin;
import org.bukkit.plugin.java.JavaPlugin;

public final class CanvasModule implements AutoCloseable {
    private final PackSyncTarget target;
    private final PackSyncTarget.Mode mode;
    private final String namespace;
    private final int hitOffsets;
    private final Key ttfFont;
    private final float ttfSize;
    private final float ttfOversample;
    private final GlyphBridge glyphs;
    private final AutoCloseable contributor;
    private final AutoCloseable schemas;

    public static CanvasModule shared(Plugin owner) {
        return AetherServiceHub.forPlugin(owner).engine(CanvasModule.class, CanvasModule::createShared);
    }

    private static CanvasModule createShared(Plugin host) {
        String rawMode = "auto";
        String ns = "aether_dialog";
        int offsets = 1024;
        String ttf = null;
        float size = 11.0f;
        float oversample = 2.0f;
        String exportDir = null;
        String spaceFontSpec = null;
        String fontDir = null;
        if (host instanceof JavaPlugin jp) {
            var cfg = jp.getConfig();
            rawMode = cfg.getString("dialog-canvas.pack.mode", rawMode);
            ns = cfg.getString("dialog-canvas.pack.namespace", ns);
            offsets = cfg.getInt("dialog-canvas.pack.hit-offsets", offsets);
            ttf = cfg.getString("dialog-canvas.pack.ttf-font", null);
            size = (float) cfg.getDouble("dialog-canvas.pack.ttf-size", size);
            oversample = (float) cfg.getDouble("dialog-canvas.pack.ttf-oversample", oversample);
            exportDir = cfg.getString("dialog-canvas.pack.export-dir", null);
            spaceFontSpec = cfg.getString("dialog-canvas.pack.space-font", null);
            fontDir = cfg.getString("dialog-canvas.pack.font-dir", null);
        }
        PackSyncTarget.Mode resolvedMode = resolveMode(rawMode);
        Path export = (exportDir == null || exportDir.isBlank())
                ? null : host.getDataFolder().toPath().resolve(exportDir).normalize();
        PackSyncTarget syncTarget;
        try {
            syncTarget = PackSyncTarget.discover(resolvedMode, host, export, ns);
        } catch (IllegalStateException unavailable) {
            resolvedMode = PackSyncTarget.Mode.GRID_SNAP_ONLY;
            syncTarget = PackSyncTarget.discover(resolvedMode, host, null, ns);
        }
        var glyphBridge = new CanvasGlyphBridge(ns);
        Path packFontsPath = (fontDir != null && !fontDir.isBlank())
                ? host.getDataFolder().toPath().resolve(fontDir).normalize()
                : host.getDataFolder().toPath().resolve("resourcepack");
        if (java.nio.file.Files.exists(packFontsPath)) {
            try {
                glyphBridge.loadResourcePackFonts(packFontsPath);
            } catch (IOException ex) {
                host.getSLF4JLogger().warn("Failed to scan resource pack fonts from {}", packFontsPath, ex);
            }
        }
        Key spaceFont = (spaceFontSpec == null || spaceFontSpec.isBlank())
                ? SpaceFont.font(ns) : Key.key(spaceFontSpec);
        Key ttfKey = (ttf == null || ttf.isBlank()) ? null : Key.key(ttf);
        var module = new CanvasModule(syncTarget, resolvedMode, ns, Math.clamp(offsets, 1, 1024),
                ttfKey, size, oversample, glyphBridge,
                DialogRegistry.registerGlobalBodyContributor("canvas",
                        new CanvasBodyContributor(glyphBridge, spaceFont, resolvedMode == PackSyncTarget.Mode.GRID_SNAP_ONLY, ns)),
                CanvasBodyContributor.registerGlobalSchemas());
        if (resolvedMode != PackSyncTarget.Mode.GRID_SNAP_ONLY) {
            try {
                module.sync(Map.of());
            } catch (IOException ex) {
                host.getSLF4JLogger().warn("Failed to sync shared dialog canvas pack assets", ex);
            }
        }
        return module;
    }

    private static PackSyncTarget.Mode resolveMode(String rawMode) {
        if (rawMode == null || rawMode.isBlank() || "auto".equalsIgnoreCase(rawMode.trim())) {
            boolean ceEnabled = Bukkit.getServer() != null
                    && Bukkit.getPluginManager().isPluginEnabled("CraftEngine");
            return ceEnabled ? PackSyncTarget.Mode.CRAFT_ENGINE : PackSyncTarget.Mode.GRID_SNAP_ONLY;
        }
        return PackSyncTarget.Mode.valueOf(rawMode.trim().replace('-', '_').toUpperCase(Locale.ROOT));
    }

    private CanvasModule(PackSyncTarget target, PackSyncTarget.Mode mode, String namespace, int hitOffsets,
                         Key ttfFont, float ttfSize, float ttfOversample, GlyphBridge glyphs,
                         AutoCloseable contributor, AutoCloseable schemas) {
        this.target = target;
        this.mode = mode;
        this.namespace = namespace;
        this.hitOffsets = hitOffsets;
        this.ttfFont = ttfFont;
        this.ttfSize = ttfSize;
        this.ttfOversample = ttfOversample;
        this.glyphs = glyphs;
        this.contributor = contributor;
        this.schemas = schemas;
    }

    public CanvasModule(Plugin owner, DeclarativeDialogHost host, ConfigSection config) {
        this(owner, host, config, new CanvasGlyphBridge(config.getString("pack.namespace", "aether_dialog")));
    }

    public CanvasModule(Plugin owner, DeclarativeDialogHost host, ConfigSection config, GlyphBridge glyphs) {
        mode = resolveMode(config.getString("pack.mode", "provided-zip"));
        namespace = config.getString("pack.namespace", "aether_dialog");
        hitOffsets = Math.clamp(Integer.parseInt(config.getString("pack.hit-offsets", "1024")), 1, 1024);
        String ttf = config.getString("pack.ttf-font", null);
        ttfFont = (ttf == null || ttf.isBlank()) ? null : Key.key(ttf);
        ttfSize = Float.parseFloat(config.getString("pack.ttf-size", "11.0"));
        ttfOversample = Float.parseFloat(config.getString("pack.ttf-oversample", "2.0"));
        String configured = config.getString("pack.export-dir", null);
        Path export = configured == null ? null : owner.getDataFolder().toPath().resolve(configured).normalize();
        target = PackSyncTarget.discover(mode, owner, export, namespace);
        Key spaceFont = Key.key(config.getString("pack.space-font", SpaceFont.font(namespace).asString()));
        this.glyphs = glyphs;
        contributor = host.registry().registerBodyContributor("canvas",
                new CanvasBodyContributor(glyphs, spaceFont, mode == PackSyncTarget.Mode.GRID_SNAP_ONLY, namespace));
        schemas = () -> {};
    }

    public GlyphBridge glyphs() { return glyphs; }
    public java.util.Set<String> registeredGlyphIds() {
        return glyphs instanceof CanvasGlyphBridge bridge ? bridge.registeredGlyphIds() : java.util.Set.of();
    }
    public PackSyncTarget.Mode mode() { return mode; }
    public String namespace() { return namespace; }

    public PackSyncTarget.Result sync(Map<String, byte[]> assets) throws IOException {
        if (mode == PackSyncTarget.Mode.GRID_SNAP_ONLY) return target.sync(Map.of());
        var files = new LinkedHashMap<>(assets);
        files.putIfAbsent(SpaceFont.assetPath(namespace), SpaceFont.asset());
        ShiftFonts.registerTextShiftFonts(files, namespace, ttfFont, ttfSize, ttfOversample);
        ShiftFonts.registerHitBlock(files, namespace, hitOffsets);
        return target.sync(files);
    }

    @Override public void close() {
        try {
            schemas.close();
        } catch (Exception ignored) {
        }
        try {
            contributor.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
