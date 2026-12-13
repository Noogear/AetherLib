package com.aether.kernel;

import com.aether.extension.DependencyGraphSorter;
import com.aether.extension.ResourceScope;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** Declare module dependencies before starting any module. Each module owns its isolated cleanup stack. */
public final class ModuleGraph {

    @FunctionalInterface
    public interface Start {
        void run(ResourceScope scope) throws Exception;
    }

    @FunctionalInterface
    public interface ModuleStart {
        void run(ModuleContext context) throws Exception;
    }

    record Module(String id, ModuleStart start, List<String> requires) {}
    private final List<Module> modules = new ArrayList<>();

    public void add(String id, Start start, String... requires) {
        if (id == null || id.isBlank() || start == null) throw new IllegalArgumentException("Invalid module " + id);
        modules.add(new Module(id, ctx -> start.run(ctx.scope()), List.of(requires)));
    }

    public void addModule(String id, ModuleStart start, String... requires) {
        if (id == null || id.isBlank() || start == null) throw new IllegalArgumentException("Invalid module " + id);
        modules.add(new Module(id, start, List.of(requires)));
    }

    List<Module> ordered() {
        var result = DependencyGraphSorter.sort(modules, Module::id, Module::requires, _ -> List.of(), Set.of());
        if (!result.rejectedWithReason().isEmpty()) {
            throw new IllegalArgumentException("Invalid module graph " + result.rejectedWithReason());
        }
        return result.ordered();
    }
}
