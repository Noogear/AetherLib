val asmVersion: String by project

dependencies {
    api("org.ow2.asm:asm:$asmVersion")
    compileOnly(project(":aether-config-core"))

    testImplementation(project(":aether-config-core"))
    testImplementation(project(":aether-config-yaml"))
}
