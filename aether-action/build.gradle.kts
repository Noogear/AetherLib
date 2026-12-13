dependencies {
    api(project(":aether-runtime"))
    api(project(":aether-text"))
    api(project(":aether-math"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
