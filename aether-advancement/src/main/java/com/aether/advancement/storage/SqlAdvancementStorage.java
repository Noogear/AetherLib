package com.aether.advancement.storage;

import com.aether.advancement.model.FirstClearRecord;
import com.aether.advancement.model.ResetOptions;
import com.aether.database.AetherDatabase;
import com.aether.database.SqlDialect;
import com.aether.database.WriteBehindBatcher;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Function;
import java.util.function.UnaryOperator;
import java.util.stream.Collectors;

public final class SqlAdvancementStorage implements AdvancementStorage {
    private record ProgressKey(Owner owner, String nodeId) {}
    private record ClaimBucket(String scope, Object claimerKey) {}
    private record ContributionKey(Owner owner, String nodeId, UUID playerId) {}

    private final AetherDatabase database;
    private final String insertIgnore;
    private final String progressUpsert;
    private final String profileUpsert;
    private final String contributionUpsert;

    private final ConcurrentHashMap<Owner, ConcurrentHashMap<String, Progress>> progress = new ConcurrentHashMap<>();
    private final Set<Claim> claims = ConcurrentHashMap.newKeySet();
    private final ConcurrentHashMap<UUID, Profile> profiles = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, FirstClearRecord> firstClears = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Owner, ConcurrentHashMap<String, ConcurrentHashMap<UUID, Double>>> contributions = new ConcurrentHashMap<>();

    private final Set<Owner> loadedOwners = ConcurrentHashMap.newKeySet();
    private final Set<ClaimBucket> loadedClaims = ConcurrentHashMap.newKeySet();
    private final Set<UUID> loadedProfiles = ConcurrentHashMap.newKeySet();
    private final Set<Owner> loadedContributions = ConcurrentHashMap.newKeySet();

    private final ConcurrentHashMap<Owner, AtomicLong> ownerEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ClaimBucket, AtomicLong> claimEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, AtomicLong> profileEpochs = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Owner, AtomicLong> contributionEpochs = new ConcurrentHashMap<>();

    private final ConcurrentHashMap<Owner, Long> pendingOwnerEvictions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<ClaimBucket, Long> pendingClaimEvictions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<UUID, Long> pendingProfileEvictions = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<Owner, Long> pendingContributionEvictions = new ConcurrentHashMap<>();

    private final Object loadLock = new Object();
    private final WriteBehindBatcher<ProgressKey, Optional<Progress>> progressWrites = new WriteBehindBatcher<>();
    private final WriteBehindBatcher<UUID, Profile> profileWrites = new WriteBehindBatcher<>();
    private final WriteBehindBatcher<ContributionKey, Optional<Double>> contributionWrites = new WriteBehindBatcher<>();
    private final AtomicLong leaderboardVersion = new AtomicLong();
    private final AtomicLong teamLeaderboardVersion = new AtomicLong();

    public SqlAdvancementStorage(AetherDatabase database) throws SQLException {
        this.database = Objects.requireNonNull(database, "database");
        boolean mysql = database.dialect() == SqlDialect.MYSQL || database.dialect() == SqlDialect.MARIADB;
        boolean useAlias = database.dialect() == SqlDialect.MYSQL;
        this.insertIgnore = mysql ? "INSERT IGNORE" : "INSERT OR IGNORE";
        this.progressUpsert = """
                INSERT INTO {{ach_progress}} (owner_type,owner_id,node_id,completed,completed_at,completed_by,criteria_json,version)
                VALUES (:type,:owner,:node,:done,:at,:by,:criteria,:version)
                """ + upsert(mysql, useAlias, "owner_type,owner_id,node_id",
                "completed", "completed_at", "completed_by", "criteria_json", "version");
        this.profileUpsert = """
                INSERT INTO {{ach_player_profile}} (player_uuid,last_name,total_points,completed_count,pinned_ref,discovered_tabs_json,toast_muted)
                VALUES (:id,:name,:points,:count,:pinned,:discovered,:muted)
                """ + upsert(mysql, useAlias, "player_uuid", "last_name", "total_points", "completed_count",
                "pinned_ref", "discovered_tabs_json", "toast_muted");
        this.contributionUpsert = """
                INSERT INTO {{ach_contributions}} (owner_type,owner_id,node_id,player_uuid,contributed_value)
                VALUES (:type,:owner,:node,:player,:val)
                """ + upsert(mysql, useAlias, "owner_type,owner_id,node_id,player_uuid", "contributed_value");
        AdvancementTables.migrate(database);
        preloadFirstClears();
    }

