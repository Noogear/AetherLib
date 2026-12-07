dependencies {
    api(project(":aether-loop"))
    compileOnly(libs.paper.api)
    compileOnly(libs.fastutil)

    testImplementation(libs.paper.api)
    testImplementation(libs.fastutil)
}
