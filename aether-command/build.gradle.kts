dependencies {
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    api(project(":aether-text"))
    compileOnly(libs.paper.api)

    // Optional bridges (not required by standalone consumers)
    compileOnly(project(":aether-config"))
    implementation(project(":aether-dialog"))
    compileOnly(project(":aether-extension"))
    compileOnly(project(":aether-action"))

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-config"))
    testImplementation(project(":aether-dialog"))
    testImplementation(project(":aether-extension"))
    testImplementation(project(":aether-action"))
}
