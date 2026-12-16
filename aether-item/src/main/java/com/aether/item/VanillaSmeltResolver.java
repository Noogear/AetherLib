package com.aether.item;

import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.inventory.FurnaceRecipe;
import org.bukkit.inventory.ItemStack;
import org.bukkit.inventory.Recipe;
import org.bukkit.inventory.RecipeChoice;
import org.jetbrains.annotations.Nullable;

import java.util.EnumMap;
import java.util.Iterator;
import java.util.Map;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Lazily caches smelting outcomes directly from Paper's live {@link FurnaceRecipe} registry,
 * eliminating hardcoded ore/material smelt tables while automatically tracking datapack recipes.
 */
public final class VanillaSmeltResolver {

    private final Supplier<Map<Material, Material>> loader;
    private volatile @Nullable Map<Material, Material> cache;

    public VanillaSmeltResolver() {
        this(VanillaSmeltResolver::scanBukkitRecipes);
    }

    VanillaSmeltResolver(Supplier<Map<Material, Material>> loader) {
        this.loader = Objects.requireNonNull(loader, "loader");
    }

    /** Returns the smelted output {@link Material} for {@code input}, or {@code null} if not smeltable. */
    public @Nullable Material smeltMaterial(@Nullable Material input) {
        if (ItemComponents.isAir(input)) return null;
        return lookup().get(input);
    }

    /** Smelts {@code input} if a matching vanilla/datapack furnace recipe exists; otherwise returns {@code input}. */
    public ItemStack smeltIfPossible(ItemStack input) {
        if (input == null || ItemComponents.isAir(input.getType())) return input;
        Material out = lookup().get(input.getType());
        return out != null ? new ItemStack(out, input.getAmount()) : input;
    }

    /** Clears the cached recipe table so subsequent lookups reflect reloaded recipes/datapacks. */
    public void invalidate() {
        cache = null;
    }

    private Map<Material, Material> lookup() {
        Map<Material, Material> existing = cache;
        if (existing != null) return existing;
        Map<Material, Material> built = loader.get();
        cache = built;
        return built;
    }

    private static Map<Material, Material> scanBukkitRecipes() {
        EnumMap<Material, Material> built = new EnumMap<>(Material.class);
        if (Bukkit.getServer() != null) {
            Iterator<Recipe> it = Bukkit.recipeIterator();
            while (it.hasNext()) {
                Recipe recipe = it.next();
                if (!(recipe instanceof FurnaceRecipe fr)) continue;
                Material result = fr.getResult().getType();
                if (ItemComponents.isAir(result)) continue;
                RecipeChoice choice = fr.getInputChoice();
                if (choice instanceof RecipeChoice.MaterialChoice mc) {
                    for (Material mat : mc.getChoices()) {
                        built.putIfAbsent(mat, result);
                    }
                } else if (choice instanceof RecipeChoice.ExactChoice ec) {
                    for (ItemStack item : ec.getChoices()) {
                        if (item != null && !ItemComponents.isAir(item.getType()) && !item.hasItemMeta()) {
                            built.putIfAbsent(item.getType(), result);
                        }
                    }
                }
            }
        }
        return built;
    }
}
