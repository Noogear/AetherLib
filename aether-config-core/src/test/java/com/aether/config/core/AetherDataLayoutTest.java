package com.aether.config.core;

import org.junit.jupiter.api.Test;

import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class AetherDataLayoutTest {

    @Test
    void resolvesStandardDirectoriesAndFiles() {
        Path root = Path.of("/tmp/AetherDemo");
        AetherDataLayout layout = AetherDataLayout.of(root);

        assertEquals(root.resolve("config.yml"), layout.configFile());
        assertEquals(root.resolve("lang/en_US.yml"), layout.langFile(null));
        assertEquals(root.resolve("lang/en_US.yml"), layout.langFile("en-US"));
        assertEquals("zh_CN", AetherDataLayout.normalizeLocale(null, "zh_CN"));
        assertEquals("lang/en_US.yml", layout.langResource("en_US.yml"));
        assertEquals(root.resolve("menus/main.yml"), layout.menuFile("main"));
        assertEquals("menus/main.yml", layout.menuResource("main.yml"));
        assertEquals(root.resolve("settings/prices.yml"), layout.settingFile("prices"));
        assertEquals("settings/prices.yml", layout.settingResource("prices"));
        assertEquals(root.resolve("jobs"), layout.domainDir("jobs"));
        assertEquals(root.resolve("data/storage.db"), layout.sqliteFile(null));
        assertEquals(root.resolve("data/custom.db"), layout.sqliteFile("custom.db"));
        assertEquals(root.resolve("data/storage.db"), layout.sqliteFile("data/storage.db"));
        assertEquals(root.resolve("data/userdata"), layout.userDataDir());
        assertEquals(root.resolve("data/backups"), layout.backupsDir());
        assertEquals(root.resolve("data/snapshots"), layout.snapshotsDir());
        assertEquals(root.resolve("data/dumps"), layout.dumpsDir());
    }
}
