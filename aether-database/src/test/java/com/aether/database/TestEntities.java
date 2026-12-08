package com.aether.database;

import com.aether.database.annotation.BlobSize;
import com.aether.database.annotation.Codec;
import com.aether.database.annotation.Column;
import com.aether.database.annotation.Embedded;
import com.aether.database.annotation.EnumMode;
import com.aether.database.annotation.FkAction;
import com.aether.database.annotation.ForeignKey;
import com.aether.database.annotation.Id;
import com.aether.database.annotation.Index;
import com.aether.database.annotation.Table;
import com.aether.database.annotation.TextSize;
import com.aether.database.annotation.Unique;
import com.aether.database.annotation.Version;
import org.jetbrains.annotations.Nullable;

import java.math.BigInteger;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Types;
import java.time.Instant;
import java.time.LocalDate;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

public final class TestEntities {
    private TestEntities() {}

    public enum Status { ACTIVE, LOCKED, ARCHIVED }
    public enum Priority { LOW, NORMAL, HIGH }

    public record Point(String worldName, double x, double y, double z, float yaw, float pitch) {}
    public record BlockPos(String world, int x, int y, int z) {}
    public record TagValue(String value) {}

    public static final class StringMapCodec implements SqlCodec<Map<String, String>> {
        @Override
        public String sqlType(SqlDialect dialect, UuidStorageMode uuidMode) {
            return dialect.textType();
        }

        @Override
        public void write(PreparedStatement ps, int index, Map<String, String> value) throws SQLException {
            if (value == null || value.isEmpty()) {
                ps.setNull(index, Types.VARCHAR);
                return;
            }
            StringBuilder sb = new StringBuilder();
            value.forEach((k, v) -> {
                if (!sb.isEmpty()) sb.append('\n');
                sb.append(k).append('=').append(v);
            });
            ps.setString(index, sb.toString());
        }

        @Override
        public Map<String, String> read(ResultSet rs, int index) throws SQLException {
            String raw = rs.getString(index);
            if (raw == null || raw.isBlank()) return Map.of();
            Map<String, String> out = new LinkedHashMap<>();
            for (String line : raw.split("\n")) {
                int eq = line.indexOf('=');
                if (eq > 0) out.put(line.substring(0, eq), line.substring(eq + 1));
            }
            return out;
        }
    }

    public static final class TagValueCodec implements SqlCodec<TagValue> {
        @Override
        public String sqlType(SqlDialect dialect, UuidStorageMode uuidMode) {
            return dialect.varcharType(64);
        }

        @Override
        public void write(PreparedStatement ps, int index, TagValue value) throws SQLException {
            if (value == null) ps.setNull(index, Types.VARCHAR);
            else ps.setString(index, value.value());
        }

        @Override
        public TagValue read(ResultSet rs, int index) throws SQLException {
            String raw = rs.getString(index);
            return raw == null ? null : new TagValue(raw);
        }
    }

    @Table("sample_warps")
    @Unique({"island_id", "norm_name"})
    @Index(name = "public_cat", columns = {"is_public", "category"})
    public record SampleWarpRow(
            @Id UUID warpId,
            @Index UUID islandId,
            @Column(length = 64) String warpName,
            @Column(length = 64) String normName,
            @Column(length = 32, defaultSql = "'general'") String category,
            @Nullable @Column(length = 256) String description,
            @Embedded Point point,
            @Column(defaultSql = "0") boolean isPublic,
            @Column(defaultSql = "0") long visits,
            @Index @Nullable Instant sponsoredUntil,
            @Column(updatable = false) Instant createdAt,
            @Version Instant updatedAt
    ) {}

    @Table(value = "sample_favorites", withoutRowId = true)
    public record SampleFavoriteRow(
            @Id UUID playerId,
            @Id @Index @ForeignKey(target = SampleWarpRow.class, onDelete = FkAction.CASCADE) UUID warpId,
            @Column(updatable = false) Instant createdAt
    ) {}

    @Table("sample_logs")
    @Index(name = "owner_time", columns = {"owner_id", "created_at DESC"})
    public record SampleLogRow(
            @Id(autoIncrement = true) long seqId,
            UUID ownerId,
            @Column(length = 64) String action,
            @Nullable @Column(text = TextSize.NORMAL) String detail,
            long createdAt
    ) {}

    @Table("sample_rich")
    public record SampleRichRow(
            @Id UUID id,
            @Nullable @Embedded(prefix = "chest_") BlockPos linkedChest,
            Optional<String> bio,
            Status status,
            @Column(enumMode = EnumMode.ORDINAL) Priority priority,
            @Nullable BigInteger balance,
            @Nullable LocalDate resetDay,
            @Nullable @Column(blob = BlobSize.LONG) byte[] payload,
            @Nullable @Codec(StringMapCodec.class) Map<String, String> attrs,
            @Nullable @Codec TagValue tag
    ) {}
}
