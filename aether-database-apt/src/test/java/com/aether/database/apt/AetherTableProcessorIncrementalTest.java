package com.aether.database.apt;

import org.junit.jupiter.api.Test;

import java.io.InputStream;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * P0-06 regression test: verifies AetherTableProcessor declares AGGREGATING incremental mode so
 * cross-record @ForeignKey / @Embedded schema changes never emit stale DDL.
 */
class AetherTableProcessorIncrementalTest {

    @Test
    void incrementalProcessorDeclaresAggregating() throws Exception {
        try (InputStream in = AetherTableProcessor.class.getResourceAsStream(
                "/META-INF/gradle/incremental.annotation.processors")) {
            assertNotNull(in, "incremental.annotation.processors descriptor must exist");
            String content = new String(in.readAllBytes(), StandardCharsets.UTF_8);
            assertTrue(content.contains("com.aether.database.apt.AetherTableProcessor,AGGREGATING"),
                    "Expected AGGREGATING incremental mode, got: " + content);
        }
    }
}
