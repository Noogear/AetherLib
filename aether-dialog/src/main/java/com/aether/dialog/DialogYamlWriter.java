package com.aether.dialog;

import com.aether.config.node.ConfigNode;
import com.aether.config.yaml.YamlFormat;
import java.io.IOException;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;

public final class DialogYamlWriter {
    private final YamlFormat yaml = YamlFormat.create();

    public String write(ConfigNode.MapNode document) throws IOException {
        var output = new StringWriter();
        yaml.write(document, output);
        return output.toString();
    }

    public void save(Path file, ConfigNode.MapNode document) throws IOException {
        Path destination = file.toAbsolutePath().normalize();
        Path parent = destination.getParent();
        if (parent != null) Files.createDirectories(parent);
        Path temporary = Files.createTempFile(parent, ".dialog-", ".yml.tmp");
        try {
            Files.writeString(temporary, write(document), StandardCharsets.UTF_8);
            try {
                Files.move(temporary, destination, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
            } catch (java.nio.file.AtomicMoveNotSupportedException ignored) {
                Files.move(temporary, destination, StandardCopyOption.REPLACE_EXISTING);
            }
        } finally {
            Files.deleteIfExists(temporary);
        }
    }
}
