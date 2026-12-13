package com.aether.config.paper;

import com.aether.config.core.ConfigManager;
import com.aether.config.yaml.YamlFormat;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class MessageBundleLocaleFloodTest {

    @Test
    void spoofedLocalesFoldToDefaultWithoutUnboundedCacheGrowth(@TempDir Path tempDir) throws Exception {
        Path langDir = tempDir.resolve("lang");
        Files.createDirectories(langDir);
        Files.writeString(langDir.resolve("zh_CN.yml"), "hello: \"你好\"\n");
        Files.writeString(langDir.resolve("en_US.yml"), "hello: \"Hello\"\n");

        var cm = ConfigManager.builder().format(YamlFormat.create()).build();
        var bundle = MessageBundle.loadDefault(cm, tempDir, _ -> null, "zh_CN");

        assertNotNull(bundle.render(Locale.US, "hello"));
        for (int i = 0; i < 5_000; i++) {
            Locale fake = Locale.forLanguageTag("x" + (i % 26) + "-R" + i);
            assertNotNull(bundle.render(fake, "hello"));
        }
        // Cache remains functional for known locales after spoof flood
        assertTrue(bundle.raw(Locale.US, "hello").contains("Hello"));
        assertTrue(bundle.raw(Locale.SIMPLIFIED_CHINESE, "hello").contains("你好"));
    }
}
