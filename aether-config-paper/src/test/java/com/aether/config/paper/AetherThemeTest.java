package com.aether.config.paper;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AetherThemeTest {

    @Test
    void prefixesAndTitlesUseUnifiedNonBoldGradientStyle() {
        for (String p : new String[]{
                AetherTheme.PREFIX_CHESTS,
                AetherTheme.PREFIX_PETS,
                AetherTheme.PREFIX_MINIONS,
                AetherTheme.PREFIX_SKY
        }) {
            assertTrue(p.startsWith("<gradient:#38bdf8:"), "Must share family start color: " + p);
            assertTrue(p.endsWith("<dark_gray>»</dark_gray> "), "Must use unified separator: " + p);
            assertFalse(p.contains("<bold>") || p.contains("<b>"), "Must not use bold tags: " + p);
        }
        String title = AetherTheme.menuTitle("AetherPets", AetherTheme.FAMILY_START, AetherTheme.PETS_END, "宠物仓库");
        assertEquals("<gradient:#38bdf8:#c084fc>AetherPets</gradient> <dark_gray>» <white>宠物仓库", title);
    }
}
