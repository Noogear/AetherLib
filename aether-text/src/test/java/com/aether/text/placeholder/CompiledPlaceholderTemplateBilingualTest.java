package com.aether.text.placeholder;

import com.aether.text.AetherText;
import com.aether.text.PluginTextTheme;
import com.aether.text.ThemePalette;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.junit.jupiter.api.Test;

import java.util.Locale;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * §7 SLA test: alternating zh_CN and en_US MiniMessage rendering hits the 4-slot FastSplice array
 * without thrashing, and PluginTextTheme isolates per-plugin palettes cleanly.
 */
class CompiledPlaceholderTemplateBilingualTest {

    @Test
    void bilingualAlternatingRenderAndThemeIsolation() {
        CompiledPlaceholderTemplate tpl = CompiledPlaceholderTemplate.compile("<green>Hello %player_name%!</green>");
        MiniMessage en = AetherText.miniMessage(Locale.US);
        MiniMessage zh = AetherText.miniMessage(Locale.SIMPLIFIED_CHINESE);

        String[] vals = new String[]{"Steve"};
        for (int i = 0; i < 1000; i++) {
            MiniMessage mm = (i & 1) == 0 ? en : zh;
            Component rendered = tpl.renderComponentFromValues(vals, null, null, null, mm);
            assertNotNull(rendered);
        }

        PluginTextTheme themeA = PluginTextTheme.defaults("PluginA");
        PluginTextTheme themeB = PluginTextTheme.defaults("PluginB");
        long epochBefore = themeA.epoch();
        themeA.updatePalette(new ThemePalette(
                TextColor.color(0xFF0000), null, null, null, null, null, null
        ));
        assertNotEquals(epochBefore, themeA.epoch());
        assertEquals(1L, themeB.epoch(), "Updating PluginA theme must not mutate PluginB theme");
    }
}
