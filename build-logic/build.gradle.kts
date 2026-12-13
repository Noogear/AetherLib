plugins {
    `java-gradle-plugin`
    `maven-publish`
}

group = "com.aether.build"
version = "2.0.0"

gradlePlugin {
    plugins {
        create("java25") {
            id = "com.aether.java25"
            implementationClass = "com.aether.buildlogic.Java25Convention"
        }
        create("library") {
            id = "com.aether.library"
            implementationClass = "com.aether.buildlogic.LibraryConvention"
        }
        create("plugin") {
            id = "com.aether.plugin"
            implementationClass = "com.aether.buildlogic.PluginConvention"
        }
        create("addon") {
            id = "com.aether.addon"
            implementationClass = "com.aether.buildlogic.AddonConvention"
        }
        create("purity") {
            id = "com.aether.purity"
            implementationClass = "com.aether.buildlogic.PurityConvention"
        }
    }
}
