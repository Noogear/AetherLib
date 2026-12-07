package com.aether.gui.menu;

import java.util.List;

public sealed interface MenuReactionSpec {
    record ActionLine(String raw) implements MenuReactionSpec {}

    record Conditional(String condition, List<MenuReactionSpec> actions, List<MenuReactionSpec> deny)
            implements MenuReactionSpec {
        public Conditional {
            actions = List.copyOf(actions);
            deny = List.copyOf(deny);
        }
    }
}
