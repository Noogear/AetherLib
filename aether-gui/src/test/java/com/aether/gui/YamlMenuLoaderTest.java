package com.aether.gui;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.config.GuiButtonSpec;
import com.aether.gui.config.GuiLayoutConfig;
import com.aether.gui.loader.YamlMenuLoader;
import org.junit.jupiter.api.Test;

import java.io.StringReader;

import static org.junit.jupiter.api.Assertions.*;

class YamlMenuLoaderTest {

    @Test
    void parsesLayoutItemsAndButtonsFromYaml() throws Exception {
        String yaml = """
                title: "<gold>Main Menu"
                layout:
                  - "#########"
                  - "#..A.B..#"
                  - "#########"
                items:
                  "#":
                    material: GRAY_STAINED_GLASS_PANE
                    name: " "
                    hide-tooltip: true
                buttons:
                  A:
                    action: "open_shop"
                    permission: "myplugin.shop"
                    click-sound: "ui.button.click:0.8:1.2"
                    click-throttle-ms: 250
                    update-ticks: 20
                    update-on-click: true
                    item:
                      material: EMERALD
                      name: "<green>Shop"
                      glow: true
                      lore:
                        - "<gray>Click to open"
                  B:
                    action: "close"
                    material: BARRIER
                    name: "<red>Close"
                """;
        ConfigDiagnostics diagnostics = new ConfigDiagnostics();
        ConfigNode.MapNode root = YamlFormat.create().parse("main.yml", new StringReader(yaml), diagnostics);
        ConfigSection section = ConfigSection.ofNode("main.yml", "", root, diagnostics, CodecRegistry.defaults());
        GuiLayoutConfig cfg = YamlMenuLoader.parse("main", section);

        assertEquals("<gold>Main Menu", cfg.title());
        assertEquals(3, cfg.layout().size());
        assertEquals(5, cfg.countSymbol('.'));
        assertNotNull(cfg.fillerItem());
        assertEquals("GRAY_STAINED_GLASS_PANE", cfg.fillerItem().material());
        assertTrue(cfg.fillerItem().hideTooltip());

        GuiButtonSpec btnA = cfg.button('A');
        assertNotNull(btnA);
        assertEquals("open_shop", btnA.action());
        assertEquals("myplugin.shop", btnA.permission());
        assertEquals("ui.button.click:0.8:1.2", btnA.resolvedClickSound());
        assertEquals(250L, btnA.clickThrottleMs());
        assertEquals(20, btnA.updateTicks());
        assertTrue(btnA.updateOnClick());
        assertNotNull(btnA.item());
        assertEquals("EMERALD", btnA.item().material());
        assertTrue(btnA.item().glow());

        GuiButtonSpec btnB = cfg.button('B');
        assertNotNull(btnB);
        assertEquals("close", btnB.action());
        assertEquals(0L, btnB.clickThrottleMs());
        assertNotNull(btnB.item());
        assertEquals("BARRIER", btnB.item().material());
    }
}
