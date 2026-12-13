package com.aether.config.yaml;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Path;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class YamlDocumentTest {

    @Test
    void customSeparatorRoundTripsKeysWithColonsAndDots(@TempDir Path dir) throws Exception {
        char sep = 31;
        YamlDocument doc = YamlDocument.empty(sep);
        doc.set("overrides" + sep + "minecraft:diamond.block", 8192);
        doc.set("meta" + sep + "enabled", true);
        doc.set("meta" + sep + "tags", List.of("a", "b"));

        Path out = dir.resolve("emc.yml");
        doc.saveAtomic(out);

        YamlDocument reloaded = YamlDocument.load(out, sep);
        assertEquals(8192, reloaded.getInt("overrides" + sep + "minecraft:diamond.block", -1));
        assertTrue(reloaded.getBoolean("meta" + sep + "enabled"));
        assertEquals(List.of("a", "b"), reloaded.getStringList("meta" + sep + "tags"));
    }
}
