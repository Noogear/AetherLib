dependencies {
    api(project(":aether-common"))
    compileOnly(libs.paper.api)

    testImplementation(libs.paper.api)
}
