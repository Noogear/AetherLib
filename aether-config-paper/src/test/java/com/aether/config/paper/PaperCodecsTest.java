package com.aether.config.paper;

import com.aether.action.Action;
import com.aether.action.ConditionExpr;
import com.aether.action.EvalContext;
import com.aether.action.ReactionPlan;
import com.aether.action.ReactionSpec;
import com.aether.config.annotation.Default;
import com.aether.config.core.ConfigHandle;
import com.aether.config.core.ConfigManager;
import com.aether.config.yaml.YamlFormat;
import com.aether.text.ParticleSpec;
import com.aether.text.RichMessageSpec;
import com.aether.text.SoundSpec;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.format.TextColor;
import net.kyori.adventure.text.minimessage.MiniMessage;
import org.bukkit.Color;
import org.bukkit.Material;
import org.bukkit.NamespacedKey;
import org.bukkit.Particle;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;

import static org.junit.jupiter.api.Assertions.*;

class PaperCodecsTest {

    public record VisualSettings(
            @Default("CHEST") Material itemMaterial,
            @Default("FLAME") Particle particle,
            @Default("aether:storage_unit") NamespacedKey modelKey,
            @Default("<aqua>Aether Chest") Component title,
            @Default("#6600FF00") Color backgroundColor,
            @Default("#FFAA00") TextColor accentColor
    ) {
    }

    @Test
    void decodesAndEncodesPaperAndAdventureTypes(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("visuals.yml");
        Files.writeString(file, """
                item-material: diamond_block
                particle: soul_fire_flame
                model-key: custom:my_chest
                title: '<gold>Collector'
                background-color: '#80112233'
                accent-color: '#00FFAA'
                """, StandardCharsets.UTF_8);

        ConfigManager manager = ConfigManager.builder()
                .format(YamlFormat.create())
                .codecs(PaperCodecs::registerDefaults)
                .build();

        ConfigHandle<VisualSettings> handle = manager.load(VisualSettings.class, file);
        VisualSettings settings = handle.get();

        assertEquals(Material.DIAMOND_BLOCK, settings.itemMaterial());
        assertEquals(Particle.SOUL_FIRE_FLAME, settings.particle());
        assertEquals(NamespacedKey.fromString("custom:my_chest"), settings.modelKey());
        assertEquals("<gold>Collector", MiniMessage.miniMessage().serialize(settings.title()));
        assertEquals(Color.fromARGB(0x80, 0x11, 0x22, 0x33), settings.backgroundColor());
        assertEquals(TextColor.color(0x00FFAA), settings.accentColor());

        handle.save(new VisualSettings(
                Material.BARREL,
                Particle.FLAME,
                NamespacedKey.fromString("aether:barrel"),
                MiniMessage.miniMessage().deserialize("<aqua>Barrel"),
                Color.fromARGB(0),
                TextColor.color(0xFFFFFF)
        ));

        String written = Files.readString(file, StandardCharsets.UTF_8);
        assertTrue(written.contains("item-material: BARREL"));
        assertTrue(written.contains("model-key: aether:barrel"));
        assertTrue(written.contains("accent-color: '#ffffff'") || written.contains("accent-color: '#FFFFFF'"));
    }

    @Test
    void decodesArgbColorsAndLenientEnums() {
        assertEquals(0, PaperCodecs.decodeArgbColor("transparent", 1));
        assertEquals(0, PaperCodecs.decodeArgbColor("none", 1));
        assertEquals(PaperCodecs.DEFAULT_BACKGROUND_COLOR, PaperCodecs.decodeArgbColor("default", 1));
        assertEquals(0x80112233, PaperCodecs.decodeArgbColor("#80112233", 1));
        assertEquals(0xFF112233, PaperCodecs.decodeArgbColor("#112233", 1));
        assertEquals(0x40000000, PaperCodecs.decodeArgbColor("1073741824", 1));
        assertEquals(0xFF0A141E, PaperCodecs.decodeArgbColor("10,20,30", 1));
        assertEquals(0x800A141E, PaperCodecs.decodeArgbColor("128,10,20,30", 1));
        assertEquals(99, PaperCodecs.decodeArgbColor("invalid", 99));
    }

