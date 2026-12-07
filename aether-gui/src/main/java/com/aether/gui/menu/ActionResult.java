package com.aether.gui.menu;

/**
 * Execution outcome of a declarative {@code call:} action in a menu action chain.
 * <ul>
 *   <li>{@link #OK} — continue executing subsequent actions in the chain.</li>
 *   <li>{@link #FAIL} — business/permission check failed; halt remaining actions in this click chain.</li>
 *   <li>{@link #SKIPPED} — required context key missing (e.g. misplaced cross-menu action); safely halt chain.</li>
 * </ul>
 */
public enum ActionResult {
    OK,
    FAIL,
    RETURN,
    SKIPPED
}