    private static String upsert(boolean mysql, boolean useAlias, String primary, String... columns) {
        if (!mysql) {
            return "ON CONFLICT (" + primary + ") DO UPDATE SET "
                    + Arrays.stream(columns).map(col -> col + "=excluded." + col).collect(Collectors.joining(", "));
        }
        return (useAlias ? "AS _v " : "") + "ON DUPLICATE KEY UPDATE "
                + Arrays.stream(columns)
                        .map(col -> col + "=" + (useAlias ? "_v." + col : "VALUES(" + col + ")"))
                        .collect(Collectors.joining(", "));
    }

    private void preloadFirstClears() throws SQLException {
        database.read(session -> {
            session.sql("""
                    SELECT node_id,winner_owner_type,winner_owner_id,winner_display_name,achieved_at
                    FROM {{ach_first_clears}}
                    """).forEach(row -> {
                ScopeType type = ScopeType.valueOf(row.getString(2));
                Object key = ScopedStateStore.parseScopeKey(type, row.getString(3));
                String nodeId = row.getString(1);
                firstClears.put(nodeId, new FirstClearRecord(nodeId, type, key, row.getString(4), row.getLong(5)));
            });
            return null;
        });
    }

    private <K> void touch(K key, ConcurrentHashMap<K, AtomicLong> epochs, ConcurrentHashMap<K, Long> pending) {
        AtomicLong epoch = epochs.get(key);
        if (epoch == null) {
            epoch = epochs.computeIfAbsent(key, _ -> new AtomicLong());
        }
        epoch.incrementAndGet();
        if (!pending.isEmpty()) {
            pending.remove(key);
        }
    }

    private void ensureOwnerLoaded(Owner owner) {
        touch(owner, ownerEpochs, pendingOwnerEvictions);
        if (loadedOwners.contains(owner)) return;
        synchronized (loadLock) {
            ensureOwnerLoadedLocked(owner);
        }
    }

    private void ensureOwnerLoadedLocked(Owner owner) {
        touch(owner, ownerEpochs, pendingOwnerEvictions);
        if (loadedOwners.contains(owner)) return;
        try {
            var loaded = new ConcurrentHashMap<String, Progress>();
            database.read(session -> {
                session.sql("""
                        SELECT node_id,completed_at,completed_by,criteria_json,version
                        FROM {{ach_progress}} WHERE owner_type=:type AND owner_id=:owner
                        """).bind("type", owner.type().name()).bind("owner", owner.serializedId()).forEach(row -> {
                    String actor = row.getString("completed_by");
                    var value = new Progress(criteria(row.getString("criteria_json")), row.getLong("completed_at"),
                            actor == null ? null : UUID.fromString(actor), row.getLong("version"));
                    loaded.put(row.getString("node_id"), value);
                });
                return null;
            });
            if (!loaded.isEmpty()) {
                progress.compute(owner, (_, existing) -> {
                    if (existing == null) return loaded;
                    loaded.forEach(existing::putIfAbsent);
                    return existing;
                });
            }
        } catch (SQLException error) {
            throw new IllegalStateException("Failed to load advancement progress for " + owner, error);
        }
        loadedOwners.add(owner);
    }

    private void ensureClaimsLoaded(ClaimBucket bucket) {
        touch(bucket, claimEpochs, pendingClaimEvictions);
        if (loadedClaims.contains(bucket)) return;
        synchronized (loadLock) {
            ensureClaimsLoadedLocked(bucket);
        }
    }

    private void ensureClaimsLoadedLocked(ClaimBucket bucket) {
        touch(bucket, claimEpochs, pendingClaimEvictions);
        if (loadedClaims.contains(bucket)) return;
        try {
            String claimerId = ScopedStateStore.formatScopeKey(bucket.claimerKey());
            database.read(session -> {
                session.sql("""
                        SELECT node_id FROM {{ach_claims}}
                        WHERE claim_scope=:scope AND claimer_id=:claimer
                        """).bind("scope", bucket.scope()).bind("claimer", claimerId).forEach(row ->
                        claims.add(new Claim(bucket.scope(), bucket.claimerKey(), row.getString(1))));
                return null;
            });
        } catch (SQLException error) {
            throw new IllegalStateException("Failed to load advancement claims for " + bucket, error);
        }
        loadedClaims.add(bucket);
    }

