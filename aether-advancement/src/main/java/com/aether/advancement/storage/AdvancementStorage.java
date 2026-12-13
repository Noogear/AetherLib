package com.aether.advancement.storage;

import com.aether.advancement.model.FirstClearRecord;
import com.aether.advancement.model.ResetOptions;
import com.aether.trigger.scope.ScopeType;
import com.aether.trigger.state.ScopedStateStore;
import org.jetbrains.annotations.Nullable;

import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.function.Function;
import java.util.function.UnaryOperator;

public interface AdvancementStorage extends AutoCloseable {

    record Owner(ScopeType type, Object scopeKey) {
        public Owner {
            Objects.requireNonNull(type, "type");
            scopeKey = ScopedStateStore.normalizeScopeKey(type, scopeKey);
        }

        public String serializedId() {
            return ScopedStateStore.formatScopeKey(scopeKey);
        }
    }

    record Progress(List<Double> criteria, long completedAt, @Nullable UUID completedBy, long version) {
        public Progress {
            criteria = List.copyOf(criteria);
        }

        public boolean done() { return completedAt > 0; }
        public double current(int index) { return index < criteria.size() ? criteria.get(index) : 0; }
    }

    record Claim(String scope, Object claimerKey, String nodeId) {
        public Claim {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(nodeId, "nodeId");
            claimerKey = normalizeClaimerKey(scope, claimerKey);
        }

        public String serializedClaimerId() {
            return ScopedStateStore.formatScopeKey(claimerKey);
        }

        public static Object normalizeClaimerKey(String scope, Object key) {
            Objects.requireNonNull(scope, "scope");
            Objects.requireNonNull(key, "claimerKey");
            return switch (scope) {
                case "PLAYER", "MILESTONE" -> ScopedStateStore.normalizeScopeKey(ScopeType.PLAYER, key);
                case "ISLAND" -> ScopedStateStore.normalizeScopeKey(ScopeType.ISLAND, key);
                case "TEAM" -> ScopedStateStore.normalizeScopeKey(ScopeType.TEAM, key);
                case "SERVER" -> ScopedStateStore.normalizeScopeKey(ScopeType.SERVER, key);
                default -> key instanceof UUID uuid ? uuid : ScopedStateStore.parseScopeKey(ScopeType.TEAM, key.toString());
            };
        }
    }

    record Profile(UUID player, String name, int points, int completed, @Nullable String pinnedRef,
                   Set<String> discovered, boolean muted) {
        public Profile {
            Objects.requireNonNull(player, "player");
            name = name == null ? "" : name;
            discovered = discovered == null ? Set.of() : Set.copyOf(discovered);
        }

        public static Profile empty(UUID id) {
            return new Profile(id, "", 0, 0, null, Set.of(), false);
        }
    }

    record Leaderboard(List<Profile> top, Map<UUID, Integer> ranks) {
        public static final Leaderboard EMPTY = new Leaderboard(List.of(), Map.of());

        public Leaderboard {
            top = List.copyOf(top);
            ranks = Map.copyOf(ranks);
        }
    }

    record TeamEntry(ScopeType scopeType, Object scopeKey, String displayName, int points, int completedCount) {
        public TeamEntry {
            Objects.requireNonNull(scopeType, "scopeType");
            scopeKey = ScopedStateStore.normalizeScopeKey(scopeType, scopeKey);
            displayName = displayName == null ? "" : displayName;
        }
    }

    record TeamLeaderboard(List<TeamEntry> top, Map<Object, Integer> ranks) {
        public static final TeamLeaderboard EMPTY = new TeamLeaderboard(List.of(), Map.of());

        public TeamLeaderboard {
            top = List.copyOf(top);
            ranks = Map.copyOf(ranks);
        }
    }

    @Nullable Progress progress(@Nullable Owner owner, String nodeId);

    @Nullable Progress update(Owner owner, String nodeId, UnaryOperator<@Nullable Progress> change);

    Profile profile(UUID playerId);

    void profile(Profile next);

    boolean claimed(Claim claim);

    boolean reserve(Claim claim, UUID actorId, Object sourceOwnerKey, String channel, long at) throws SQLException;

    boolean unreserve(Claim claim) throws SQLException;

    void clearClaims(String claimScope, Object claimerKey, @Nullable String nodeId) throws SQLException;

    boolean recordFirstClear(String nodeId, Owner owner, String displayName, long achievedAt) throws SQLException;

    /** Non-blocking in-memory cache lookup for a node's first clear winner. */
    Optional<FirstClearRecord> firstClear(String nodeId);

    /** Non-blocking view of all cached first clear records. */
    Map<String, FirstClearRecord> firstClears();

    boolean clearFirstClear(String nodeId) throws SQLException;

    void addContribution(Owner owner, String nodeId, UUID playerId, double delta);

    double contribution(Owner owner, String nodeId, UUID playerId);

    Map<UUID, Double> contributions(Owner owner, String nodeId);

    void reset(Owner owner, ResetOptions options) throws SQLException;

    default void reset(Owner owner) throws SQLException {
        reset(owner, ResetOptions.all());
    }

    void evictOwner(@Nullable Owner owner);

    void evictPlayer(UUID playerId);

    boolean isOwnerLoaded(Owner owner);

    boolean isProfileLoaded(UUID playerId);

    long leaderboardVersion();

    long teamLeaderboardVersion();

    Leaderboard leaderboard(int limit) throws SQLException;

    TeamLeaderboard teamLeaderboard(ScopeType scopeType, Map<String, Integer> nodePoints,
                                    Function<Object, String> nameResolver, int limit) throws SQLException;

    boolean flush() throws SQLException;

    @Override
    void close() throws SQLException;
}
