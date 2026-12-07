dependencies {
    api(project(":aether-item"))
    api(project(":aether-prompt"))
    api(project(":aether-action"))
    api(project(":aether-economy"))
    api(project(":aether-runtime"))
    api(project(":aether-hook"))
    api(project(":aether-config-core"))
    api(project(":aether-config-paper"))
    api(libs.sparrow.ui)
    compileOnly(libs.paper.api)

    testImplementation(project(":aether-config-yaml"))
    testImplementation(libs.sparrow.ui)
    testImplementation(libs.paper.api)
    testImplementation("org.mockito:mockito-core:5.23.0")
}
