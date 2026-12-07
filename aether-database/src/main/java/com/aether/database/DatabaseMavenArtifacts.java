package com.aether.database;

import java.util.List;

/**
 * Canonical Maven coordinates for optional SQL pool and JDBC driver runtime downloads.
 * Kept in {@code aether-database} so Paper plugin loaders explicitly opt in only to the
 * database runtime dependencies they actually require.
 */
public final class DatabaseMavenArtifacts {

    public static final String HIKARI = "com.zaxxer:HikariCP:6.2.1";
    public static final String CAFFEINE = "com.github.ben-manes.caffeine:caffeine:3.2.3";
    public static final String JEDIS = "redis.clients:jedis:6.2.0";
    public static final String MARIADB = "org.mariadb.jdbc:mariadb-java-client:3.5.3";
    public static final String MYSQL = "com.mysql:mysql-connector-j:9.2.0";
    public static final String POSTGRESQL = "org.postgresql:postgresql:42.7.5";

    /** Additional JDBC drivers not bundled by Paper 26.3 (Paper already ships SQLite & MySQL). */
    public static final List<String> EXTRA_SQL_DRIVERS = List.of(MARIADB, POSTGRESQL);

    /** MariaDB + MySQL driver bundle used by standard SQL plugins. */
    public static final List<String> STANDARD_SQL_DRIVERS = List.of(MARIADB, MYSQL);

    /** Full JDBC driver bundle including PostgreSQL. */
    public static final List<String> ALL_SQL_DRIVERS = List.of(MARIADB, MYSQL, POSTGRESQL);

    private DatabaseMavenArtifacts() {
    }
}
