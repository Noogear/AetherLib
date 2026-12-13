package com.aether.advancement.storage;

import com.aether.database.AetherDatabase;
import com.aether.database.SchemaMigration;
import com.aether.database.SchemaMigrator;

import java.sql.SQLException;
import java.util.List;

final class AdvancementTables {
    private AdvancementTables() {}

    static void migrate(AetherDatabase database) throws SQLException {
        SchemaMigrator.migrate(database, "advancement", List.of(SchemaMigration.of(1, session -> {
            session.exec("""
                    CREATE TABLE IF NOT EXISTS {{ach_progress}} (
                        owner_type VARCHAR(16) NOT NULL, owner_id VARCHAR(64) NOT NULL, node_id VARCHAR(96) NOT NULL,
                        completed TINYINT NOT NULL DEFAULT 0, completed_at BIGINT NOT NULL DEFAULT 0,
                        completed_by CHAR(36) NULL, criteria_json TEXT NULL, version BIGINT NOT NULL DEFAULT 0,
                        PRIMARY KEY (owner_type, owner_id, node_id)
                    )
                    """).execute();
            session.exec("""
                    CREATE TABLE IF NOT EXISTS {{ach_claims}} (
                        claim_scope VARCHAR(16) NOT NULL, claimer_id VARCHAR(64) NOT NULL, node_id VARCHAR(96) NOT NULL,
                        claimed_at BIGINT NOT NULL, claimed_by CHAR(36) NOT NULL, source_owner_id VARCHAR(64) NOT NULL,
                        delivery_channel VARCHAR(16) NOT NULL DEFAULT 'direct',
                        PRIMARY KEY (claim_scope, claimer_id, node_id)
                    )
                    """).execute();
            session.exec("""
                    CREATE TABLE IF NOT EXISTS {{ach_player_profile}} (
                        player_uuid CHAR(36) NOT NULL, last_name VARCHAR(32) NOT NULL DEFAULT '',
                        total_points INT NOT NULL DEFAULT 0, completed_count INT NOT NULL DEFAULT 0,
                        pinned_ref VARCHAR(96) NULL, discovered_tabs_json TEXT NULL,
                        toast_muted TINYINT NOT NULL DEFAULT 0,
                        PRIMARY KEY (player_uuid)
                    )
                    """).execute();
            session.exec("""
                    CREATE TABLE IF NOT EXISTS {{ach_first_clears}} (
                        node_id VARCHAR(96) NOT NULL, winner_owner_type VARCHAR(16) NOT NULL,
                        winner_owner_id VARCHAR(64) NOT NULL, winner_display_name VARCHAR(64) NOT NULL,
                        achieved_at BIGINT NOT NULL,
                        PRIMARY KEY (node_id)
                    )
                    """).execute();
            session.exec("""
                    CREATE TABLE IF NOT EXISTS {{ach_contributions}} (
                        owner_type VARCHAR(16) NOT NULL, owner_id VARCHAR(64) NOT NULL,
                        node_id VARCHAR(96) NOT NULL, player_uuid CHAR(36) NOT NULL,
                        contributed_value DOUBLE NOT NULL DEFAULT 0,
                        PRIMARY KEY (owner_type, owner_id, node_id, player_uuid)
                    )
                    """).execute();
            String profiles = session.table("ach_player_profile");
            SchemaMigrator.ensureIndex(session.rawConnection(), session.dialect(), profiles,
                    profiles + "_points", false, "total_points DESC", "player_uuid");
        })));
    }
}
