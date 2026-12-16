package com.aether.dialog;

import com.aether.action.ReactionSpec;
import com.aether.config.view.ConfigSection;
import com.aether.dialog.ast.DialogSpec.Source;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.function.Function;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickEvent;
import org.bukkit.entity.Player;

public interface DialogBodyContributor<T> {
    T compile(ConfigSection config);

    List<DialogBody> render(T layout, Context context);

    default boolean usesDataSources(T layout) { return !dataSources(layout).isEmpty(); }

    default List<Source> dataSources(T layout) { return List.of(); }

    interface Context {
        Component text(DialogTemplate template);
        List<Map<String, Object>> rows(Source source);
        Object variable(String key);
        ClickEvent<?> click(String action, String argument);
        default ClickEvent<?> clickReactions(List<ReactionSpec> reactions) { return null; }
        <R> R row(Map<String, Object> row, Function<Context, R> render);

        default Player player() { return null; }
        default Locale locale() { return Locale.ROOT; }
        default String plain(DialogTemplate template) { return template == null ? "" : template.raw(); }
        default boolean allows(String permission, String condition) { return true; }
        default boolean allowsCondition(String permission, Object conditionSpec) {
            return allows(permission, conditionSpec instanceof String expr ? expr : "");
        }
    }
}
