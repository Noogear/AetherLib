package com.aether.world.backend;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PaperReflectiveBridgeTest {

    interface FakeReadOnlyPalette {}

    static final class FakeMutablePalette implements FakeReadOnlyPalette {}

    static final class PaperPatchedSection {
        final FakeMutablePalette states;
        final FakeMutablePalette biomes;

        public PaperPatchedSection(FakeMutablePalette states, FakeMutablePalette biomes) {
            this.states = states;
            this.biomes = biomes;
        }

        public FakeReadOnlyPalette getBiomes() {
            return biomes;
        }
    }

    static final class VanillaReadOnlySection {
        public VanillaReadOnlySection(FakeMutablePalette states, FakeReadOnlyPalette biomes) {
        }

        public FakeReadOnlyPalette getBiomes() {
            return new FakeMutablePalette();
        }
    }

    @Test
    void sectionConstructorBindsOnlyThePaperSignature() throws Throwable {
        var paperCtor = PaperReflectiveBridge.sectionConstructor(PaperPatchedSection.class, FakeMutablePalette.class);
        var states = new FakeMutablePalette();
        var biomes = new FakeMutablePalette();
        PaperPatchedSection created = (PaperPatchedSection) paperCtor.invoke(states, biomes);
        assertSame(states, created.states);
        assertSame(biomes, created.biomes);

        assertThrows(NoSuchMethodException.class, () ->
                PaperReflectiveBridge.sectionConstructor(VanillaReadOnlySection.class, FakeMutablePalette.class));

        assertEquals("net.minecraft.world.level.levelgen.Heightmap", PaperReflectiveBridge.HEIGHTMAP_CLASS);
    }
}
