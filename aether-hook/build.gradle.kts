dependencies {
    compileOnly(libs.caffeine)
    testImplementation(libs.caffeine)
    api(project(":aether-text"))
    compileOnly(project(":aether-runtime"))
    testImplementation(project(":aether-runtime"))
    compileOnly(libs.paper.api)
    compileOnly("me.clip:placeholderapi:2.11.6")

    testImplementation(libs.paper.api)
    testImplementation("me.clip:placeholderapi:2.11.6")
}