    private void ensureProfileLoaded(UUID player) {
        touch(player, profileEpochs, pendingProfileEvictions);
        if (loadedProfiles.contains(player)) return;
        synchronized (loadLock) {
            ensureProfileLoadedLocked(player);
        }
    }

    private void ensureProfileLoadedLocked(UUID player) {
        touch(player, profileEpochs, pendingProfileEvictions);
        if (loadedProfiles.contains(player)) return;
        try {
            database.read(session -> {
                session.sql("SELECT * FROM {{ach_player_profile}} WHERE player_uuid=:id")
                        .bind("id", player.toString()).forEach(row -> {
                            var profile = new Profile(player, row.getString("last_name"), row.getInt("total_points"),
                                    row.getInt("completed_count"), row.getString("pinned_ref"),
                                    discovered(row.getString("discovered_tabs_json")), row.getBoolean("toast_muted"));
                            profiles.putIfAbsent(player, profile);
                        });
                return null;
            });
        } catch (SQLException error) {
            throw new IllegalStateException("Failed to load advancement profile for " + player, error);
        }
        loadedProfiles.add(player);
    }

    private void ensureContributionsLoaded(Owner owner) {
        touch(owner, contributionEpochs, pendingContributionEvictions);
        if (loadedContributions.contains(owner)) return;
        synchronized (loadLock) {
            ensureContributionsLoadedLocked(owner);
        }
    }

    private void ensureContributionsLoadedLocked(Owner owner) {
        touch(owner, contributionEpochs, pendingContributionEvictions);
        if (loadedContributions.contains(owner)) return;
        try {
            var loaded = new ConcurrentHashMap<String, ConcurrentHashMap<UUID, Double>>();
            database.read(session -> {
                session.sql("""
                        SELECT node_id,player_uuid,contributed_value
                        FROM {{ach_contributions}} WHERE owner_type=:type AND owner_id=:owner
                        """).bind("type", owner.type().name()).bind("owner", owner.serializedId()).forEach(row -> {
                    String nodeId = row.getString(1);
                    UUID playerId = UUID.fromString(row.getString(2));
                    double value = row.getDouble(3);
                    loaded.computeIfAbsent(nodeId, _ -> new ConcurrentHashMap<>()).put(playerId, value);
                });
                return null;
            });
            if (!loaded.isEmpty()) {
                contributions.compute(owner, (_, existing) -> {
                    if (existing == null) return loaded;
                    loaded.forEach((nodeId, players) -> {
                        var target = existing.computeIfAbsent(nodeId, _ -> new ConcurrentHashMap<>());
                        players.forEach(target::putIfAbsent);
                    });
                    return existing;
                });
            }
        } catch (SQLException error) {
            throw new IllegalStateException("Failed to load advancement contributions for " + owner, error);
        }
        loadedContributions.add(owner);
    }

    @Override
    public void evictOwner(@Nullable Owner owner) {
        if (owner == null) return;
        synchronized (loadLock) {
            if (loadedOwners.contains(owner)) {
                pendingOwnerEvictions.put(owner, ownerEpochs.computeIfAbsent(owner, _ -> new AtomicLong()).get());
            }
            if (loadedContributions.contains(owner)) {
                pendingContributionEvictions.put(owner, contributionEpochs.computeIfAbsent(owner, _ -> new AtomicLong()).get());
            }
            if (owner.type() == ScopeType.ISLAND || owner.type() == ScopeType.TEAM) {
                var bucket = new ClaimBucket(owner.type().name(), owner.scopeKey());
                if (loadedClaims.contains(bucket)) {
                    pendingClaimEvictions.put(bucket, claimEpochs.computeIfAbsent(bucket, _ -> new AtomicLong()).get());
                }
            }
        }
    }

    @Override
    public void evictPlayer(UUID player) {
        synchronized (loadLock) {
            if (loadedProfiles.contains(player)) {
                pendingProfileEvictions.put(player, profileEpochs.computeIfAbsent(player, _ -> new AtomicLong()).get());
            }
            for (var bucket : List.of(new ClaimBucket("PLAYER", player), new ClaimBucket("MILESTONE", player))) {
                if (loadedClaims.contains(bucket)) {
                    pendingClaimEvictions.put(bucket, claimEpochs.computeIfAbsent(bucket, _ -> new AtomicLong()).get());
                }
            }
        }
        evictOwner(new Owner(ScopeType.PLAYER, player));
    }

