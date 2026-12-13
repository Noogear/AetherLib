package com.aether.buildlogic;

import org.gradle.api.provider.ListProperty;
import org.gradle.api.provider.Property;

/**
 * Configuration DSL for compile-time architecture purity checks ({@code com.aether.purity}).
 */
public interface AetherPurityExtension {
    Property<String> getApiProject();
    ListProperty<String> getInternalProjects();
    ListProperty<String> getContentProjects();
    ListProperty<String> getForbiddenApiImportPrefixes();
    ListProperty<String> getForbiddenContentImportPrefixes();
    Property<Boolean> getForbidGlobalAetherTextMutation();
    Property<Boolean> getForbidDirectSparrowImport();
}
