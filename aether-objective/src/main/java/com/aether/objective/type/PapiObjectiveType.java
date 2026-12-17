package com.aether.objective.type;

import com.aether.action.ConditionExpr;
import com.aether.action.meta.ParamSpec;
import com.aether.action.meta.ParamType;
import com.aether.objective.NearbyBlockScanner;
import com.aether.objective.ObjectiveMode;
import com.aether.objective.ObjectiveSpec;
import com.aether.objective.PapiObjective;
import com.aether.objective.ValidationDiagnostic;
import com.aether.registry.SchemaDescriptor;
import com.aether.registry.SchemaDescriptor.FieldDescriptor;
import com.aether.trigger.filter.TriggerFilterCompiler;
import com.aether.trigger.meta.TriggerType;
import org.jetbrains.annotations.Nullable;

import java.util.List;
import java.util.Map;
import java.util.function.Predicate;

/**
 * Self-describing {@code builtin:papi} objective type.
 */
public final class PapiObjectiveType implements ObjectiveType {

    public static final PapiObjectiveType INSTANCE = new PapiObjectiveType();

    private static final TriggerType TRIGGER = TriggerType.builder(PapiObjective.ID, "external")
            .owner("aether").modes(TriggerType.MODE_STATEFUL)
            .extra(
                    ParamSpec.of("placeholder", ParamType.PAPI_PLACEHOLDER, true),
                    ParamSpec.select("operator", false, List.of(">=", ">", "<=", "<", "==", "!=", "contains"), ">="),
                    ParamSpec.string("target", true)
            ).build();

    private static final SchemaDescriptor SCHEMA = SchemaDescriptor.builder(PapiObjective.ID)
            .category("external").owner("aether")
            .fields(List.of(
                    FieldDescriptor.string("placeholder", true),
                    FieldDescriptor.choice("operator", false, List.of(">=", ">", "<=", "<", "==", "!=", "contains"), ">="),
                    FieldDescriptor.string("target", true)
            )).build();

    private PapiObjectiveType() {}

    @Override public String id() { return PapiObjective.ID; }
    @Override public TriggerType triggerType() { return TRIGGER; }
    @Override public SchemaDescriptor schema() { return SCHEMA; }
    @Override public boolean skipBaseFieldFilters() { return true; }
    @Override public ObjectiveMode defaultMode() { return ObjectiveMode.STATEFUL_BOOL; }

    @Override
    public ObjectiveSpec parse(ObjectiveParseInput in) {
        String placeholder = ObjectiveParseInput.string(in.params(), "placeholder", "");
        if (!placeholder.matches("%[^%]+%")) {
            throw new IllegalArgumentException("Invalid PAPI placeholder");
        }
        TriggerFilterCompiler.CompiledFilter compiledFilter = in.baseFilter();
        double target = in.mode() == ObjectiveMode.STATEFUL_BOOL
                ? 1 : ObjectiveParseInput.decimal(in.fields(), "target", 1);
        if (in.mode() == ObjectiveMode.STATEFUL_BOOL) {
            var check = new PapiObjective.Check(placeholder,
                    ObjectiveParseInput.string(in.params(), "operator", "=="),
                    ObjectiveParseInput.string(in.fields(), "target", ""));
            ConditionExpr base = compiledFilter.condition();
            compiledFilter = new TriggerFilterCompiler.CompiledFilter(
                    ctx -> ctx.player() != null && base.test(ctx) && check.matches(ctx.player()), null, null);
        } else if (in.mode() != ObjectiveMode.STATEFUL_VALUE) {
            throw new IllegalArgumentException("PAPI objectives require a stateful mode");
        }
        return new ObjectiveSpec(in.triggerId(), compiledFilter, target, in.mode(), in.params(), in.policy());
    }

    @Override
    public void validate(
            String source, String path, ObjectiveSpec objective, Predicate<String> registeredTrigger,
            List<ValidationDiagnostic> errors, @Nullable Map<ObjectiveSpec, NearbyBlockScanner> scannersOut
    ) {
        if (!registeredTrigger.test(objective.triggerId())) {
            errors.add(ValidationDiagnostic.error(source, path, "Unknown trigger channel: " + objective.triggerId()));
            return;
        }
        Object rawPlaceholder = objective.params().get("placeholder");
        if (!(rawPlaceholder instanceof String placeholder) || !placeholder.matches("%[^%]+%")) {
            errors.add(ValidationDiagnostic.error(source, path,
                    "builtin:papi requires a valid '%placeholder%' param, got: " + rawPlaceholder));
        }
        if (objective.mode() == ObjectiveMode.INCREMENTAL) {
            errors.add(ValidationDiagnostic.error(source, path,
                    "builtin:papi requires mode STATEFUL_BOOL or STATEFUL_VALUE"));
        }
    }
}
