package com.aether.config.yaml;

import com.aether.config.annotation.RequiresRestart;
import com.aether.config.core.ConfigManager;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class RestartAndBackupTest {

    public record RestartAnnotatedConfig(
            @RequiresRestart("Thread pool size") int workers,
            int dynamicLimit
    ) {
    }

    @Test
    void requiresRestartEmitsWarningOnReload(@TempDir Path tempDir) throws Exception {
        Path cfgFile = tempDir.resolve("config.yml");
        Files.writeString(cfgFile, "workers: 4\ndynamic-limit: 10\n", StandardCharsets.UTF_8);

        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        var handle = cm.load(RestartAnnotatedConfig.class, cfgFile);
        assertEquals(4, handle.get().workers());

        Files.writeString(cfgFile, "workers: 8\ndynamic-limit: 20\n", StandardCharsets.UTF_8);
        var reloadRes = handle.reload();
        assertTrue(reloadRes.success());
        assertTrue(reloadRes.diagnostics().hasWarnings());
        assertTrue(reloadRes.diagnostics().formatAll().contains("workers"));
        assertTrue(reloadRes.diagnostics().formatAll().contains("Thread pool size"));
    }
}
