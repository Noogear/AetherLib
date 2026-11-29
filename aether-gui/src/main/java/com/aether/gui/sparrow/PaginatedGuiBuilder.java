package com.aether.gui.sparrow;

import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.config.GuiLayoutConfig;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.pane.page.Page;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.List;

/**
 * Reusable 6-row (or custom YAML layout) paginated chest menu builder backed by Sparrow-UI {@link Page}.
 */
public final class PaginatedGuiBuilder {

    private static final int DEFAULT_PAGE_SIZE = 28;

    private PaginatedGuiBuilder() {
    }

    public static void open(
            Player player,
            Component title,
            List<Item> entries,
            @Nullable Item topExtraLeft,
            @Nullable Item topExtraRight,
            @Nullable Runnable onBack,
            @Nullable GuiLayoutConfig layoutConfig,
            Material fillerMaterial,
            Component backLabel,
            Component closeLabel
    ) {
        GuiItemSpec primaryFillerCfg = layoutConfig != null ? layoutConfig.item('#') : null;
        Material resolvedFiller = fillerMaterial != null ? fillerMaterial : Material.GRAY_STAINED_GLASS_PANE;
        Item border = Item.simple(GuiItems.fromSpec(
                primaryFillerCfg, resolvedFiller, Component.text(" "), List.of(), false, null
        ));

        List<String> layoutRows = (layoutConfig != null && !layoutConfig.layout().isEmpty())
                ? layoutConfig.layout()
                : List.of(
                        topExtraRight != null ? "L#######R" : "L########",
                        "#.......#",
                        "#.......#",
                        "#.......#",
                        "#.......#",
                        "###<B>###"
                );
        int dotCount = layoutConfig != null && !layoutConfig.layout().isEmpty()
                ? layoutConfig.countSymbol('.')
                : DEFAULT_PAGE_SIZE;
        int effectivePageSize = dotCount > 0 ? dotCount : DEFAULT_PAGE_SIZE;
        Page<Item> page = Page.of(entries, effectivePageSize);

        GuiItemSpec prevCfg = layoutConfig != null ? layoutConfig.item('<') : null;
        GuiItemSpec nextCfg = layoutConfig != null ? layoutConfig.item('>') : null;
        GuiItemSpec backCfg = layoutConfig != null ? layoutConfig.item('B') : null;

        Item prevBtn = Item.builder()
                .setItemProvider(ctx -> {
                    int cur = page.page().get() + 1;
                    int total = Math.max(1, page.count().get());
                    return GuiItems.fromSpec(
                            prevCfg,
                            cur > 1 ? Material.ARROW : Material.GRAY_DYE,
                            GuiItems.plain("<< " + cur + "/" + total, cur > 1 ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY),
                            List.of(),
                            false,
                            null,
                            Placeholder.unparsed("current", String.valueOf(cur)),
                            Placeholder.unparsed("total", String.valueOf(total))
                    );
                })
                .dependsOn(page.page(), page.count())
                .addClickHandler(click -> {
                    if (page.page().get() <= 0) {
                        return;
                    }
                    GuiItems.playClickSound(click.player(), prevCfg);
                    page.advance(-1);
                })
                .build();

        Item nextBtn = Item.builder()
                .setItemProvider(ctx -> {
                    int cur = page.page().get() + 1;
                    int total = Math.max(1, page.count().get());
                    return GuiItems.fromSpec(
                            nextCfg,
                            cur < total ? Material.ARROW : Material.GRAY_DYE,
                            GuiItems.plain(cur + "/" + total + " >>", cur < total ? NamedTextColor.YELLOW : NamedTextColor.DARK_GRAY),
                            List.of(),
                            false,
                            null,
                            Placeholder.unparsed("current", String.valueOf(cur)),
                            Placeholder.unparsed("total", String.valueOf(total))
                    );
                })
                .dependsOn(page.page(), page.count())
                .addClickHandler(click -> {
                    int cur = page.page().get() + 1;
                    int total = Math.max(1, page.count().get());
                    if (cur >= total) {
                        return;
                    }
                    GuiItems.playClickSound(click.player(), nextCfg);
                    page.advance(1);
                })
                .build();

        Item backOrCloseBtn = Item.builder()
                .setItemProviderConstant(GuiItems.fromSpec(
                        backCfg,
                        onBack != null ? Material.BARRIER : Material.OAK_DOOR,
                        onBack != null ? backLabel : closeLabel,
                        List.of(),
                        false,
                        null
                ))
                .addClickHandler(click -> {
                    GuiItems.playClickSound(click.player(), backCfg);
                    if (onBack != null) {
                        onBack.run();
                    } else {
                        click.window().close();
                    }
                })
                .build();

        Pane.Builder<NormalPane, ?> pane = Pane.builder(layoutRows.toArray(String[]::new))
                .addIngredient('#', border)
                .addIngredient('.', page)
                .addIngredient('<', prevBtn)
                .addIngredient('>', nextBtn)
                .addIngredient('B', backOrCloseBtn);

        if (containsSymbol(layoutRows, 'L')) {
            pane.addIngredient('L', topExtraLeft != null ? topExtraLeft : border);
        }
        if (containsSymbol(layoutRows, 'R')) {
            pane.addIngredient('R', topExtraRight != null ? topExtraRight : border);
        }
        if (containsSymbol(layoutRows, '=')) {
            GuiItemSpec secCfg = layoutConfig != null ? layoutConfig.item('=') : null;
            pane.addIngredient('=', Item.simple(GuiItems.fromSpec(secCfg, resolvedFiller, Component.text(" "), List.of(), false, null)));
        }

        Window.builder(pane.build())
                .setTitle(title)
                .open(player);
    }

    private static boolean containsSymbol(List<String> rows, char symbol) {
        for (String row : rows) {
            if (row != null && row.indexOf(symbol) >= 0) {
                return true;
            }
        }
        return false;
    }
}
