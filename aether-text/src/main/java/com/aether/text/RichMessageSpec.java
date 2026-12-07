package com.aether.text;

import com.aether.text.placeholder.ExternalPlaceholderBackend;
import com.aether.text.placeholder.PlaceholderEvalScope;
import net.kyori.adventure.audience.Audience;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.OfflinePlayer;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.plugin.Plugin;
import org.jetbrains.annotations.Nullable;

import java.time.Duration;
import java.util.Locale;
import java.util.Objects;

/**
 * Multi-channel message specification with load-time pre-compiled {@link CompiledMessage}
 * templates across chat, actionbar, title/subtitle, bossbar, and sound channels.
 */
public final class RichMessageSpec {

    public static final long DEFAULT_FADE_IN_MS = 250L;
    public static final long DEFAULT_STAY_MS = 2000L;
    public static final long DEFAULT_FADE_OUT_MS = 500L;
    public static final long DEFAULT_BOSSBAR_DURATION_MS = 3000L;

    private final @Nullable CompiledMessage chat;
    private final @Nullable CompiledMessage actionbar;
    private final @Nullable CompiledMessage title;
    private final @Nullable CompiledMessage subtitle;
    private final long fadeInMs;
    private final long stayMs;
    private final long fadeOutMs;
    private final @Nullable SoundSpec sound;
    private final @Nullable CompiledMessage bossbar;
    private final BossBar.Color bossbarColor;
    private final BossBar.Overlay bossbarOverlay;
    private final float bossbarProgress;
    private final long bossbarDurationMs;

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
                null, BossBar.Color.PURPLE, BossBar.Overlay.PROGRESS, 1.0f, DEFAULT_BOSSBAR_DURATION_MS, null
        );
    }

    public RichMessageSpec(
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
        this(chat, actionbar, title, subtitle, fadeInMs, stayMs, fadeOutMs, sound,
                bossbar, bossbarColor, bossbarOverlay, bossbarProgress, bossbarDurationMs, null);
    }

    public RichMessageSpec(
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
            long bossbarDurationMs,
            @Nullable Locale locale
    ) {
        this.chat = compileOrNull(chat, locale);
        this.actionbar = compileOrNull(actionbar, locale);
        this.title = compileOrNull(title, locale);
        this.subtitle = compileOrNull(subtitle, locale);
        this.fadeInMs = Math.max(0L, fadeInMs);
        this.stayMs = Math.max(0L, stayMs);
        this.fadeOutMs = Math.max(0L, fadeOutMs);
        this.sound = sound;
        this.bossbar = compileOrNull(bossbar, locale);
        this.bossbarColor = bossbarColor != null ? bossbarColor : BossBar.Color.PURPLE;
        this.bossbarOverlay = bossbarOverlay != null ? bossbarOverlay : BossBar.Overlay.PROGRESS;
        this.bossbarProgress = Float.isFinite(bossbarProgress) ? Math.max(0.0f, Math.min(1.0f, bossbarProgress)) : 1.0f;
        this.bossbarDurationMs = Math.max(0L, bossbarDurationMs);
    }

    private static @Nullable CompiledMessage compileOrNull(@Nullable String raw, @Nullable Locale locale) {
        return (raw != null && !raw.isEmpty()) ? CompiledMessage.compile(raw, locale) : null;
    }

    public @Nullable String chat() {
        return chat != null ? chat.raw() : null;
    }

    public @Nullable CompiledMessage compiledChat() {
        return chat;
    }

    public @Nullable String actionbar() {
        return actionbar != null ? actionbar.raw() : null;
    }

    public @Nullable CompiledMessage compiledActionbar() {
        return actionbar;
    }

    public @Nullable String title() {
        return title != null ? title.raw() : null;
    }

    public @Nullable CompiledMessage compiledTitle() {
        return title;
    }

    public @Nullable String subtitle() {
        return subtitle != null ? subtitle.raw() : null;
    }

    public @Nullable CompiledMessage compiledSubtitle() {
        return subtitle;
    }

    public long fadeInMs() {
        return fadeInMs;
    }

    public long stayMs() {
        return stayMs;
    }

    public long fadeOutMs() {
        return fadeOutMs;
    }

    public @Nullable SoundSpec sound() {
        return sound;
    }

    public @Nullable String bossbar() {
        return bossbar != null ? bossbar.raw() : null;
    }

    public @Nullable CompiledMessage compiledBossbar() {
        return bossbar;
    }

    public BossBar.Color bossbarColor() {
        return bossbarColor;
    }

    public BossBar.Overlay bossbarOverlay() {
        return bossbarOverlay;
    }

    public float bossbarProgress() {
        return bossbarProgress;
    }

    public long bossbarDurationMs() {
        return bossbarDurationMs;
    }

    public boolean isEmpty() {
        return chat == null && actionbar == null && title == null && subtitle == null
                && bossbar == null && (sound == null || sound.isSilent());
    }

    public void deliver(@Nullable Audience audience, @Nullable Component prefix, TagResolver combinedResolver) {
        deliver(audience, null, prefix, combinedResolver, null, null, null, null);
    }

    public void deliver(
            @Nullable Audience audience,
            @Nullable Locale locale,
            @Nullable Component prefix,
            TagResolver combinedResolver,
            @Nullable Plugin plugin,
            @Nullable ExternalPlaceholderBackend externalBackend,
            @Nullable OfflinePlayer owner,
            @Nullable Player viewer
    ) {
        if (audience == null || isEmpty()) {
            return;
        }
        ExternalPlaceholderBackend effBackend = externalBackend != null ? externalBackend : AetherText.externalPlaceholderBackend();
        boolean useExternal = effBackend != null && effBackend.isAvailable();
        Runnable deliver = () -> {
            if (chat != null) {
                Component comp = chat.renderWithPrefix(locale, prefix, effBackend, owner, viewer, combinedResolver);
                if (!comp.equals(Component.empty())) {
                    audience.sendMessage(comp);
                }
            }
            if (actionbar != null) {
                audience.sendActionBar(actionbar.renderWithPrefix(locale, null, effBackend, owner, viewer, combinedResolver));
            }
            if (title != null || subtitle != null) {
                Component main = title != null
                        ? title.renderWithPrefix(locale, null, effBackend, owner, viewer, combinedResolver)
                        : Component.empty();
                Component sub = subtitle != null
                        ? subtitle.renderWithPrefix(locale, null, effBackend, owner, viewer, combinedResolver)
                        : Component.empty();
                Title.Times times = Title.Times.times(
                        Duration.ofMillis(fadeInMs),
                        Duration.ofMillis(stayMs),
                        Duration.ofMillis(fadeOutMs)
                );
                audience.showTitle(Title.title(main, sub, times));
            }
            if (bossbar != null) {
                Component barText = bossbar.renderWithPrefix(locale, null, effBackend, owner, viewer, combinedResolver);
                BossBar bar = BossBar.bossBar(barText, bossbarProgress, bossbarColor, bossbarOverlay);
                audience.showBossBar(bar);
                if (bossbarDurationMs > 0L && Bukkit.getServer() != null) {
                    Plugin ownerPlugin = plugin != null ? plugin : AetherText.plugin();
                    if (ownerPlugin != null && ownerPlugin.isEnabled()) {
                        long ticks = Math.max(1L, bossbarDurationMs / 50L);
                        if (audience instanceof Entity entity) {
                            entity.getScheduler().runDelayed(ownerPlugin, t -> audience.hideBossBar(bar), null, ticks);
                        } else {
                            Bukkit.getGlobalRegionScheduler().runDelayed(ownerPlugin, t -> audience.hideBossBar(bar), ticks);
                        }
                    }
                }
            }
            if (sound != null && !sound.isSilent()) {
                sound.play(audience);
            }
        };
        if (useExternal) PlaceholderEvalScope.run(deliver);
        else deliver.run();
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

    @Override
    public boolean equals(Object o) {
        if (this == o) return true;
        if (!(o instanceof RichMessageSpec other)) return false;
        return fadeInMs == other.fadeInMs
                && stayMs == other.stayMs
                && fadeOutMs == other.fadeOutMs
                && Float.compare(bossbarProgress, other.bossbarProgress) == 0
                && bossbarDurationMs == other.bossbarDurationMs
                && Objects.equals(chat, other.chat)
                && Objects.equals(actionbar, other.actionbar)
                && Objects.equals(title, other.title)
                && Objects.equals(subtitle, other.subtitle)
                && Objects.equals(sound, other.sound)
                && Objects.equals(bossbar, other.bossbar)
                && bossbarColor == other.bossbarColor
                && bossbarOverlay == other.bossbarOverlay;
    }

    @Override
    public int hashCode() {
        return Objects.hash(chat, actionbar, title, subtitle, fadeInMs, stayMs, fadeOutMs,
                sound, bossbar, bossbarColor, bossbarOverlay, bossbarProgress, bossbarDurationMs);
    }
}
