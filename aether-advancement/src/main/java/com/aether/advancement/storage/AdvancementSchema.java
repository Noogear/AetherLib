package com.aether.advancement.storage;

import com.aether.database.annotation.Column;
import com.aether.database.annotation.Id;
import com.aether.database.annotation.Index;
import com.aether.database.annotation.Table;
import com.aether.database.annotation.TextSize;
import org.jetbrains.annotations.Nullable;

/**
 * Compile-time {@code @Table} APT schema records for {@code aether-advancement}, replacing
 * hand-written DDL across SQLite, MySQL, MariaDB, and PostgreSQL.
 */
final class AdvancementSchema {
    private AdvancementSchema() {}

    @Table("ach_progress")
    public record AchProgressRow(
            @Id @Column(value = "owner_type", length = 16) String ownerType,
            @Id @Column(value = "owner_id", length = 64) String ownerId,
            @Id @Column(value = "node_id", length = 96) String nodeId,
            @Column(value = "completed", defaultSql = "0") int completed,
            @Column(value = "completed_at", defaultSql = "0") long completedAt,
            @Column(value = "completed_by", length = 36) @Nullable String completedBy,
            @Column(value = "criteria_json", text = TextSize.NORMAL) @Nullable String criteriaJson,
            @Column(value = "version", defaultSql = "0") long version
    ) {}

    @Table("ach_claims")
    public record AchClaimRow(
            @Id @Column(value = "claim_scope", length = 16) String claimScope,
            @Id @Column(value = "claimer_id", length = 64) String claimerId,
            @Id @Column(value = "node_id", length = 96) String nodeId,
            @Column("claimed_at") long claimedAt,
            @Column(value = "claimed_by", length = 36) String claimedBy,
            @Column(value = "source_owner_id", length = 64) String sourceOwnerId,
            @Column(value = "delivery_channel", length = 16, defaultSql = "'direct'") String deliveryChannel
    ) {}

    @Table("ach_player_profile")
    @Index(name = "points", columns = {"total_points", "player_uuid"})
    public record AchPlayerProfileRow(
            @Id @Column(value = "player_uuid", length = 36) String playerUuid,
            @Column(value = "last_name", length = 32, defaultSql = "''") String lastName,
            @Column(value = "total_points", defaultSql = "0") int totalPoints,
            @Column(value = "completed_count", defaultSql = "0") int completedCount,
            @Column(value = "pinned_ref", length = 96) @Nullable String pinnedRef,
            @Column(value = "discovered_tabs_json", text = TextSize.NORMAL) @Nullable String discoveredTabsJson,
            @Column(value = "toast_muted", defaultSql = "0") int toastMuted
    ) {}

    @Table("ach_first_clears")
    public record AchFirstClearRow(
            @Id @Column(value = "node_id", length = 96) String nodeId,
            @Column(value = "winner_owner_type", length = 16) String winnerOwnerType,
            @Column(value = "winner_owner_id", length = 64) String winnerOwnerId,
            @Column(value = "winner_display_name", length = 64) String winnerDisplayName,
            @Column("achieved_at") long achievedAt
    ) {}

    @Table("ach_contributions")
    public record AchContributionRow(
            @Id @Column(value = "owner_type", length = 16) String ownerType,
            @Id @Column(value = "owner_id", length = 64) String ownerId,
            @Id @Column(value = "node_id", length = 96) String nodeId,
            @Id @Column(value = "player_uuid", length = 36) String playerUuid,
            @Column(value = "contributed_value", defaultSql = "0") double contributedValue
    ) {}
}
