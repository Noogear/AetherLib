dependencies {
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    api(project(":aether-text"))
    compileOnly(libs.paper.api)

    // Optional bridges (not required by standalone consumers)
    compileOnly(project(":aether-config-paper"))
    implementation(project(":aether-prompt"))
    compileOnly(project(":aether-extension"))
    compileOnly(project(":aether-action"))

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-config-paper"))
    testImplementation(project(":aether-config-yaml"))
    testImplementation(project(":aether-prompt"))
    testImplementation(project(":aether-extension"))
    testImplementation(project(":aether-action"))
}
