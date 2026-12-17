package com.aether.gui.menu;

import com.aether.action.ReactionSpec;
import com.aether.item.CompiledItemTemplate;
import com.aether.item.GuiItemSpec;
import com.aether.item.GuiItems;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.momirealms.sparrow.ui.item.click.ItemClick;
import net.momirealms.sparrow.ui.item.provider.RenderContext;
import net.momirealms.sparrow.ui.window.Window;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.entity.Player;
import org.bukkit.event.inventory.ClickType;
import org.bukkit.inventory.ItemStack;
import org.jetbrains.annotations.Nullable;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Locale;
import java.util.Objects;

/**
 * Pre-compiled icon variant and variant selection/state inspection helpers shared across
 * {@link CompiledMenu}, {@link MenuIconBinder}, {@link MenuDataSourceBinder}, and {@link MenuWindowBuilder}.
 */
record CompiledMenuVariant(
        MenuCondition condition,
        @Nullable String permission,
        @Nullable GuiItemSpec display,
        @Nullable CompiledItemTemplate template,
        @Nullable ItemStack staticStack,
        GuiReactionCompiler.ClickTable plan,
        boolean stateInDisplay
) {

    TagResolver[] renderResolvers(RenderContext ctx, TagResolver[] base, @Nullable Object entry) {
        if (!stateInDisplay && !condition.usesSlotState()) return base;
        SlotStateController controller = SlotStateController.fromWindow(ctx.window);
        SlotStateController.State state = controller != null && controller.isEntry(ctx.windowSlot, entry)
                ? controller.at(ctx.windowSlot) : null;
        TagResolver[] out = Arrays.copyOf(base, base.length + 2);
        out[base.length] = Placeholder.unparsed("state", state != null ? state.name() : "");
        out[base.length + 1] = Placeholder.unparsed("state_seconds", state != null ? Integer.toString(state.seconds()) : "");
        return out;
    }

    void dispatch(@Nullable ItemClick click, Player player, MenuSession session, MenuRegistry registry) {
        if (template != null && template.clickSound() != null) player.playSound(template.clickSound());
        GuiReactionCompiler.execute(plan.actions(click != null ? click.clickType() : ClickType.LEFT), click, player, session, registry);
    }

    static List<CompiledMenuVariant> compileVariants(MenuIconSpec iconSpec, MenuRegistry registry) {
        List<CompiledMenuVariant> variants = new ArrayList<>(iconSpec.subIcons().size() + 1);
        compileVariants(iconSpec, registry, variants);
        return List.copyOf(variants);
    }

    private static void compileVariants(MenuIconSpec iconSpec, MenuRegistry registry, List<CompiledMenuVariant> variants) {
        for (MenuIconSpec sub : iconSpec.subIcons()) compileVariants(sub, registry, variants);
        variants.add(compileVariant(iconSpec, registry));
    }

    static CompiledMenuVariant compileVariant(MenuIconSpec iconSpec, MenuRegistry registry) {
        MenuCondition condition = MenuCondition.compile(iconSpec.condition(), registry.actionRegistry());
        String permission = iconSpec.permission();
        GuiItemSpec display = iconSpec.display();
        ItemStack staticStack = (Bukkit.getServer() != null && display != null && MenuIconSpec.isDisplayStatic(display))
                ? GuiItems.fromSpec(display, Material.STONE, null, List.of(), false, null)
                : null;
        boolean stateInDisplay = display != null && ((display.name() != null && MenuCondition.STATE.matcher(display.name()).find())
                || display.lore().stream().anyMatch(line -> MenuCondition.STATE.matcher(line).find()));
        CompiledItemTemplate template = display != null ? CompiledItemTemplate.compile(display, Material.STONE) : null;
        return new CompiledMenuVariant(condition, permission, display, template, staticStack,
                new GuiReactionCompiler.ClickTable(iconSpec.actions(), registry), stateInDisplay);
    }

    static @Nullable CompiledMenuVariant select(
            MenuRegistry registry,
            List<CompiledMenuVariant> variants,
            @Nullable Player player,
            MenuSession session,
            int slot,
            @Nullable Window window
    ) {
        return select(registry, variants, player, session, slot, window, null);
    }

    static @Nullable CompiledMenuVariant select(
            MenuRegistry registry,
            List<CompiledMenuVariant> variants,
            @Nullable Player player,
            MenuSession session,
            int slot,
            @Nullable Window window,
            @Nullable Object entry
    ) {
        for (int i = 0, n = variants.size(); i < n; i++) {
            CompiledMenuVariant variant = variants.get(i);
            if (variant.permission != null && !variant.permission.isBlank()
                    && (player == null || !player.hasPermission(variant.permission))) continue;
            SlotStateController state = variant.condition.usesSlotState() ? SlotStateController.fromWindow(window) : null;
            if (state != null && !state.isEntry(slot, entry)) state = null;
            var slotState = state;
            if (registry.withPlaceholders(() -> variant.condition.test(player, session, slot, slotState, null))) return variant;
        }
        return null;
    }

    static boolean hasSlotState(MenuIconSpec icon) {
        return MenuCondition.STATE.matcher(Objects.toString(icon.condition(), "")).find()
                || icon.actions().values().stream().anyMatch(CompiledMenuVariant::hasSlotState)
                || icon.subIcons().stream().anyMatch(CompiledMenuVariant::hasSlotState);
    }

    private static boolean hasSlotState(List<ReactionSpec> reactions) {
        return reactions.stream().anyMatch(reaction -> switch (reaction) {
            case ReactionSpec.ActionLine line -> line.raw().toLowerCase(Locale.ROOT).startsWith("state:");
            case ReactionSpec.WeightedRandom random -> random.entries().stream().anyMatch(entry -> hasSlotState(entry.actions()));
            case ReactionSpec.Targeted target -> hasSlotState(target.actions());
            case ReactionSpec.Conditional branch -> hasSlotState(branch.actions()) || hasSlotState(branch.deny());
        });
    }

    static MenuSession extractSession(@Nullable Window window) {
        if (window == null) return MenuSession.EMPTY;
        MenuSession data = window.data(MenuSession.class);
        return data != null ? data : MenuSession.EMPTY;
    }
}
