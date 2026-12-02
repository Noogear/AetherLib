package com.aether.gui.menu;

/**
 * Pluggable registration module contributing declarative {@link MenuDataSource}s, typed
 * {@code call:} actions, custom conditions, or shared sub-panes to a {@link MenuRegistry}.
 */
@FunctionalInterface
public interface MenuModule {

    void register(MenuRegistry registry);
}
