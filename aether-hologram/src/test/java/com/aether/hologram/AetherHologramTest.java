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
}
