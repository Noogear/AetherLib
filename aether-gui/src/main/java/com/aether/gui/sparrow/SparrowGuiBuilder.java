package com.aether.gui.sparrow;

import com.aether.gui.config.GuiButtonSpec;
import com.aether.gui.config.GuiItemSpec;
import com.aether.gui.config.GuiLayoutConfig;
import com.aether.gui.item.GuiItems;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.Item;
import net.momirealms.sparrow.ui.pane.NormalPane;
import net.momirealms.sparrow.ui.pane.Pane;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.jetbrains.annotations.Nullable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;

/**
 * Declarative Sparrow-UI chest menu builder backed by {@link GuiLayoutConfig}, binding YAML
 * symbols and action IDs to click handlers with automatic permission filtering and click sounds.
 */
public final class SparrowGuiBuilder {

    private final GuiLayoutConfig layout;
    private final Map<Character, Item> explicitIngredients = new LinkedHashMap<>();
    private final Map<String, BiConsumer<Player, String>> actionHandlers = new LinkedHashMap<>();
    private @Nullable Component titleOverride;
    private @Nullable String contextTag;
    private Material fallbackFiller = Material.GRAY_STAINED_GLASS_PANE;
    private TagResolver[] resolvers = new TagResolver[0];

    public SparrowGuiBuilder(GuiLayoutConfig layout) {
        this.layout = Objects.requireNonNull(layout, "layout");
    }

    public SparrowGuiBuilder title(Component title) {
        this.titleOverride = title;
        return this;
    }

    public SparrowGuiBuilder placeholders(TagResolver... resolvers) {
        this.resolvers = resolvers != null ? resolvers : new TagResolver[0];
        return this;
    }

    public SparrowGuiBuilder contextTag(@Nullable String contextTag) {
        this.contextTag = contextTag;
        return this;
    }

    public SparrowGuiBuilder fallbackFiller(Material material) {
        this.fallbackFiller = material != null ? material : Material.GRAY_STAINED_GLASS_PANE;
        return this;
    }

    public SparrowGuiBuilder ingredient(char symbol, Item item) {
        explicitIngredients.put(symbol, item);
        return this;
    }

    public SparrowGuiBuilder onAction(String actionId, BiConsumer<Player, String> handler) {
        actionHandlers.put(actionId, handler);
        return this;
    }

    public void open(Player player) {
        Objects.requireNonNull(player, "player");
        List<String> rows = layout.layout();
        if (rows.isEmpty()) {
            throw new IllegalStateException("GuiLayoutConfig has no layout rows");
        }

        Item filler = Item.simple(GuiItems.fromSpec(
                layout.fillerItem(),
                fallbackFiller,
                Component.text(" "),
                List.of(),
                false,
                null,
                resolvers
        ));

        Pane.Builder<NormalPane, ?> pane = Pane.builder(rows.toArray(String[]::new));
        if (layout.containsSymbol('#')) {
            pane.addIngredient('#', filler);
        }

        // Bind declared buttons from YAML
        for (Map.Entry<Character, GuiButtonSpec> entry : layout.buttons().entrySet()) {
            char symbol = entry.getKey();
            if (explicitIngredients.containsKey(symbol) || !layout.containsSymbol(symbol)) {
                continue;
            }
            GuiButtonSpec btn = entry.getValue();
            if (!btn.isVisibleFor(player, contextTag)) {
                pane.addIngredient(symbol, filler);
                continue;
            }
            Item built = Item.builder()
                    .setItemProviderConstant(GuiItems.fromSpec(
                            btn.item(),
                            Material.STONE,
                            null,
                            List.of(),
                            false,
                            player,
                            resolvers
                    ))
                    .addClickHandler(click -> {
                        GuiItems.playClickSound(click.player(), btn.resolvedClickSound());
                        String act = btn.action();
                        if (act != null && !act.isBlank()) {
                            if ("close".equalsIgnoreCase(act)) {
                                click.window().close();
                                return;
                            }
                            BiConsumer<Player, String> handler = actionHandlers.get(act);
                            if (handler != null) {
                                handler.accept(click.player(), act);
                            }
                        }
                    })
                    .build();
            pane.addIngredient(symbol, built);
        }

        // Bind static decorative items from items map if not already bound
        for (Map.Entry<String, GuiItemSpec> entry : layout.items().entrySet()) {
            if (entry.getKey().length() != 1) {
                continue;
            }
            char symbol = entry.getKey().charAt(0);
            if (symbol == '#' || explicitIngredients.containsKey(symbol) || layout.buttons().containsKey(symbol)) {
                continue;
            }
            if (!layout.containsSymbol(symbol)) {
                continue;
            }
            pane.addIngredient(symbol, Item.simple(GuiItems.fromSpec(
                    entry.getValue(),
                    fallbackFiller,
                    null,
                    List.of(),
                    false,
                    player,
                    resolvers
            )));
        }

        // Bind explicit programmatic overrides
        for (Map.Entry<Character, Item> entry : explicitIngredients.entrySet()) {
            if (layout.containsSymbol(entry.getKey())) {
                pane.addIngredient(entry.getKey(), entry.getValue());
            }
        }

        Component title = titleOverride != null
                ? titleOverride
                : GuiItems.mm(layout.title() != null ? layout.title() : "", resolvers);

        Window.builder(pane.build())
                .setTitle(title)
                .open(player);
    }
}
