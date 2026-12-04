import org.gradle.api.tasks.bundling.Jar

val paperApiVersion: String by project
val paperDialogApiVersion: String by project

sourceSets {
    create("dialog1218") {
        compileClasspath += sourceSets["main"].output
        runtimeClasspath += sourceSets["main"].output
    }
}

dependencies {
    api(project(":aether-text"))
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")

    "dialog1218CompileOnly"("io.papermc.paper:paper-api:$paperDialogApiVersion")
    "dialog1218CompileOnly"("org.jetbrains:annotations:${property("jetbrainsAnnotationsVersion")}")

    testImplementation("io.papermc.paper:paper-api:$paperDialogApiVersion")
    testImplementation(sourceSets["dialog1218"].output)
}

tasks.named<Jar>("jar") {
    from(sourceSets["dialog1218"].output)
}

tasks.named<Jar>("sourcesJar") {
    from(sourceSets["dialog1218"].allSource)
}
