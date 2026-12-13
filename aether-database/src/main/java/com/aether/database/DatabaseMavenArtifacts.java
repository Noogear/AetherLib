package com.aether.database;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import java.util.Properties;

/**
 * Canonical Maven coordinates for optional SQL pool and JDBC driver runtime downloads.
 * Coordinates are generated at build time from {@code AetherLib/gradle/libs.versions.toml}
 * into {@code META-INF/aether/runtime-libraries.properties} so version catalogs remain the
 * single source of truth.
 */
public final class DatabaseMavenArtifacts {

    private static final String RESOURCE_PATH = "/META-INF/aether/runtime-libraries.properties";
    private static final Properties COORDINATES = loadCoordinates();

    public static final String HIKARI = coordinate("hikari", "com.zaxxer:HikariCP:6.2.1");
    public static final String CAFFEINE = coordinate("caffeine", "com.github.ben-manes.caffeine:caffeine:3.2.3");
    public static final String JEDIS = coordinate("jedis", "redis.clients:jedis:6.2.0");
    public static final String MARIADB = coordinate("mariadb", "org.mariadb.jdbc:mariadb-java-client:3.5.3");
    public static final String MYSQL = coordinate("mysql", "com.mysql:mysql-connector-j:9.2.0");
    public static final String POSTGRESQL = coordinate("postgresql", "org.postgresql:postgresql:42.7.5");

    /** Additional JDBC drivers not bundled by Paper 26.3 (Paper already ships SQLite & MySQL). */
    public static final List<String> EXTRA_SQL_DRIVERS = List.of(MARIADB, POSTGRESQL);

    /** MariaDB + MySQL driver bundle used by standard SQL plugins. */
    public static final List<String> STANDARD_SQL_DRIVERS = List.of(MARIADB, MYSQL);

    /** Full JDBC driver bundle including PostgreSQL. */
    public static final List<String> ALL_SQL_DRIVERS = List.of(MARIADB, MYSQL, POSTGRESQL);

    private static Properties loadCoordinates() {
        Properties props = new Properties();
        try (InputStream in = DatabaseMavenArtifacts.class.getResourceAsStream(RESOURCE_PATH)) {
            if (in != null) {
                props.load(in);
            }
        } catch (IOException ex) {
            throw new ExceptionInInitializerError(ex);
        }
        return props;
    }

    private static String coordinate(String key, String fallback) {
        String value = COORDINATES.getProperty(key);
        return (value == null || value.isBlank()) ? fallback : value.trim();
    }

    private DatabaseMavenArtifacts() {
    }
}