    @Override
    public boolean isOwnerLoaded(Owner owner) {
        return loadedOwners.contains(owner);
    }

    @Override
    public boolean isProfileLoaded(UUID player) {
        return loadedProfiles.contains(player);
    }

    @Override
    public @Nullable Progress progress(@Nullable Owner owner, String node) {
        if (owner == null) return null;
        ensureOwnerLoaded(owner);
        var entries = progress.get(owner);
        if (entries == null && !loadedOwners.contains(owner)) {
            synchronized (loadLock) {
                ensureOwnerLoadedLocked(owner);
                entries = progress.get(owner);
            }
        }
        return entries == null ? null : entries.get(node);
    }

    @Override
    public Profile profile(UUID player) {
        ensureProfileLoaded(player);
        var profile = profiles.get(player);
        if (profile == null && !loadedProfiles.contains(player)) {
            synchronized (loadLock) {
                ensureProfileLoadedLocked(player);
                profile = profiles.get(player);
            }
        }
        return profile == null ? Profile.empty(player) : profile;
    }

    @Override
    public void profile(Profile next) {
        ensureProfileLoaded(next.player());
        var previous = profiles.put(next.player(), next);
        profileWrites.markDirty(next.player(), next);
        touch(next.player(), profileEpochs, pendingProfileEvictions);
        if (previous == null || previous.completed() != next.completed() || previous.points() != next.points()
                || !previous.name().equals(next.name())) {
            leaderboardVersion.incrementAndGet();
        }
    }

    @Override
    public long leaderboardVersion() { return leaderboardVersion.get(); }

    @Override
    public long teamLeaderboardVersion() { return teamLeaderboardVersion.get(); }

    @Override
    public @Nullable Progress update(Owner owner, String node, UnaryOperator<@Nullable Progress> change) {
        ensureOwnerLoaded(owner);
        boolean[] doneChanged = {false};
        var entries = progress.compute(owner, (_, existing) -> {
            var map = existing == null ? new ConcurrentHashMap<String, Progress>() : existing;
            map.compute(node, (_, old) -> {
                var updated = change.apply(old);
                if (updated != old) {
                    progressWrites.markDirty(new ProgressKey(owner, node), Optional.ofNullable(updated));
                    touch(owner, ownerEpochs, pendingOwnerEvictions);
                    boolean wasDone = old != null && old.done();
                    boolean nowDone = updated != null && updated.done();
                    if (wasDone != nowDone) doneChanged[0] = true;
                }
                return updated;
            });
            return map;
        });
        if (doneChanged[0] && (owner.type() == ScopeType.ISLAND || owner.type() == ScopeType.TEAM)) {
            teamLeaderboardVersion.incrementAndGet();
        }
        return entries.get(node);
    }

    @Override
    public void addContribution(Owner owner, String nodeId, UUID playerId, double delta) {
        if (!Double.isFinite(delta) || delta <= 0) return;
        ensureContributionsLoaded(owner);
        var byNode = contributions.computeIfAbsent(owner, _ -> new ConcurrentHashMap<>());
        var byPlayer = byNode.computeIfAbsent(nodeId, _ -> new ConcurrentHashMap<>());
        double total = byPlayer.merge(playerId, delta, Double::sum);
        contributionWrites.markDirty(new ContributionKey(owner, nodeId, playerId), Optional.of(total));
        touch(owner, contributionEpochs, pendingContributionEvictions);
    }

    @Override
    public double contribution(Owner owner, String nodeId, UUID playerId) {
        ensureContributionsLoaded(owner);
        var byNode = contributions.get(owner);
        if (byNode == null && !loadedContributions.contains(owner)) {
            synchronized (loadLock) {
                ensureContributionsLoadedLocked(owner);
                byNode = contributions.get(owner);
            }
        }
        if (byNode == null) return 0.0;
        var byPlayer = byNode.get(nodeId);
        return byPlayer == null ? 0.0 : byPlayer.getOrDefault(playerId, 0.0);
    }

