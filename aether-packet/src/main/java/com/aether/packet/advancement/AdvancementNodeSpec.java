package com.aether.packet.advancement;

import com.github.retrooper.packetevents.protocol.item.ItemStack;
import net.kyori.adventure.text.Component;
import org.jetbrains.annotations.Nullable;

import java.util.Objects;

/**
 * Immutable, domain-agnostic specification for a single packet-driven advancement node.
 *
 * <p>When {@code requiredSteps > 1}, {@link PacketAdvancementService} generates {@code requiredSteps}
 * sequential criteria joined with AND requirements so the vanilla advancement UI renders a
 * {@code completedSteps/requiredSteps} progress counter natively.
 */
public record AdvancementNodeSpec(
        String id,
        @Nullable String parentId,
        Component title,
        Component description,
        @Nullable ItemStack icon,
        AdvancementFrame frame,
        @Nullable String background,
        float x,
        float y,
        boolean showToast,
        boolean hidden,
        int requiredSteps,
        int completedSteps,
        long completedEpochMs
) {
    public AdvancementNodeSpec {
        if (id == null || id.isBlank()) {
            throw new IllegalArgumentException("Advancement node id must not be blank");
        }
        Objects.requireNonNull(title, "title");
        Objects.requireNonNull(description, "description");
        frame = frame != null ? frame : AdvancementFrame.TASK;
        if (requiredSteps < 1) {
            requiredSteps = 1;
        }
        completedSteps = Math.max(0, Math.min(requiredSteps, completedSteps));
        if (completedEpochMs <= 0L) {
            completedEpochMs = 1L;
        }
    }

    public boolean isComplete() {
        return completedSteps >= requiredSteps;
    }

    /**
     * Checks whether two versions of the same node share identical display, topology, and criteria
     * structure (ignoring {@code completedSteps} and {@code completedEpochMs}).
     */
    public boolean sameStructure(AdvancementNodeSpec other) {
        if (other == null) {
            return false;
        }
        return id.equals(other.id)
                && Objects.equals(parentId, other.parentId)
                && title.equals(other.title)
                && description.equals(other.description)
                && Objects.equals(icon, other.icon)
                && frame == other.frame
                && Objects.equals(background, other.background)
                && Float.compare(x, other.x) == 0
                && Float.compare(y, other.y) == 0
                && showToast == other.showToast
                && hidden == other.hidden
                && requiredSteps == other.requiredSteps;
    }

    public boolean sameProgress(AdvancementNodeSpec other) {
        return other != null
                && requiredSteps == other.requiredSteps
                && completedSteps == other.completedSteps;
    }

    public AdvancementNodeSpec withShowToast(boolean value) {
        return value == showToast ? this : new AdvancementNodeSpec(
                id, parentId, title, description, icon, frame, background,
                x, y, value, hidden, requiredSteps, completedSteps, completedEpochMs
        );
    }

    public AdvancementNodeSpec withProgress(int completed, long epochMs) {
        return new AdvancementNodeSpec(
                id, parentId, title, description, icon, frame, background,
                x, y, showToast, hidden, requiredSteps, completed, epochMs
        );
    }

    public static Builder builder(String id) {
        return new Builder(id);
    }

    public static final class Builder {
        private final String id;
        private @Nullable String parentId;
        private Component title = Component.empty();
        private Component description = Component.empty();
        private @Nullable ItemStack icon;
        private AdvancementFrame frame = AdvancementFrame.TASK;
        private @Nullable String background;
        private float x;
        private float y;
        private boolean showToast;
        private boolean hidden;
        private int requiredSteps = 1;
        private int completedSteps;
        private long completedEpochMs = 1L;

        private Builder(String id) {
            this.id = id;
        }

        public Builder parent(@Nullable String parentId) { this.parentId = parentId; return this; }
        public Builder title(Component title) { this.title = title; return this; }
        public Builder description(Component description) { this.description = description; return this; }
        public Builder icon(@Nullable ItemStack icon) { this.icon = icon; return this; }
        public Builder frame(AdvancementFrame frame) { this.frame = frame; return this; }
        public Builder background(@Nullable String background) { this.background = background; return this; }
        public Builder position(float x, float y) { this.x = x; this.y = y; return this; }
        public Builder showToast(boolean showToast) { this.showToast = showToast; return this; }
        public Builder hidden(boolean hidden) { this.hidden = hidden; return this; }
        public Builder progress(int completedSteps, int requiredSteps) {
            this.completedSteps = completedSteps;
            this.requiredSteps = requiredSteps;
            return this;
        }
        public Builder completedEpochMs(long completedEpochMs) { this.completedEpochMs = completedEpochMs; return this; }

        public AdvancementNodeSpec build() {
            return new AdvancementNodeSpec(
                    id, parentId, title, description, icon, frame, background,
                    x, y, showToast, hidden, requiredSteps, completedSteps, completedEpochMs
            );
        }
    }
}
