dependencies {
    api(project(":aether-runtime"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
