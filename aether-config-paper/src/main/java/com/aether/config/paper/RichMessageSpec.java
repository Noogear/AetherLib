package com.aether.config.paper;

import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.MiniMessage;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.entity.Entity;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Locale;

/**
 * Multi-channel message specification allowing a single YAML language entry to dispatch
 * any combination of chat, actionbar, title/subtitle (with fade/stay timings), bossbar, and sound.
 */
public record RichMessageSpec(
        @Nullable String chat,
        @Nullable String actionbar,
        @Nullable String title,
        @Nullable String subtitle,
        long fadeInMs,
        long stayMs,
        long fadeOutMs,
        @Nullable SoundSpec sound,
        @Nullable String bossbar,
        BossBar.Color bossbarColor,
        BossBar.Overlay bossbarOverlay,
        float bossbarProgress,
        long bossbarDurationMs
) {
    private static final MiniMessage MM = MiniMessage.miniMessage();

    public static final long DEFAULT_FADE_IN_MS = 250L;
    public static final long DEFAULT_STAY_MS = 2000L;
    public static final long DEFAULT_FADE_OUT_MS = 500L;
    public static final long DEFAULT_BOSSBAR_DURATION_MS = 3000L;

    public RichMessageSpec(
            @Nullable String chat,
            @Nullable String actionbar,
            @Nullable String title,
            @Nullable String subtitle,
            long fadeInMs,
            long stayMs,
            long fadeOutMs,
            @Nullable SoundSpec sound
    ) {
        this(
                chat, actionbar, title, subtitle, fadeInMs, stayMs, fadeOutMs, sound,
                null, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS, 1.0f, DEFAULT_BOSSBAR_DURATION_MS
        );
    }

    public RichMessageSpec {
        chat = (chat != null && !chat.isEmpty()) ? chat : null;
        actionbar = (actionbar != null && !actionbar.isEmpty()) ? actionbar : null;
        title = (title != null && !title.isEmpty()) ? title : null;
        subtitle = (subtitle != null && !subtitle.isEmpty()) ? subtitle : null;
        fadeInMs = Math.max(0L, fadeInMs);
        stayMs = Math.max(0L, stayMs);
        fadeOutMs = Math.max(0L, fadeOutMs);
        bossbar = (bossbar != null && !bossbar.isEmpty()) ? bossbar : null;
        bossbarColor = bossbarColor != null ? bossbarColor : BossBar.Color.PURPLE;
        bossbarOverlay = bossbarOverlay != null ? bossbarOverlay : BossBar.Overlay.PROGRESS;
        bossbarProgress = Float.isFinite(bossbarProgress) ? Math.max(0.0f, Math.min(1.0f, bossbarProgress)) : 1.0f;
        bossbarDurationMs = Math.max(0L, bossbarDurationMs);
    }

    public boolean isEmpty() {
        return chat == null && actionbar == null && title == null && subtitle == null
                && bossbar == null && (sound == null || sound.isSilent());
    }

    public void deliver(@Nullable Audience audience, @Nullable String prefix, TagResolver combinedResolver) {
        deliver(audience, prefix, combinedResolver, null);
    }

    public void deliver(
            @Nullable Audience audience,
            @Nullable String prefix,
            TagResolver combinedResolver,
            @Nullable Plugin plugin
    ) {
        if (audience == null || isEmpty()) {
            return;
        }
        if (chat != null) {
            String body = chat;
            boolean suppressPrefix = body.contains("<noprefix>");
            if (suppressPrefix) {
                body = body.replace("<noprefix>", "");
            }
            if (!body.isEmpty()) {
                String pref = (suppressPrefix || prefix == null) ? "" : prefix;
                String full = (!pref.isEmpty() && !body.contains("<prefix>") && !body.contains("{prefix}"))
                        ? pref + body
                        : body;
                Component comp = MM.deserialize(MessageBundle.normalizePlaceholders(full, combinedResolver), combinedResolver);
                if (!comp.equals(Component.empty())) {
                    audience.sendMessage(comp);
                }
            }
        }
        if (actionbar != null) {
            Component ab = MM.deserialize(MessageBundle.normalizePlaceholders(actionbar, combinedResolver), combinedResolver);
            audience.sendActionBar(ab);
        }
        if (title != null || subtitle != null) {
            Component main = title != null
                    ? MM.deserialize(MessageBundle.normalizePlaceholders(title, combinedResolver), combinedResolver)
                    : Component.empty();
            Component sub = subtitle != null
                    ? MM.deserialize(MessageBundle.normalizePlaceholders(subtitle, combinedResolver), combinedResolver)
                    : Component.empty();
            Title.Times times = Title.Times.times(
                    Duration.ofMillis(fadeInMs),
                    Duration.ofMillis(stayMs),
                    Duration.ofMillis(fadeOutMs)
            );
            audience.showTitle(Title.title(main, sub, times));
        }
        if (bossbar != null) {
            Component barText = MM.deserialize(MessageBundle.normalizePlaceholders(bossbar, combinedResolver), combinedResolver);
            BossBar bar = BossBar.bossBar(barText, bossbarProgress, bossbarColor, bossbarOverlay);
            audience.showBossBar(bar);
            if (bossbarDurationMs > 0L && Bukkit.getServer() != null) {
                Plugin owner = plugin != null ? plugin : findFirstEnabledPlugin();
                long ticks = Math.max(1L, bossbarDurationMs / 50L);
                if (owner != null) {
                    if (audience instanceof Entity entity) {
                        entity.getScheduler().runDelayed(owner, t -> audience.hideBossBar(bar), null, ticks);
                    } else {
                        Bukkit.getGlobalRegionScheduler().runDelayed(owner, t -> audience.hideBossBar(bar), ticks);
                    }
                }
            }
        }
        if (sound != null && !sound.isSilent()) {
            sound.play(audience);
        }
    }

    public static BossBar.Color parseBossBarColor(@Nullable String raw, BossBar.Color fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return BossBar.Color.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    public static BossBar.Overlay parseBossBarOverlay(@Nullable String raw, BossBar.Overlay fallback) {
        if (raw == null || raw.isBlank()) {
            return fallback;
        }
        try {
            return BossBar.Overlay.valueOf(raw.trim().toUpperCase(Locale.ROOT).replace('-', '_'));
        } catch (IllegalArgumentException ex) {
            return fallback;
        }
    }

    private static @Nullable Plugin findFirstEnabledPlugin() {
        for (Plugin p : Bukkit.getPluginManager().getPlugins()) {
            if (p.isEnabled()) {
                return p;
            }
        }
        return null;
    }
}
