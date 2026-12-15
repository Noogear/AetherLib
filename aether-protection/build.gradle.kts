dependencies {
    compileOnlyApi(libs.paper.api)
    compileOnly(project(":aether-config"))
    compileOnly(project(":aether-runtime"))
    compileOnly(libs.gson)
    testImplementation(project(":aether-runtime"))

    testImplementation(libs.paper.api)
    testImplementation(project(":aether-config"))
    testImplementation(libs.gson)
}