    @Override
    public Map<UUID, Double> contributions(Owner owner, String nodeId) {
        ensureContributionsLoaded(owner);
        var byNode = contributions.get(owner);
        if (byNode == null && !loadedContributions.contains(owner)) {
            synchronized (loadLock) {
                ensureContributionsLoadedLocked(owner);
                byNode = contributions.get(owner);
            }
        }
        if (byNode == null) return Map.of();
        var byPlayer = byNode.get(nodeId);
        return byPlayer == null || byPlayer.isEmpty() ? Map.of() : Map.copyOf(byPlayer);
    }

    @Override
    public synchronized void reset(Owner owner, ResetOptions options) throws SQLException {
        Objects.requireNonNull(owner, "owner");
        Objects.requireNonNull(options, "options");
        // Flush any unrelated pending writes first so ordering is strictly preserved.
        flush();
        String ownerType = owner.type().name();
        String ownerId = owner.serializedId();
        String targetNode = options.nodeId();

        if (targetNode == null) {
            progress.remove(owner);
            if (options.includeContributions()) {
                contributions.remove(owner);
            }
            database.transaction(session -> {
                session.exec("DELETE FROM {{ach_progress}} WHERE owner_type=:type AND owner_id=:owner")
                        .bind("type", ownerType).bind("owner", ownerId).execute();
                if (options.includeContributions()) {
                    session.exec("DELETE FROM {{ach_contributions}} WHERE owner_type=:type AND owner_id=:owner")
                            .bind("type", ownerType).bind("owner", ownerId).execute();
                }
                return null;
            });
            if (options.includeClaims()) {
                clearClaims(ownerType, owner.scopeKey(), null);
                if (owner.type() == ScopeType.PLAYER) {
                    clearClaims("MILESTONE", owner.scopeKey(), null);
                }
            }
        } else {
            var map = progress.get(owner);
            if (map != null) map.remove(targetNode);
            if (options.includeContributions()) {
                var byNode = contributions.get(owner);
                if (byNode != null) byNode.remove(targetNode);
            }
            database.transaction(session -> {
                session.exec("DELETE FROM {{ach_progress}} WHERE owner_type=:type AND owner_id=:owner AND node_id=:node")
                        .bind("type", ownerType).bind("owner", ownerId).bind("node", targetNode).execute();
                if (options.includeContributions()) {
                    session.exec("DELETE FROM {{ach_contributions}} WHERE owner_type=:type AND owner_id=:owner AND node_id=:node")
                            .bind("type", ownerType).bind("owner", ownerId).bind("node", targetNode).execute();
                }
                return null;
            });
            if (options.includeClaims()) {
                clearClaims(ownerType, owner.scopeKey(), targetNode);
            }
        }
        touch(owner, ownerEpochs, pendingOwnerEvictions);
        if (options.includeContributions()) {
            touch(owner, contributionEpochs, pendingContributionEvictions);
        }
        if (owner.type() == ScopeType.PLAYER) {
            leaderboardVersion.incrementAndGet();
        } else if (owner.type() == ScopeType.ISLAND || owner.type() == ScopeType.TEAM) {
            teamLeaderboardVersion.incrementAndGet();
        }
    }

    @Override
    public boolean claimed(Claim claim) {
        var bucket = new ClaimBucket(claim.scope(), claim.claimerKey());
        ensureClaimsLoaded(bucket);
        if (!loadedClaims.contains(bucket)) {
            synchronized (loadLock) {
                ensureClaimsLoadedLocked(bucket);
            }
        }
        return claims.contains(claim);
    }

    @Override
    public boolean reserve(Claim claim, UUID player, Object sourceOwnerKey, String channel, long at) throws SQLException {
        var bucket = new ClaimBucket(claim.scope(), claim.claimerKey());
        ensureClaimsLoaded(bucket);
        if (claims.contains(claim)) return false;
        int rows = database.transaction(session -> session.exec(insertIgnore + """
                 INTO {{ach_claims}} (claim_scope,claimer_id,node_id,claimed_at,claimed_by,source_owner_id,delivery_channel)
                 VALUES (:scope,:claimer,:node,:at,:by,:owner,:channel)
                """).bind("scope", claim.scope())
                .bind("claimer", claim.serializedClaimerId())
                .bind("node", claim.nodeId())
                .bind("at", at)
                .bind("by", player.toString())
                .bind("owner", ScopedStateStore.formatScopeKey(sourceOwnerKey))
                .bind("channel", channel)
                .execute());
        claims.add(claim);
        touch(bucket, claimEpochs, pendingClaimEvictions);
        return rows == 1;
    }

