package com.aether.dialog.canvas;

import com.aether.config.view.ConfigSection;
import com.aether.dialog.DeclarativeDialogHost;
import com.aether.dialog.GlyphBridge;
import java.io.IOException;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import net.kyori.adventure.key.Key;
import org.bukkit.plugin.Plugin;

public final class CanvasModule implements AutoCloseable {
    private final PackSyncTarget target;
    private final PackSyncTarget.Mode mode;
    private final String namespace;
    private final int hitOffsets;
    private final Key ttfFont;
    private final float ttfSize;
    private final float ttfOversample;
    private final AutoCloseable contributor;

    public CanvasModule(Plugin owner, DeclarativeDialogHost host, ConfigSection config) {
        this(owner, host, config, new CanvasGlyphBridge(config.getString("pack.namespace", "aether_dialog")));
    }

    public CanvasModule(Plugin owner, DeclarativeDialogHost host, ConfigSection config, GlyphBridge glyphs) {
        mode = PackSyncTarget.Mode.valueOf(config.getString("pack.mode", "provided-zip")
                .replace('-', '_').toUpperCase(Locale.ROOT));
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
        contributor = host.registry().registerBodyContributor("canvas",
                new CanvasBodyContributor(glyphs, spaceFont, mode == PackSyncTarget.Mode.GRID_SNAP_ONLY, namespace));
    }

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
            contributor.close();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
