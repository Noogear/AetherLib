package com.aether.config.core;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.net.URL;
import java.net.URLClassLoader;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class ResourceProviderTest {
    @Test
    void localProviderUsesLocalDefaultsAndDoesNotSeedMissingFiles(@TempDir Path temp) throws Exception {
        Path parent = Files.createDirectory(temp.resolve("parent"));
        Path addon = Files.createDirectory(temp.resolve("addon"));
        Files.writeString(parent.resolve("config.yml"), "parent");
        Files.writeString(parent.resolve("missing.yml"), "parent");
        Files.writeString(addon.resolve("config.yml"), "addon");
        try (var parentLoader = new URLClassLoader(new URL[]{parent.toUri().toURL()}, null);
             var addonLoader = new URLClassLoader(new URL[]{addon.toUri().toURL()}, parentLoader)) {
            var local = ResourceProvider.fromLocalClassLoader(addonLoader);
            try (var stream = local.open("/config.yml")) {
                assertEquals("addon", new String(stream.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8));
            }
            assertNull(local.open("missing.yml"));
        }
    }
}
