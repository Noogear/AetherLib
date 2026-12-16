package com.aether.packet.hud;

import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Guarded Adventure {@link BossBar} mutator skipping sub-pixel progress deltas
 * ({@code < 0.005f} on vanilla's 182px bar, except exact {@code 0.0f}/{@code 1.0f} endpoint snaps)
 * and unchanged name/color/overlay updates to eliminate redundant BossBar packets.
 */
public final class CoalescedBossBar {

    public static final float DEFAULT_PROGRESS_EPSILON = 0.005f;

    private final float progressEpsilon;
    private @Nullable BossBar bar;
    private @Nullable Component lastTitle;
    private @Nullable BossBar.Color lastColor;
    private @Nullable BossBar.Overlay lastOverlay;
    private float lastProgress = Float.NaN;

    public CoalescedBossBar() {
        this(DEFAULT_PROGRESS_EPSILON);
    }

    public CoalescedBossBar(float progressEpsilon) {
        this.progressEpsilon = Math.max(0.0f, progressEpsilon);
    }

    public @Nullable BossBar bar() {
        return bar;
    }

    /**
     * Applies guarded updates to the underlying {@link BossBar}, creating a new instance if absent.
     *
     * @return the newly created {@link BossBar} if it must be shown to the viewer via {@code showBossBar},
     *         or {@code null} when an existing bar was updated in place.
     */
    public @Nullable BossBar apply(Component title, float progress, BossBar.Color color, BossBar.Overlay overlay) {
        Component safeTitle = title != null ? title : Component.empty();
        float clamped = Float.isFinite(progress) ? Math.max(0.0f, Math.min(1.0f, progress)) : 0.0f;
        BossBar.Color safeColor = color != null ? color : BossBar.Color.BLUE;
        BossBar.Overlay safeOverlay = overlay != null ? overlay : BossBar.Overlay.PROGRESS;

        BossBar existing = this.bar;
        if (existing == null) {
            BossBar created = BossBar.bossBar(safeTitle, clamped, safeColor, safeOverlay);
            this.bar = created;
            this.lastTitle = safeTitle;
            this.lastColor = safeColor;
            this.lastOverlay = safeOverlay;
            this.lastProgress = clamped;
            return created;
        }
        if (!Objects.equals(safeTitle, this.lastTitle)) {
            existing.name(safeTitle);
            this.lastTitle = safeTitle;
        }
        if (safeColor != this.lastColor) {
            existing.color(safeColor);
            this.lastColor = safeColor;
        }
        if (safeOverlay != this.lastOverlay) {
            existing.overlay(safeOverlay);
            this.lastOverlay = safeOverlay;
        }
        if (shouldUpdateProgress(this.lastProgress, clamped, progressEpsilon)) {
            existing.progress(clamped);
            this.lastProgress = clamped;
        }
        return null;
    }

    public static boolean shouldUpdateProgress(float previous, float next, float epsilon) {
        if (Float.isNaN(previous)) return true;
        boolean endpointSnap = (next == 0.0f || next == 1.0f) && next != previous;
        return endpointSnap || Math.abs(next - previous) >= epsilon;
    }

    /** Clears tracked state and returns the previously active {@link BossBar} (if any) to be hidden. */
    public @Nullable BossBar reset() {
        BossBar prev = this.bar;
        this.bar = null;
        this.lastTitle = null;
        this.lastColor = null;
        this.lastOverlay = null;
        this.lastProgress = Float.NaN;
        return prev;
    }
}
