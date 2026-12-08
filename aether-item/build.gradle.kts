dependencies {
    api(project(":aether-text"))
    compileOnly(project(":aether-config"))
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    compileOnly(libs.paper.api)

    testImplementation(project(":aether-config"))
    testImplementation(libs.paper.api)
}