    @Override
    public boolean unreserve(Claim claim) throws SQLException {
        var bucket = new ClaimBucket(claim.scope(), claim.claimerKey());
        int rows = database.transaction(session -> session.exec("""
                DELETE FROM {{ach_claims}} WHERE claim_scope=:scope AND claimer_id=:claimer AND node_id=:node
                """).bind("scope", claim.scope())
                .bind("claimer", claim.serializedClaimerId())
                .bind("node", claim.nodeId())
                .execute());
        boolean removedMem = claims.remove(claim);
        touch(bucket, claimEpochs, pendingClaimEvictions);
        return rows > 0 || removedMem;
    }

    @Override
    public void clearClaims(String claimScope, Object claimerKey, @Nullable String nodeId) throws SQLException {
        Object normalized = Claim.normalizeClaimerKey(claimScope, claimerKey);
        String serialized = ScopedStateStore.formatScopeKey(normalized);
        var bucket = new ClaimBucket(claimScope, normalized);
        database.transaction(session -> {
            if (nodeId == null) {
                session.exec("DELETE FROM {{ach_claims}} WHERE claim_scope=:scope AND claimer_id=:claimer")
                        .bind("scope", claimScope).bind("claimer", serialized).execute();
            } else {
                session.exec("DELETE FROM {{ach_claims}} WHERE claim_scope=:scope AND claimer_id=:claimer AND node_id=:node")
                        .bind("scope", claimScope).bind("claimer", serialized).bind("node", nodeId).execute();
            }
            return null;
        });
        if (nodeId == null) {
            claims.removeIf(c -> c.scope().equals(claimScope) && c.claimerKey().equals(normalized));
        } else {
            claims.remove(new Claim(claimScope, normalized, nodeId));
        }
        touch(bucket, claimEpochs, pendingClaimEvictions);
    }

    @Override
    public boolean recordFirstClear(String nodeId, Owner owner, String displayName, long achievedAt) throws SQLException {
        if (firstClears.containsKey(nodeId)) return false;
        String safeName = displayName == null ? "" : displayName.substring(0, Math.min(64, displayName.length()));
        int rows = database.transaction(session -> session.exec(insertIgnore + """
                 INTO {{ach_first_clears}} (node_id,winner_owner_type,winner_owner_id,winner_display_name,achieved_at)
                 VALUES (:node,:type,:id,:name,:at)
                """).bind("node", nodeId)
                .bind("type", owner.type().name())
                .bind("id", owner.serializedId())
                .bind("name", safeName)
                .bind("at", achievedAt)
                .execute());
        if (rows == 1) {
            firstClears.put(nodeId, new FirstClearRecord(nodeId, owner.type(), owner.scopeKey(), safeName, achievedAt));
            return true;
        }
        // Another thread/instance won the race; hydrate cache if absent.
        if (!firstClears.containsKey(nodeId)) {
            database.read(session -> session.sql("""
                    SELECT winner_owner_type,winner_owner_id,winner_display_name,achieved_at
                    FROM {{ach_first_clears}} WHERE node_id=:node
                    """).bind("node", nodeId).first(row -> {
                ScopeType type = ScopeType.valueOf(row.getString(1));
                Object key = ScopedStateStore.parseScopeKey(type, row.getString(2));
                return new FirstClearRecord(nodeId, type, key, row.getString(3), row.getLong(4));
            })).ifPresent(record -> firstClears.putIfAbsent(nodeId, record));
        }
        return false;
    }

    @Override
    public Optional<FirstClearRecord> firstClear(String nodeId) {
        return Optional.ofNullable(firstClears.get(nodeId));
    }

    @Override
    public Map<String, FirstClearRecord> firstClears() {
        return Map.copyOf(firstClears);
    }

    @Override
    public boolean clearFirstClear(String nodeId) throws SQLException {
        int rows = database.transaction(session -> session.exec(
                "DELETE FROM {{ach_first_clears}} WHERE node_id=:node"
        ).bind("node", nodeId).execute());
        FirstClearRecord removed = firstClears.remove(nodeId);
        return rows > 0 || removed != null;
    }

