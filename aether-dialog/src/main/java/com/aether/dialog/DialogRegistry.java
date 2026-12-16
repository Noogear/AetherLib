package com.aether.dialog;

import com.aether.action.ActionRegistry;
import com.aether.action.ActionResult;
import com.aether.config.diagnostic.ConfigDiagnostics;
import com.aether.config.diagnostic.DiagnosticCategory;
import com.aether.config.node.SourceSpan;
import com.aether.config.paper.MessageBundle;
import com.aether.dialog.ast.DialogSpec.Body;
import java.nio.file.Path;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;
import java.util.function.Function;
import java.util.function.Predicate;
import net.kyori.adventure.text.Component;

public final class DialogRegistry {
    private static final ConcurrentMap<String, DialogBodyContributor<?>> GLOBAL_CONTRIBUTORS = new ConcurrentHashMap<>();
    private final DialogActionEngine actionEngine;
    private final DialogDirectoryLoader loader;
    private final ConcurrentMap<String, Function<DialogActionContext, ActionResult>> actions = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Function<DialogActionContext, List<Map<String, Object>>>> sources = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Function<DialogActionContext, List<Option>>> options = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Function<DialogActionContext, String>> validators = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, Predicate<DialogActionContext>> conditions = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, com.aether.action.ConditionExpr> compiledConditions = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, DialogBodyContributor<?>> contributors = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, DialogTextDecorator> decorators = new ConcurrentHashMap<>();
    private final ConcurrentMap<String, DialogSubmission> recordProbes = new ConcurrentHashMap<>();
    private final MessageBundle messages;
    private final java.util.Set<String> required = ConcurrentHashMap.newKeySet();
    private volatile org.bukkit.plugin.Plugin boundPlugin;

    private volatile Snapshot current = new Snapshot(Map.of(), Map.of());

    public record Option(String id, Component label, boolean initial) {
        public Option(String id, String label, boolean initial) { this(id, Component.text(label), initial); }

        public Option {
            if (id == null || id.isBlank()) throw new IllegalArgumentException("Option requires an ID");
            Objects.requireNonNull(label, "label");
        }
    }

    record Snapshot(Map<String, CompiledDialog> dialogs, Map<String, List<Body>> templates) {}

    public DialogRegistry(MessageBundle messages) {
        this(messages, ActionRegistry.createDefault());
    }

    public DialogRegistry(MessageBundle messages, ActionRegistry actionRegistry) {
        this.messages = messages;
        this.actionEngine = new DialogActionEngine(actionRegistry);
        this.loader = new DialogDirectoryLoader(new DialogParser(actionEngine.actions()));
    }

    public synchronized ConfigDiagnostics reload(Path directory) {
        var result = loader.load(directory);
        for (String id : required) {
            if (!result.dialogs().containsKey(id)) result.diagnostics().error(DiagnosticCategory.SCHEMA,
                    SourceSpan.ofSource(directory.toString()), id, "Required dialog is missing");
        }
        if (result.diagnostics().hasErrors()) return result.diagnostics();
        var validator = new DialogValidatorEngine(this, result, directory);
        validator.validate();
        Map<String, CompiledDialog> compiled = new HashMap<>();
        if (!result.diagnostics().hasErrors()) {
            result.dialogs().forEach((id, spec) -> {
                try {
                    compiled.put(id, new CompiledDialog(spec, result.templates(), this));
                } catch (IllegalArgumentException e) {
                    result.diagnostics().error(DiagnosticCategory.SCHEMA, SourceSpan.ofSource(directory.toString()), id, e.getMessage());
                }
            });
        }
        if (!result.diagnostics().hasErrors()) {
            compiledConditions.clear();
            current = new Snapshot(Map.copyOf(compiled), result.templates());
        }
        return result.diagnostics();
    }

    public CompiledDialog compiled(String id) { return current.dialogs().get(id); }
    public java.util.Set<String> dialogIds() { return java.util.Set.copyOf(current.dialogs().keySet()); }
    public java.util.Set<String> actionHandlerIds() { return java.util.Set.copyOf(actions.keySet()); }
    public java.util.Set<String> dataSourceIds() { return java.util.Set.copyOf(sources.keySet()); }
    public java.util.Set<String> optionSourceIds() { return java.util.Set.copyOf(options.keySet()); }
    public void requireDialog(String id) { required.add(id); }

