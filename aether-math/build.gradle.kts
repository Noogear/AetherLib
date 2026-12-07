dependencies {
    compileOnly(libs.caffeine)
    compileOnly(project(":aether-config-core"))

    testImplementation(libs.caffeine)
    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
}
