package com.aether.gui.dialog;

import com.aether.config.core.ConfigManager;
import com.aether.config.core.ResourceProvider;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import com.aether.item.GuiItemSpec;
import com.aether.item.ItemCodecs;
import org.jetbrains.annotations.Nullable;

import java.io.IOException;
import java.io.InputStream;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

/**
 * Parses and loads optional {@code settings/prompts.yml} into an immutable {@link PromptThemeSpec},
 * strictly aligned with {@code MenuParser}'s {@code display:} item convention and {@code AetherDataLayout}.
 */
public final class PromptThemeParser {

    private PromptThemeParser() {
    }

    public static PromptThemeSpec parse(@Nullable ConfigSection root) {
        if (root == null) {
            return PromptThemeSpec.DEFAULT;
        }
        GuiItemSpec processingItem = root.has("processing-item")
                ? parseDisplayBlock(root.section("processing-item"))
                : PromptThemeSpec.DEFAULT_PROCESSING_ITEM;
        int timeout = root.getInt("default-slot-state-timeout-seconds",
                root.getInt("slot-state-timeout", PromptThemeSpec.DEFAULT.defaultSlotStateTimeoutSeconds()));
        return new PromptThemeSpec(timeout, processingItem);
    }

    public static PromptThemeSpec loadOrDefault(
            @Nullable Path promptsFile,
            @Nullable ConfigManager configManager,
            @Nullable ResourceProvider resourceProvider,
            @Nullable String defaultResourcePath
    ) {
        if (promptsFile == null || configManager == null) {
            return PromptThemeSpec.DEFAULT;
        }
        try {
            if (!Files.exists(promptsFile) && resourceProvider != null && defaultResourcePath != null && !defaultResourcePath.isBlank()) {
                try (InputStream in = resourceProvider.open(defaultResourcePath)) {
                    if (in != null) {
                        Path parent = promptsFile.getParent();
                        if (parent != null) {
                            Files.createDirectories(parent);
                        }
                        Files.write(promptsFile, in.readAllBytes());
                    }
                }
            }
            if (!Files.isRegularFile(promptsFile)) {
                return PromptThemeSpec.DEFAULT;
            }
            String raw = Files.readString(promptsFile, StandardCharsets.UTF_8);
            ConfigDiagnostics diag = new ConfigDiagnostics();
            ConfigSection section = configManager.parseSection(
                    promptsFile.getFileName().toString(),
                    new StringReader(raw),
                    diag
            );
            if (diag.hasErrors() || section == null) {
                return PromptThemeSpec.DEFAULT;
            }
            return parse(section);
        } catch (IOException ex) {
            return PromptThemeSpec.DEFAULT;
        }
    }

    private static GuiItemSpec parseDisplayBlock(ConfigSection sec) {
        return sec.has("display")
                ? ItemCodecs.parseGuiItemSpec(sec.section("display"))
                : ItemCodecs.parseGuiItemSpec(sec);
    }

}
