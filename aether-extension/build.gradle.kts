dependencies {
    api(project(":aether-kernel"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
