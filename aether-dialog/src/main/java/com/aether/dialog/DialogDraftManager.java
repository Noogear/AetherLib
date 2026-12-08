package com.aether.dialog;

import com.aether.config.codec.CodecRegistry;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.node.ConfigNode;
import com.aether.config.view.ConfigSection;
import com.aether.text.placeholder.PlaceholderEvalScope;
import io.papermc.paper.dialog.Dialog;
import java.io.IOException;
import java.nio.file.Path;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Locale;
import java.util.Map;
import org.bukkit.entity.Player;

public final class DialogDraftManager {
    public record Draft(long revision, ConfigNode.MapNode document) {}
    public record PreviewResult(Dialog dialog, ConfigDiagnostics diagnostics) {}
    private record Entry(Draft current, ArrayDeque<ConfigNode.MapNode> undo) {}

    private final Map<String, Entry> drafts = new HashMap<>();
    private final DialogYamlWriter writer = new DialogYamlWriter();
    private final CodecRegistry codecs = CodecRegistry.defaults();
    private long revision;

    public synchronized Draft open(String id, ConfigNode.MapNode document) {
        return drafts.computeIfAbsent(id, _ -> new Entry(new Draft(++revision, document), new ArrayDeque<>())).current();
    }

    public synchronized Draft apply(String id, long expected, ConfigNode.MapNode document) {
        var old = revision(id, expected);
        if (old.undo().size() == 32) old.undo().removeLast();
        old.undo().addFirst(old.current().document());
        return update(id, old, document);
    }

    public synchronized Draft undo(String id, long expected) {
        var old = revision(id, expected);
        var document = old.undo().pollFirst();
        return document == null ? old.current() : update(id, old, document);
    }

    public synchronized PreviewResult preview(String id, DialogRegistry registry, Player player,
                                              Locale locale, Map<String, ?> variables) {
        var entry = drafts.get(id);
        if (entry == null) throw new IllegalStateException("No open dialog draft for " + id);
        var diagnostics = new ConfigDiagnostics();
        var span = com.aether.config.node.SourceSpan.ofSource("draft:" + id);
        var section = ConfigSection.ofNode("draft:" + id, "", entry.current().document(), diagnostics, codecs);
        com.aether.dialog.ast.DialogSpec spec;
        try {
            spec = new DialogParser(registry.actionEngine().actions()).parse(id, section);
        } catch (IllegalArgumentException invalid) {
            diagnostics.error(com.aether.config.diagnostic.DiagnosticCategory.SCHEMA, span, id, invalid.getMessage());
            return new PreviewResult(null, diagnostics);
        }
        if (diagnostics.hasErrors()) return new PreviewResult(null, diagnostics);
        var snapshot = registry.snapshot();
        var mergedDialogs = new HashMap<String, com.aether.dialog.ast.DialogSpec>();
        snapshot.dialogs().forEach((k, v) -> mergedDialogs.put(k, v.spec()));
        mergedDialogs.put(id, spec);
        var loadResult = new DialogDirectoryLoader.Result(Map.copyOf(mergedDialogs), snapshot.templates(), diagnostics);
        new DialogValidatorEngine(registry, loadResult, Path.of("draft")).validateSingle(spec);
        if (diagnostics.hasErrors()) return new PreviewResult(null, diagnostics);
        CompiledDialog compiled;
        try {
            compiled = new CompiledDialog(spec, snapshot.templates(), registry);
        } catch (IllegalArgumentException invalid) {
            diagnostics.error(com.aether.config.diagnostic.DiagnosticCategory.SCHEMA, span, id, invalid.getMessage());
            return new PreviewResult(null, diagnostics);
        }
        var session = new DialogSessionManager.Session(player, compiled, variables == null ? Map.of() : variables, null, null, false);
        var context = new DialogActionContext(null, session, compiled, player, DialogSubmission.EMPTY, Map.of());
        Dialog dialog = PlaceholderEvalScope.call(() -> new PaperDialogRenderer(registry, snapshot, context,
                locale == null ? Locale.ROOT : locale, null).render(session.page).dialog());
        return new PreviewResult(dialog, diagnostics);
    }

    public synchronized void save(String id, long expected, Path file) throws IOException {
        writer.save(file, revision(id, expected).current().document());
    }

    public synchronized void close(String id, long expected) {
        revision(id, expected);
        drafts.remove(id);
    }

    private Draft update(String id, Entry entry, ConfigNode.MapNode document) {
        var draft = new Draft(++revision, document);
        drafts.put(id, new Entry(draft, entry.undo()));
        return draft;
    }

    private Entry revision(String id, long expected) {
        var entry = drafts.get(id);
        if (entry == null || entry.current().revision() != expected) throw new IllegalStateException("Dialog draft revision changed");
        return entry;
    }
}
