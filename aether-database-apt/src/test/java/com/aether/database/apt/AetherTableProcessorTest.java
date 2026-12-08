package com.aether.database.apt;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import javax.tools.Diagnostic;
import javax.tools.DiagnosticCollector;
import javax.tools.JavaFileObject;
import javax.tools.SimpleJavaFileObject;
import javax.tools.ToolProvider;
import java.net.URI;
import java.nio.file.Path;
import java.util.List;
import java.util.Locale;

import static org.junit.jupiter.api.Assertions.*;

class AetherTableProcessorTest {

    @Test
    void validComplexSchemaCompilesCleanly(@TempDir Path outDir) {
        String code = """
                package test.valid;
                import com.aether.database.annotation.*;
                import org.jetbrains.annotations.Nullable;
                import java.time.Instant;
                import java.util.Optional;
                import java.util.UUID;

                record Coords(String world, int x, int y, int z) {}

                @Table("parent_rows")
                @Unique({"island_id", "name"})
                @Index(name = "cat_idx", columns = {"category", "created_at DESC"})
                public record ParentRow(
                        @Id UUID id,
                        UUID islandId,
                        @Column(length = 64) String name,
                        @Column(length = 32) String category,
                        @Nullable @Embedded(prefix = "pos_") Coords pos,
                        Optional<String> note,
                        @Column(updatable = false) Instant createdAt,
                        @Version Instant updatedAt
                ) {}

                @Table(value = "child_rows", withoutRowId = true)
                record ChildRow(
                        @Id UUID ownerId,
                        @Id @ForeignKey(target = ParentRow.class, onDelete = FkAction.CASCADE) UUID parentId
                ) {}
                """;
        CompileResult res = compile(outDir, "test/valid/ParentRow.java", code);
        assertTrue(res.success(), "Expected compilation success, errors: " + res.errors());
    }

    @Test
    void rejectsNonRecordTable(@TempDir Path outDir) {
        assertCompileError(outDir, "NotRecord", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad")
                public class NotRecord {}
                """, "record");
    }

    @Test
    void rejectsMissingId(@TempDir Path outDir) {
        assertCompileError(outDir, "MissingId", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad")
                public record MissingId(String name) {}
                """, "@Id");
    }

    @Test
    void rejectsCompositeAutoIncrement(@TempDir Path outDir) {
        assertCompileError(outDir, "CompositeAuto", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad")
                public record CompositeAuto(@Id(autoIncrement = true) long a, @Id String b) {}
                """, "Generated primary keys");
    }

    @Test
    void rejectsWithoutRowIdWithAutoIncrement(@TempDir Path outDir) {
        assertCompileError(outDir, "NoRowIdAuto", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table(value = "bad", withoutRowId = true)
                public record NoRowIdAuto(@Id(autoIncrement = true) long id) {}
                """, "rowid");
    }

    @Test
    void rejectsNullableId(@TempDir Path outDir) {
        assertCompileError(outDir, "NullableId", """
                package test.neg;
                import com.aether.database.annotation.*;
                import org.jetbrains.annotations.Nullable;
                import java.util.UUID;
                @Table("bad")
                public record NullableId(@Id @Nullable UUID id) {}
                """, "nullable");
    }

    @Test
    void rejectsUnknownIndexColumn(@TempDir Path outDir) {
        assertCompileError(outDir, "BadIndex", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad")
                @Index(name = "idx", columns = {"does_not_exist"})
                public record BadIndex(@Id long id) {}
                """, "Unknown or invalid index/unique column");
    }

    @Test
    void rejectsUnknownUniqueColumn(@TempDir Path outDir) {
        assertCompileError(outDir, "BadUnique", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad")
                @Unique({"missing_col"})
                public record BadUnique(@Id long id) {}
                """, "Unknown or invalid index/unique column");
    }

