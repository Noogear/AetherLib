package com.aether.gui;

import com.aether.gui.menu.CompiledMenu;
import com.aether.gui.menu.MenuIconSpec;
import com.aether.gui.menu.MenuRegistry;
import com.aether.gui.menu.MenuReactionSpec;
import com.aether.gui.menu.MenuSpec;
import com.aether.gui.papi.PapiSignals;
import com.aether.item.GuiItemSpec;
import com.aether.text.placeholder.CompiledPlaceholderTemplate;
import com.aether.text.placeholder.ExternalPlaceholderBackend;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.state.Signal;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class SparrowV2FeaturesTest {

    @Test
    void sharedPaneIsBuiltNonFrozenAndPreservesActions() {
        MenuRegistry registry = new MenuRegistry();
        registry.registerAction("ping", ctx -> {});
        MenuIconSpec border = new MenuIconSpec('#', null, GuiItemSpec.filler("GRAY_STAINED_GLASS_PANE"),
                0, false, -1L, List.of(), Map.of(), null, null, null, false, null, null, null, null);
        MenuIconSpec btn = new MenuIconSpec('A', null,
                GuiItemSpec.of("DIAMOND", "<green>Click Me", List.of("<gray>Line 1")),
                0, false, 100L, List.of(), Map.of("all", List.of(new MenuReactionSpec.ActionLine("call: ping"))),
                null, null, null, false, null, null, null, null);
        MenuSpec spec = new MenuSpec(
                "shared_test", List.of("<gold>Test"), 0, 100L, false, List.of(), List.of(),
                List.of("####A####"), Map.of('#', border, 'A', btn), Map.of(), MenuSpec.MenuType.CHEST,
                null, null, MenuSpec.RenderType.WINDOW, null
        );
        CompiledMenu compiled = registry.compile(spec);
        assertEquals(CompiledMenu.PaneSharingMode.SHARED_PANE, compiled.sharingMode());
        NormalPane pane = compiled.sharedPane();
        assertNotNull(pane, "Tier 1 menu must pre-build a shared NormalPane");
        assertFalse(pane.frozen(), "Shared interactive NormalPane must NEVER be frozen (F1 regression guard)");
        assertNotNull(pane.background(), "Pure-static '#' border should be optimized into Pane.setBackground");
        assertTrue(registry.validateMenus().isEmpty());
    }

    @Test
    void menuLinterRejectsBrokenMiniMessageTags() {
        MenuRegistry registry = new MenuRegistry();
        MenuIconSpec bad = new MenuIconSpec('A', null,
                GuiItemSpec.of("STONE", "<click:run_command:'/is>Broken", List.of()),
                0, false, -1L, List.of(), Map.of(), null, null, null, false, null, null, null, null);
        MenuSpec spec = new MenuSpec(
                "bad_mm", List.of("<gold>OK"), 0, 0L, false, List.of(), List.of(),
                List.of("AAAAAAAAA"), Map.of('A', bad), Map.of(), MenuSpec.MenuType.CHEST,
                null, null, MenuSpec.RenderType.WINDOW, null
        );
        List<String> issues = registry.validateMenuSpec(spec, Set.of("bad_mm"));
        assertFalse(issues.isEmpty(), "Menu linter must catch broken MiniMessage markup");
        assertTrue(issues.getFirst().contains("invalid MiniMessage"), () -> "Unexpected issue: " + issues);
    }

    @Test
    void papiSignalsEvaluatesInitialValues() {
        AtomicReference<String> value = new AtomicReference<>("100");
        ExternalPlaceholderBackend backend = new ExternalPlaceholderBackend() {
            @Override public boolean isAvailable() { return true; }
            @Override public @Nullable String resolve(@Nullable OfflinePlayer target, String identifier, String params) {
                return "bank".equals(identifier) ? value.get() : null;
            }
            @Override public @Nullable String resolveRelational(@Nullable Player viewer, @Nullable Player target, String identifier, String params) {
                return null;
            }
        };
        CompiledPlaceholderTemplate tpl = CompiledPlaceholderTemplate.compile("Balance: %bank_bal%");
        Signal<String[]> sig = PapiSignals.watch(tpl, backend, null, null, Runnable::run, 20L);
        assertArrayEquals(new String[]{"100"}, sig.get());
    }
}