    public void clearLocalizedCaches() {
        compiledConditions.clear();
        current.dialogs().values().forEach(CompiledDialog::clearLocalizedCache);
    }

    void bindPlugin(org.bukkit.plugin.Plugin plugin) { this.boundPlugin = plugin; }
    org.bukkit.plugin.Plugin boundPlugin() { return boundPlugin; }
    boolean hasAction(String id) { return actions.containsKey(id); }
    boolean hasDataSource(String id) { return sources.containsKey(id); }
    boolean hasOptionSource(String id) { return options.containsKey(id); }
    Map<String, DialogSubmission> recordProbes() { return recordProbes; }

    public io.papermc.paper.dialog.Dialog bakeStatic(String id, java.util.Locale locale) {
        var snapshot = current;
        var dialog = snapshot.dialogs().get(id);
        if (dialog == null || dialog.tier() != CompiledDialog.Tier.STATIC_DIALOG || decorator(id) != null) {
            throw new IllegalArgumentException("Expected a static dialog: " + id);
        }
        return dialog.localized(locale, () -> {
            var context = new DialogActionContext(null, null, dialog, null, DialogSubmission.EMPTY, Map.of());
            return new PaperDialogRenderer(this, snapshot, context, locale, null)
                    .render(dialog.spec().options().defaultPage()).dialog();
        });
    }

    public io.papermc.paper.dialog.Dialog preview(String id, org.bukkit.entity.Player player,
                                                  java.util.Locale locale, Map<String, ?> variables) {
        var snapshot = current;
        var dialog = snapshot.dialogs().get(id);
        if (dialog == null) throw new IllegalArgumentException("Unknown dialog " + id);
        var session = new DialogSessionManager.Session(player, dialog, variables, null, null, false);
        var context = new DialogActionContext(null, session, dialog, player, DialogSubmission.EMPTY, Map.of());
        return com.aether.text.placeholder.PlaceholderEvalScope.call(() ->
                new PaperDialogRenderer(this, snapshot, context, locale, null).render(session.page).dialog());
    }

    public io.papermc.paper.dialog.Dialog previewYaml(
            String id,
            String yamlContent,
            org.bukkit.entity.Player player,
            java.util.Locale locale,
            Map<String, ?> variables
    ) {
        String safeId = (id == null || id.isBlank()) ? "studio_preview" : id.trim();
        String source = "preview:" + safeId;
        var diagnostics = new ConfigDiagnostics();
        var node = com.aether.config.yaml.YamlFormat.create().parse(source, new java.io.StringReader(yamlContent == null ? "" : yamlContent), diagnostics);
        if (diagnostics.hasErrors()) {
            throw new IllegalArgumentException(diagnostics.formatAll());
        }
        var section = com.aether.config.view.ConfigSection.ofNode(source, "", node, diagnostics, com.aether.config.codec.CodecRegistry.defaults());
        var spec = new DialogParser(actionEngine.actions()).parse(safeId, section);
        if (diagnostics.hasErrors()) {
            throw new IllegalArgumentException(diagnostics.formatAll());
        }
        var snapshot = current;
        var compiled = new CompiledDialog(spec, snapshot.templates(), this);
        var session = new DialogSessionManager.Session(player, compiled, variables == null ? Map.of() : variables, null, null, false);
        var context = new DialogActionContext(null, session, compiled, player, DialogSubmission.EMPTY, Map.of());
        return com.aether.text.placeholder.PlaceholderEvalScope.call(() ->
                new PaperDialogRenderer(this, snapshot, context, locale != null ? locale : java.util.Locale.ROOT, null)
                        .render(session.page).dialog());
    }
    Snapshot snapshot() { return current; }
    MessageBundle messages() { return messages; }
    DialogActionEngine actionEngine() { return actionEngine; }
    DialogBodyContributor<?> contributor(String id) {
        DialogBodyContributor<?> local = contributors.get(id);
        return local != null ? local : GLOBAL_CONTRIBUTORS.get(id);
    }
    DialogTextDecorator decorator(String id) { return decorators.get(id); }
    Function<DialogActionContext, ActionResult> action(String id) { return actions.get(id); }
    Function<DialogActionContext, String> validator(String id) { return validators.get(id); }
    Predicate<DialogActionContext> condition(String id) { return conditions.get(id); }

