package com.aether.config.paper;

/**
 * Shared visual & typography constants across the Aether plugin family (clean, non-bold style).
 */
public final class AetherTheme {

    public static final String FAMILY_START = "#38bdf8";

    public static final String CHESTS_END = "#818cf8";
    public static final String PETS_END = "#c084fc";
    public static final String MINIONS_END = "#34d399";
    public static final String SKY_END = "#60a5fa";

    public static final String PREFIX_CHESTS = prefix("AetherChests", FAMILY_START, CHESTS_END);
    public static final String PREFIX_PETS = prefix("AetherPets", FAMILY_START, PETS_END);
    public static final String PREFIX_MINIONS = prefix("AetherMinions", FAMILY_START, MINIONS_END);
    public static final String PREFIX_SKY = prefix("AetherSky", FAMILY_START, SKY_END);

    public static final String SOUND_CLICK = "minecraft:ui.button.click";
    public static final String SOUND_SUCCESS = "minecraft:entity.experience_orb.pickup";
    public static final String SOUND_DENY = "minecraft:entity.villager.no";

    public static final String LORE_DIVIDER = "<dark_gray>────────────────────";

    private AetherTheme() {
    }

    public static String prefix(String pluginName, String startHex, String endHex) {
        return "<gradient:" + startHex + ":" + endHex + ">" + pluginName + "</gradient> <dark_gray>»</dark_gray> ";
    }

    public static String menuTitle(String pluginName, String startHex, String endHex, String subtitle) {
        return "<gradient:" + startHex + ":" + endHex + ">" + pluginName + "</gradient> <dark_gray>» <white>" + subtitle;
    }

    public static String header(String startHex, String endHex, String title) {
        return "<dark_gray>────── <gradient:" + startHex + ":" + endHex + ">" + title + "</gradient> <dark_gray>──────";
    }
}
