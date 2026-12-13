dependencies {
    api(project(":aether-text"))
    api(project(":aether-runtime"))
    compileOnly(libs.paper.api)
    compileOnly("me.clip:placeholderapi:2.11.6")

    testImplementation(libs.paper.api)
    testImplementation("me.clip:placeholderapi:2.11.6")
}
