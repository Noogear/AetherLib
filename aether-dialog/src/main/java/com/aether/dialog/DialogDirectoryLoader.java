package com.aether.dialog;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import com.aether.config.view.ConfigSection;
import com.aether.config.yaml.YamlFormat;
import com.aether.dialog.ast.DialogSpec;
import com.aether.dialog.ast.DialogSpec.Body;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.LinkOption;
import java.nio.file.Path;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

public final class DialogDirectoryLoader {
    private final YamlFormat yaml = YamlFormat.create();
    private final CodecRegistry codecs = CodecRegistry.defaults();
    private final DialogParser parser;

    public DialogDirectoryLoader(DialogParser parser) {
        this.parser = parser;
    }

    public record Result(Map<String, DialogSpec> dialogs, Map<String, List<Body>> templates,
                         ConfigDiagnostics diagnostics) {}

    public Result load(Path directory) {
        Map<String, DialogSpec> dialogs = new LinkedHashMap<>();
        Map<String, List<Body>> templates = new LinkedHashMap<>();
        var diagnostics = new ConfigDiagnostics();
        try (var paths = Files.walk(directory)) {
            for (var path : (Iterable<Path>) paths.filter(file -> Files.isRegularFile(file, LinkOption.NOFOLLOW_LINKS))
                    .filter(DialogDirectoryLoader::isYaml).sorted()::iterator) {
                String relative = directory.relativize(path).toString().replace('\\', '/');
                String id = relative.substring(0, relative.lastIndexOf('.'));
                try (var reader = Files.newBufferedReader(path, StandardCharsets.UTF_8)) {
                    var node = yaml.parse(path.toString(), reader, diagnostics);
                    var section = ConfigSection.ofNode(path.toString(), "", node, diagnostics, codecs);
                    if (id.startsWith("_templates/")) {
                        String template = id.substring("_templates/".length());
                        var body = section.isSection("body") ? section.section("body") : section;
                        if (templates.putIfAbsent(template, parser.body(body)) != null) {
                            throw new IllegalArgumentException("Duplicate dialog template " + template);
                        }
                    } else if (dialogs.putIfAbsent(id, parser.parse(id, section)) != null) {
                        throw new IllegalArgumentException("Duplicate dialog " + id);
                    }
                } catch (IOException | IllegalArgumentException exception) {
                    diagnostics.error(DiagnosticCategory.SCHEMA, SourceSpan.ofSource(path.toString()), "", exception.getMessage());
                }
            }
        } catch (IOException | java.io.UncheckedIOException exception) {
            diagnostics.error(DiagnosticCategory.IO, SourceSpan.ofSource(directory.toString()), "", exception.getMessage());
        }
        return new Result(Map.copyOf(dialogs), Map.copyOf(templates), diagnostics);
    }

    private static boolean isYaml(Path path) {
        String name = path.getFileName().toString().toLowerCase(Locale.ROOT);
        return name.endsWith(".yml") || name.endsWith(".yaml");
    }
}