    @Override
    public Leaderboard leaderboard(int limit) throws SQLException {
        return database.read(session -> {
            var top = new ArrayList<Profile>(Math.max(0, limit));
            var ranks = new HashMap<UUID, Integer>();
            session.sql("""
                    SELECT player_uuid,last_name,total_points,completed_count FROM {{ach_player_profile}}
                    WHERE completed_count>0 ORDER BY total_points DESC, player_uuid
                    """).forEach(row -> {
                UUID id = UUID.fromString(row.getString(1));
                int rank = ranks.size() + 1;
                ranks.put(id, rank);
                if (rank <= limit) {
                    top.add(new Profile(id, row.getString(2), row.getInt(3), row.getInt(4), null, Set.of(), false));
                }
            });
            return new Leaderboard(top, ranks);
        });
    }

    @Override
    public TeamLeaderboard teamLeaderboard(ScopeType scopeType, Map<String, Integer> nodePoints,
                                           Function<Object, String> nameResolver, int limit) throws SQLException {
        Objects.requireNonNull(scopeType, "scopeType");
        Map<Object, int[]> totals = new HashMap<>();
        database.read(session -> {
            session.sql("""
                    SELECT owner_id,node_id FROM {{ach_progress}}
                    WHERE owner_type=:type AND completed=1
                    """).bind("type", scopeType.name()).forEach(row -> {
                Object key = ScopedStateStore.parseScopeKey(scopeType, row.getString(1));
                int pts = nodePoints.getOrDefault(row.getString(2), 0);
                int[] acc = totals.computeIfAbsent(key, _ -> new int[2]);
                acc[0] = (int) Math.min((long) Integer.MAX_VALUE, (long) acc[0] + pts);
                acc[1]++;
            });
            return null;
        });
        if (totals.isEmpty()) return TeamLeaderboard.EMPTY;
        var sorted = new ArrayList<Map.Entry<Object, int[]>>(totals.entrySet());
        sorted.sort(Comparator.<Map.Entry<Object, int[]>>comparingInt(e -> e.getValue()[0]).reversed()
                .thenComparing(Comparator.<Map.Entry<Object, int[]>>comparingInt(e -> e.getValue()[1]).reversed())
                .thenComparing(e -> ScopedStateStore.formatScopeKey(e.getKey())));
        var top = new ArrayList<TeamEntry>(Math.min(Math.max(0, limit), sorted.size()));
        var ranks = new HashMap<Object, Integer>(sorted.size());
        for (int i = 0; i < sorted.size(); i++) {
            var entry = sorted.get(i);
            int rank = i + 1;
            ranks.put(entry.getKey(), rank);
            if (rank <= limit) {
                String name = nameResolver == null ? ScopedStateStore.formatScopeKey(entry.getKey())
                        : nameResolver.apply(entry.getKey());
                top.add(new TeamEntry(scopeType, entry.getKey(), name, entry.getValue()[0], entry.getValue()[1]));
            }
        }
        return new TeamLeaderboard(top, ranks);
    }

