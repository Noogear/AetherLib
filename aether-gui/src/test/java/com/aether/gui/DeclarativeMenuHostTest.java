package com.aether.gui;

import com.aether.action.ActionResult;
import com.aether.action.ReactionSpec;
import com.aether.config.core.ConfigManager;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.gui.menu.DeclarativeMenuHost;
import com.aether.gui.menu.MenuDataSource;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuModule;
import com.aether.gui.menu.MenuParser;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuSpec;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.StringReader;
import java.nio.file.Path;
import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DeclarativeMenuHostTest {

    @Test
    void installsMenuModulesAndValidationStubs() {
        MenuRegistry registry = new MenuRegistry();
        MenuModule dataModule = r -> r.registerDataSource("demo:items",
                MenuDataSource.ofList((p, s) -> List.of(), (p, s, i) -> null));
        MenuModule actionModule = r -> r.registerAction("demo:toggle", ctx -> ActionResult.CONTINUE);

        registry.install(dataModule, actionModule);
        assertTrue(registry.hasDataSource("demo:items"));
        assertTrue(registry.hasAction("demo:toggle"));

        MenuRegistry stubRegistry = new MenuRegistry();
        stubRegistry.registerValidationStubs(List.of("stub:src"), List.of("stub:act"));
        assertTrue(stubRegistry.hasDataSource("stub:src"));
        assertTrue(stubRegistry.hasAction("stub:act"));
    }

    @Test
    void hostWiresModulesLoaderAndValidatesParsedSpecs(@TempDir Path tempDir) {
        String yaml = """
                title: "Sample"
                layout:
                  - "`#########`"
                  - "`#A#B#####`"
                  - "`#########`"
                icons:
                  '#':
                    display:
                      material: GRAY_STAINED_GLASS_PANE
                      name: " "
                  A:
                    source: "sample:list"
                    display:
                      material: STONE
                    actions:
                      left:
                        - "call: sample-click"
                  B:
                    display:
                      material: BARRIER
                    actions:
                      all:
                        - "close"
                """;

        ConfigManager configManager = ConfigManager.builder().format(YamlFormat.create()).build();
        DeclarativeMenuHost host = DeclarativeMenuHost.builder(null)
                .menusDirectory(tempDir.resolve("menus"), configManager, name -> null, List.of())
                .install(
                        r -> r.registerDataSource("sample:list", MenuDataSource.ofList((p, s) -> List.of(), (p, s, i) -> null)),
                        r -> r.registerAction("sample-click", ctx -> ActionResult.CONTINUE)
                )
                .build();

        assertNotNull(host.loader());
        ConfigDiagnostics diag = new ConfigDiagnostics();
        ConfigSection sec = configManager.parseSection("sample.yml", new StringReader(yaml), diag);
        assertFalse(diag.hasErrors());
        MenuSpec spec = MenuParser.parse("sample", sec);
        assertEquals(List.of(), host.registry().validateMenuSpec(spec, Set.of("sample")));
    }

    @Test
    void splitsIconSpecsConsistently() {
        MenuIconSpec.IconParts head = MenuIconSpec.splitIconSpec("head:abc123", "GRASS_BLOCK");
        assertEquals("PLAYER_HEAD", head.material());
        assertEquals("head:abc123", head.head());

        MenuIconSpec.IconParts piped = MenuIconSpec.splitIconSpec("DIAMOND_SWORD|custom:1", "STONE");
        assertEquals("DIAMOND_SWORD", piped.material());
        assertEquals("", piped.head());

        MenuIconSpec.IconParts fallback = MenuIconSpec.splitIconSpec("   ", "GRASS_BLOCK");
        assertEquals("GRASS_BLOCK", fallback.material());
        assertEquals("", fallback.head());
    }

    @Test
    void compilesSoundPresetActionsSafely() {
        MenuRegistry registry = new MenuRegistry();
        registry.setSoundPresetPlayer((p, key) -> "ui-click".equals(key));
        String yaml = """
                layout: ['A########']
                icons:
                  A:
                    actions:
                      all:
                        - 'sound: preset:ui-click'
                        - 'sound: minecraft:ui.button.click'
                """;
        ConfigManager cm = ConfigManager.builder().format(YamlFormat.create()).build();
        ConfigSection sec = cm.parseSection("snd.yml", new StringReader(yaml), new ConfigDiagnostics());
        assertNotNull(registry.compile(MenuParser.parse("snd", sec)));
        assertFalse(registry.playSoundPreset(null, "ui-click"));
    }
}