    public record ExtendedPaperHolder(
            SoundSpec sound,
            ParticleSpec particle,
            RichMessageSpec notice,
            com.aether.common.format.NumberFormatConfig numberFormat,
            PaperCodecs.ArgbColor bgColor
    ) {
    }

    @Test
    void decodesSoundParticleRichBossbarNumberFormatAndGenericActions(@TempDir Path tempDir) throws Exception {
        Path file = tempDir.resolve("extended.yml");
        Files.writeString(file, """
                sound: 'minecraft:entity.experience_orb.pickup;players;0.75;1.4'
                particle:
                  type: DUST
                  count: 8
                  offset-x: 0.25
                  long-distance: true
                  dust-color: '#FF3366'
                  dust-size: 1.5
                notice:
                  actionbar: '<green>Saved'
                  bossbar: '<gold>Progress {pct}%'
                  bossbar-color: YELLOW
                  bossbar-overlay: NOTCHED_10
                  bossbar-progress: 0.5
                number-format:
                  locale: zh_CN
                  compact: true
                  precision: 2
                  compact-step: 10000
                  currency-symbol: '¥'
                bg-color: '#80224466'
                """, StandardCharsets.UTF_8);

        ConfigManager cm = ConfigManager.builder()
                .format(YamlFormat.create())
                .codecs(PaperCodecs::registerDefaults)
                .build();
        ExtendedPaperHolder cfg = cm.load(ExtendedPaperHolder.class, file).get();
        assertEquals("minecraft:entity.experience_orb.pickup", cfg.sound().key());
        assertEquals(0.75f, cfg.sound().volume(), 0.001f);
        assertEquals("DUST", cfg.particle().type());
        assertTrue(cfg.particle().longDistance());
        assertEquals(1.5f, cfg.particle().dustSize(), 0.001f);
        assertEquals("<gold>Progress {pct}%", cfg.notice().bossbar());
        assertEquals(net.kyori.adventure.bossbar.BossBar.Color.YELLOW, cfg.notice().bossbarColor());
        assertEquals("1.5万", com.aether.common.format.NumberFormatter.of(cfg.numberFormat()).format(15_000L));
        assertEquals(0x80224466, cfg.bgColor().argb());

        var cond = ConditionExpr.compile("{level} >= 5 && {mode} in skyblock,oneblock");
        assertTrue(cond.test(null, java.util.Map.of("level", "6", "mode", "skyblock")));
        assertFalse(cond.test(null, java.util.Map.of("level", "3", "mode", "skyblock")));

        var reg = Action.Registry.core().child();
        var hit = new java.util.concurrent.atomic.AtomicReference<String>();
        reg.registerPrefix("menu", (ctx, payload) -> hit.set(payload));
        ReactionPlan.compile(java.util.List.of(
                        new ReactionSpec.Conditional("{ok} == true",
                                java.util.List.of(new ReactionSpec.ActionLine("menu: shop_{tier}")),
                                java.util.List.of())), reg)
                .execute(EvalContext.of(null, null, java.util.Map.of("ok", "true", "tier", "vip")));
        assertEquals("shop_vip", hit.get());
    }

    @Test
    void messageBundleLintsMalformedMiniMessageOnLoad(@TempDir Path tempDir) throws Exception {
        Path langDir = tempDir.resolve("lang");
        Files.createDirectories(langDir);
        Files.writeString(langDir.resolve("zh_CN.yml"), """
                prefix: '<primary>[Test] </primary>'
                good: '<ok>成功 {val}</ok>'
                broken: "<click:run_command:'/is home'>忘记闭合点击"
                """, StandardCharsets.UTF_8);

        ConfigManager cm = ConfigManager.builder()
                .format(YamlFormat.create())
                .codecs(PaperCodecs::registerDefaults)
                .build();
        MessageBundle bundle = MessageBundle.builder(cm, langDir)
                .defaultLocale(java.util.Locale.SIMPLIFIED_CHINESE)
                .load();

        assertTrue(bundle.diagnostics().entries().stream().anyMatch(e -> e.message().contains("MiniMessage syntax warning")));
        assertTrue(bundle.hasKey(java.util.Locale.SIMPLIFIED_CHINESE, "good"));
    }
}