    @Override
    public synchronized boolean flush() throws SQLException {
        Map<Owner, Long> ownerEvict;
        Map<ClaimBucket, Long> claimEvict;
        Map<UUID, Long> profileEvict;
        Map<Owner, Long> contribEvict;
        synchronized (loadLock) {
            ownerEvict = pendingOwnerEvictions.isEmpty() ? Map.of() : Map.copyOf(pendingOwnerEvictions);
            claimEvict = pendingClaimEvictions.isEmpty() ? Map.of() : Map.copyOf(pendingClaimEvictions);
            profileEvict = pendingProfileEvictions.isEmpty() ? Map.of() : Map.copyOf(pendingProfileEvictions);
            contribEvict = pendingContributionEvictions.isEmpty() ? Map.of() : Map.copyOf(pendingContributionEvictions);
        }
        boolean hasWrites = progressWrites.isDirty() || profileWrites.isDirty() || contributionWrites.isDirty();
        if (!hasWrites && ownerEvict.isEmpty() && claimEvict.isEmpty() && profileEvict.isEmpty() && contribEvict.isEmpty()) {
            return false;
        }
        if (hasWrites) {
            var progressBatch = progressWrites.drainAll();
            var profileBatch = profileWrites.drainAll();
            var contribBatch = contributionWrites.drainAll();
            try {
                database.transaction(session -> {
                    for (var entry : progressBatch.entrySet()) {
                        var key = entry.getKey();
                        var value = entry.getValue().orElse(null);
                        var statement = session.exec(value == null ? """
                                DELETE FROM {{ach_progress}} WHERE owner_type=:type AND owner_id=:owner AND node_id=:node
                                """ : progressUpsert)
                                .bind("type", key.owner.type().name())
                                .bind("owner", key.owner.serializedId())
                                .bind("node", key.nodeId);
                        if (value != null) {
                            statement.bind("done", value.done() ? 1 : 0)
                                    .bind("at", value.completedAt())
                                    .bind("by", value.completedBy() == null ? null : value.completedBy().toString())
                                    .bind("criteria", value.criteria().toString())
                                    .bind("version", value.version());
                        }
                        statement.execute();
                    }
                    for (var value : profileBatch.values()) {
                        session.exec(profileUpsert)
                                .bind("id", value.player().toString())
                                .bind("name", value.name())
                                .bind("points", value.points())
                                .bind("count", value.completed())
                                .bind("pinned", value.pinnedRef())
                                .bind("discovered", "[" + value.discovered().stream().sorted()
                                        .map(id -> "\"" + id + "\"").collect(Collectors.joining(",")) + "]")
                                .bind("muted", value.muted() ? 1 : 0)
                                .execute();
                    }
                    for (var entry : contribBatch.entrySet()) {
                        var key = entry.getKey();
                        var value = entry.getValue().orElse(null);
                        var statement = session.exec(value == null ? """
                                DELETE FROM {{ach_contributions}} WHERE owner_type=:type AND owner_id=:owner AND node_id=:node AND player_uuid=:player
                                """ : contributionUpsert)
                                .bind("type", key.owner.type().name())
                                .bind("owner", key.owner.serializedId())
                                .bind("node", key.nodeId)
                                .bind("player", key.playerId.toString());
                        if (value != null) {
                            statement.bind("val", value);
                        }
                        statement.execute();
                    }
                    return null;
                });
            } catch (SQLException | RuntimeException error) {
                progressWrites.restoreMissing(progressBatch);
                profileWrites.restoreMissing(profileBatch);
                contributionWrites.restoreMissing(contribBatch);
                throw error;
            }
        }
        if (!ownerEvict.isEmpty() || !claimEvict.isEmpty() || !profileEvict.isEmpty() || !contribEvict.isEmpty()) {
            synchronized (loadLock) {
                ownerEvict.forEach((owner, expected) -> {
                    var current = ownerEpochs.get(owner);
                    if (current != null && current.get() == expected && pendingOwnerEvictions.remove(owner, expected)) {
                        loadedOwners.remove(owner);
                        progress.remove(owner);
                    }
                });
                claimEvict.forEach((bucket, expected) -> {
                    var current = claimEpochs.get(bucket);
                    if (current != null && current.get() == expected && pendingClaimEvictions.remove(bucket, expected)) {
                        loadedClaims.remove(bucket);
                        claims.removeIf(c -> c.scope().equals(bucket.scope()) && c.claimerKey().equals(bucket.claimerKey()));
                    }
                });
                profileEvict.forEach((player, expected) -> {
                    var current = profileEpochs.get(player);
                    if (current != null && current.get() == expected && pendingProfileEvictions.remove(player, expected)) {
                        loadedProfiles.remove(player);
                        profiles.remove(player);
                    }
                });
                contribEvict.forEach((owner, expected) -> {
                    var current = contributionEpochs.get(owner);
                    if (current != null && current.get() == expected && pendingContributionEvictions.remove(owner, expected)) {
                        loadedContributions.remove(owner);
                        contributions.remove(owner);
                    }
                });
            }
        }
        return hasWrites;
    }

    private static List<Double> criteria(@Nullable String json) {
        if (json == null || json.isBlank() || json.equals("[]")) return List.of();
        var values = new ArrayList<Double>();
        for (String value : json.substring(1, json.length() - 1).split(",")) {
            values.add(Double.parseDouble(value.trim()));
        }
        return List.copyOf(values);
    }

    private static Set<String> discovered(@Nullable String json) {
        if (json == null || json.isBlank() || json.equals("[]")) return Set.of();
        return Set.copyOf(Arrays.asList(json.substring(1, json.length() - 1).replace("\"", "").split(",")));
    }

    @Override
    public void close() throws SQLException {
        flush();
    }
}
