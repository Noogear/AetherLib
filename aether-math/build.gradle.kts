dependencies {
    compileOnly(libs.caffeine)
    compileOnly(project(":aether-config"))

    testImplementation(libs.caffeine)
    testImplementation(project(":aether-config"))
}
