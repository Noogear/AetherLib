import org.gradle.api.tasks.bundling.Jar

val paperApiVersion: String by project
val paperDialogApiVersion: String by project
val sparrowUiVersion: String by project

sourceSets {
    create("dialog1218") {
        compileClasspath += sourceSets["main"].output
        runtimeClasspath += sourceSets["main"].output
    }
}

dependencies {
    api(project(":aether-item"))
    api(project(":aether-config-core"))
    api(project(":aether-config-paper"))
    api("net.momirealms:sparrow-ui:$sparrowUiVersion")
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    "dialog1218CompileOnly"("io.papermc.paper:paper-api:$paperDialogApiVersion")
    "dialog1218CompileOnly"("org.jetbrains:annotations:${property("jetbrainsAnnotationsVersion")}")

    testImplementation(project(":aether-config-yaml"))
    testImplementation("net.momirealms:sparrow-ui:$sparrowUiVersion")
    testImplementation("io.papermc.paper:paper-api:$paperDialogApiVersion")
    testImplementation(sourceSets["dialog1218"].output)
}

tasks.named<Jar>("jar") {
    from(sourceSets["dialog1218"].output)
}

tasks.named<Jar>("sourcesJar") {
    from(sourceSets["dialog1218"].allSource)
}
