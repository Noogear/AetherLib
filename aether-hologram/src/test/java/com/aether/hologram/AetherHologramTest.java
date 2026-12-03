package com.aether.hologram;

import net.kyori.adventure.text.Component;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

class AetherHologramTest {

    @Test
    void displayOptionsEncodeFlagsAndInterpolationCorrectly() {
        HologramDisplayOptions opts = HologramDisplayOptions.DEFAULT
                .withScale(0.85f)
                .withBackground(0x66000000)
                .withInterpolation(4, 2);

        assertEquals(0.85f, opts.scaleX());
        assertEquals(0.85f, opts.scaleY());
        assertEquals(0x66000000, opts.backgroundColor());
        assertEquals(4, opts.interpolationDuration());
        assertEquals(2, opts.teleportDuration());
        assertEquals((byte) 0x01, opts.textStyleFlags());
    }

    @Test
    void textHologramSkipsUnchangedStaticUpdatesAndTracksDynamicProvider() {
        TextHologram holo = new TextHologram(
                "test_text", 1001, "world", 10.5, 65.0, -20.5,
                HologramDisplayOptions.DEFAULT,
                Component.text("Hello")
        );
        assertFalse(holo.isPerViewerDynamic());
        assertFalse(holo.setText(Component.text("Hello"), null));
        assertTrue(holo.setText(Component.text("Updated"), null));
        assertEquals(Component.text("Updated"), holo.staticText());

        holo.setTextProvider(player -> Component.text("Hi"));
        assertTrue(holo.isPerViewerDynamic());
    }

    @Test
    void hologramManagerIndexesByChunkAndCleansUpOnUnregister() {
        HologramManager manager = new HologramManager();
        TextHologram h1 = new TextHologram(
                "h1", manager.allocateEntityId(), "world", 16.5, 70.0, 32.5,
                HologramDisplayOptions.DEFAULT, Component.text("A")
        );
        ItemHologram h2 = new ItemHologram(
                "h2", manager.allocateEntityId(), "world", 16.5, 69.0, 32.5,
                HologramDisplayOptions.DEFAULT, null, (byte) 0
        );
        manager.register(h1);
        manager.register(h2);
        assertEquals(2, manager.size());
        assertEquals(h1, manager.get("h1"));
        assertEquals(1, h1.chunkKey().chunkX());
        assertEquals(2, h1.chunkKey().chunkZ());

        CompositeHologram composite = new CompositeHologram(List.of(h1, h2));
        assertEquals(2, composite.parts().size());

        h1.addExplicitViewer(UUID.randomUUID());
        h1.renderMode(RenderMode.VIEWER_LIST);
        assertEquals(RenderMode.VIEWER_LIST, h1.renderMode());

        manager.unregister("h1");
        assertTrue(h1.isDestroyed());
        assertEquals(1, manager.size());

        manager.clear();
        assertEquals(0, manager.size());
        assertTrue(h2.isDestroyed());
    }

    public record HoloHolder(HologramDisplayOptions style) {
    }

    @Test
    void hologramCodecsDecodeRotationAndNonUniformScale(@org.junit.jupiter.api.io.TempDir java.nio.file.Path tempDir) throws Exception {
        java.nio.file.Path file = tempDir.resolve("holo.yml");
        java.nio.file.Files.writeString(file, """
                style:
                  billboard: FIXED
                  scale-x: 1.5
                  scale-y: 0.8
                  scale-z: 1.5
                  yaw: 90.0
                  pitch: -15.0
                  brightness: auto
                """);
        var cm = com.aether.config.core.ConfigManager.builder()
                .format(com.aether.config.yaml.YamlFormat.create())
                .codecs(r -> {
                    com.aether.config.paper.PaperCodecs.registerDefaults(r);
                    HologramCodecs.registerDefaults(r);
                })
                .build();
        HologramDisplayOptions opts = cm.load(HoloHolder.class, file).get().style();
        assertEquals((byte) 0, opts.billboard());
        assertEquals(1.5f, opts.scaleX(), 0.001f);
        assertEquals(0.8f, opts.scaleY(), 0.001f);
        assertEquals(90.0f, opts.yaw(), 0.001f);
        assertEquals(-15.0f, opts.pitch(), 0.001f);
        assertEquals(-1, opts.brightness());
    }
}
