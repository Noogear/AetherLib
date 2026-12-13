package com.aether.buildlogic;

import org.gradle.api.provider.Property;

/**
 * Type-safe configuration DSL for {@code com.aether.addon}.
 */
public interface AetherAddonExtension {
    Property<String> getArchiveName();
    Property<Boolean> getValidateManifest();
}