    com.aether.action.ConditionExpr compiledCondition(String expr) {
        if (expr == null || expr.isEmpty()) return com.aether.action.ConditionExpr.ALWAYS_TRUE;
        var cached = compiledConditions.get(expr);
        if (cached != null) return cached;
        var built = actionEngine.actions().compileCondition(expr);
        if (compiledConditions.size() < 2048) compiledConditions.putIfAbsent(expr, built);
        return built;
    }

    List<Map<String, Object>> rows(String source, DialogActionContext context) {
        var resolver = sources.get(source);
        return resolver == null ? List.of() : List.copyOf(resolver.apply(context));
    }

    List<Option> options(String source, DialogActionContext context) {
        var resolver = options.get(source);
        return resolver == null ? List.of() : List.copyOf(resolver.apply(context));
    }

    public AutoCloseable registerActionHandle(String id, Function<DialogActionContext, ActionResult> action) {
        return register(actions, id, action);
    }

    public AutoCloseable registerClickBinder(String id, DialogClickBinder binder) {
        return registerActionHandle(id, context -> binder.click(context, context.variable("row.argument")));
    }

    public AutoCloseable registerTextDecorator(String id, DialogTextDecorator decorator) {
        return register(decorators, id, decorator);
    }

    public AutoCloseable registerDataSourceHandle(String id, Function<DialogActionContext, List<Map<String, Object>>> source) {
        return register(sources, id, source);
    }

    public AutoCloseable registerOptionSourceHandle(String id, Function<DialogActionContext, List<Option>> source) {
        return register(options, id, source);
    }

    public AutoCloseable registerConditionHandle(String id, Predicate<DialogActionContext> condition) {
        return register(conditions, id, condition);
    }

    public AutoCloseable registerValidatorHandle(String id, Function<DialogActionContext, String> validator) {
        return register(validators, id, validator);
    }

    public <R extends Record> AutoCloseable registerRecordValidator(String id, DialogRecordCodec<R> codec,
                                                                    DialogSubmission probe, Function<R, String> validator) {
        Objects.requireNonNull(codec.decode(probe), "Dialog record codec must decode its startup probe");
        recordProbes.put(id, probe);
        AutoCloseable handle = registerValidatorHandle(id, context -> validator.apply(context.submission().decode(codec)));
        return () -> {
            recordProbes.remove(id, probe);
            handle.close();
        };
    }

    public <T> AutoCloseable registerBodyContributor(String type, DialogBodyContributor<T> contributor) {
        return register(contributors, type, contributor);
    }

    /**
     * Registers a global {@link DialogBodyContributor} inherited by every {@link DialogRegistry}
     * unless overridden locally (used by {@code aether-dialog-canvas} so all plugins support
     * {@code type: canvas} out of the box).
     */
    public static <T> AutoCloseable registerGlobalBodyContributor(String type, DialogBodyContributor<T> contributor) {
        Objects.requireNonNull(contributor, "contributor");
        if (type == null || type.isBlank()) throw new IllegalArgumentException("Registration ID cannot be blank");
        GLOBAL_CONTRIBUTORS.put(type, contributor);
        return () -> GLOBAL_CONTRIBUTORS.remove(type, contributor);
    }

    public AutoCloseable registerValidationStubs(Iterable<String> ids) {
        return registerValidationStubs(ids, List.of(), List.of());
    }

    public AutoCloseable registerValidationStubs(Iterable<String> actionIds, Iterable<String> sourceIds,
                                                 Iterable<String> optionSourceIds) {
        var handles = new java.util.ArrayList<AutoCloseable>();
        try {
            for (String id : actionIds) handles.add(registerActionHandle(id, _ -> ActionResult.CONTINUE));
            for (String id : sourceIds) handles.add(registerDataSourceHandle(id, _ -> List.of()));
            for (String id : optionSourceIds) handles.add(registerOptionSourceHandle(id, _ -> List.of()));
        } catch (RuntimeException e) {
            closeHandles(handles);
            throw e;
        }
        return () -> closeHandles(handles);
    }

    private static void closeHandles(List<AutoCloseable> handles) {
        for (var handle : handles.reversed()) {
            try {
                handle.close();
            } catch (Exception e) {
                throw new IllegalStateException(e);
            }
        }
    }

    private static <T> AutoCloseable register(ConcurrentMap<String, T> target, String id, T value) {
        if (id.isBlank()) throw new IllegalArgumentException("Registration ID cannot be blank");
        if (target.putIfAbsent(id, value) != null) throw new IllegalArgumentException("Already registered: " + id);
        return () -> target.remove(id, value);
    }
}