    @Test
    void rejectsForeignKeyToNonTableRecord(@TempDir Path outDir) {
        assertCompileError(outDir, "BadFkTarget", """
                package test.neg;
                import com.aether.database.annotation.*;
                record Plain(long id) {}
                @Table("bad")
                public record BadFkTarget(@Id long id, @ForeignKey(target = Plain.class) long ref) {}
                """, "@Table");
    }

    @Test
    void rejectsForeignKeyMissingTargetColumn(@TempDir Path outDir) {
        assertCompileError(outDir, "BadFkCol", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("parents")
                record Parent(@Id long id) {}
                @Table("children")
                public record BadFkCol(@Id long id, @ForeignKey(target = Parent.class, column = "nope") long ref) {}
                """, "not found");
    }

    @Test
    void rejectsForeignKeyIncompatibleType(@TempDir Path outDir) {
        assertCompileError(outDir, "BadFkType", """
                package test.neg;
                import com.aether.database.annotation.*;
                import java.util.UUID;
                @Table("parents")
                record Parent(@Id UUID id) {}
                @Table("children")
                public record BadFkType(@Id long id, @ForeignKey(target = Parent.class) String ref) {}
                """, "incompatible");
    }

    @Test
    void rejectsUnsupportedCustomFieldWithoutEmbeddedOrCodec(@TempDir Path outDir) {
        assertCompileError(outDir, "UnsupportedField", """
                package test.neg;
                import com.aether.database.annotation.*;
                record CustomPayload(String x) {}
                @Table("bad")
                public record UnsupportedField(@Id long id, CustomPayload payload) {}
                """, "Unsupported SQL column type");
    }

    @Test
    void rejectsInvalidSqlIdentifier(@TempDir Path outDir) {
        assertCompileError(outDir, "BadIdent", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad-table-name")
                public record BadIdent(@Id long id) {}
                """, "Invalid SQL identifier");
    }

    @Test
    void rejectsNonPositiveVarcharLength(@TempDir Path outDir) {
        assertCompileError(outDir, "BadLen", """
                package test.neg;
                import com.aether.database.annotation.*;
                @Table("bad")
                public record BadLen(@Id long id, @Column(length = 0) String name) {}
                """, "length must be positive");
    }

    private void assertCompileError(Path outDir, String name, String source, String expectedSnippet) {
        CompileResult res = compile(outDir, "test/neg/" + name + ".java", source);
        assertFalse(res.success(), "Expected compilation failure for " + name);
        String combined = String.join("\n", res.errors());
        assertTrue(combined.toLowerCase(Locale.ROOT).contains(expectedSnippet.toLowerCase(Locale.ROOT)),
                "Expected error containing '" + expectedSnippet + "', got:\n" + combined);
    }

    private record CompileResult(boolean success, List<String> errors) {}

    private static CompileResult compile(Path outDir, String filePath, String source) {
        var compiler = ToolProvider.getSystemJavaCompiler();
        assertNotNull(compiler, "JDK compiler must be available");
        var diagnostics = new DiagnosticCollector<JavaFileObject>();
        try (var fm = compiler.getStandardFileManager(diagnostics, Locale.ROOT, java.nio.charset.StandardCharsets.UTF_8)) {
            var unit = new SimpleJavaFileObject(URI.create("string:///" + filePath), JavaFileObject.Kind.SOURCE) {
                @Override
                public CharSequence getCharContent(boolean ignoreEncodingErrors) {
                    return source;
                }
            };
            var options = List.of("-d", outDir.toString(), "-classpath", System.getProperty("java.class.path"));
            var task = compiler.getTask(null, fm, diagnostics, options, null, List.of(unit));
            task.setProcessors(List.of(new AetherTableProcessor()));
            boolean ok = Boolean.TRUE.equals(task.call());
            List<String> errors = diagnostics.getDiagnostics().stream()
                    .filter(d -> d.getKind() == Diagnostic.Kind.ERROR)
                    .map(d -> d.getMessage(Locale.ROOT))
                    .toList();
            return new CompileResult(ok, errors);
        } catch (Exception ex) {
            throw new RuntimeException(ex);
        }
    }
}
