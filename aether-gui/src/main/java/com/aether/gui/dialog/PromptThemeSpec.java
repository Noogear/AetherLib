package com.aether.gui.dialog;

import com.aether.item.GuiItemSpec;

import java.util.List;

public record PromptThemeSpec(int defaultSlotStateTimeoutSeconds, GuiItemSpec processingItem) {
    public static final GuiItemSpec DEFAULT_PROCESSING_ITEM = GuiItemSpec.named(
            "CLOCK", "<yellow>Processing...", List.of(), false);

    public static final PromptThemeSpec DEFAULT = new PromptThemeSpec(5, DEFAULT_PROCESSING_ITEM);

    public PromptThemeSpec {
        defaultSlotStateTimeoutSeconds = defaultSlotStateTimeoutSeconds > 0 ? defaultSlotStateTimeoutSeconds : 5;
        processingItem = processingItem != null ? processingItem : DEFAULT_PROCESSING_ITEM;
    }

    public PromptThemeSpec withSlotStateTimeoutSeconds(int timeoutSeconds) {
        return timeoutSeconds <= 0 ? this : new PromptThemeSpec(timeoutSeconds, processingItem);
    }
}
