plugins {
    `java-platform`
    `maven-publish`
}


dependencies {
    constraints {
        rootProject.subprojects
            .filter { it.name != project.name && it.name != "aether-plugin" }
            .forEach { sub ->
                api("${sub.group}:${sub.name}:${sub.version}")
            }
        api(libs.paper.api)
        api(libs.snakeyaml)
        api(libs.hikaricp)
        api(libs.sparrow.ui)
        api(libs.packetevents.spigot)
        api(libs.fastutil)
        api(libs.caffeine)
        api(libs.gson)
        api(libs.jedis)
        api(libs.sqlite.jdbc)
        api(libs.jetbrains.annotations)
    }
}

publishing {
    publications {
        create<MavenPublication>("mavenBom") {
            from(components["javaPlatform"])
        }
    }
    repositories {
        mavenLocal()
    }
}

tasks.named("publishToMavenLocal") {
    doLast {
        val m2Dir = file(System.getProperty("user.home"))
            .resolve(".m2/repository/com/aether/aether-bom/${project.version}")
        m2Dir.mkdirs()
        for (scriptName in listOf("aether-plugin-convention.gradle", "aether-addon-packaging.gradle")) {
            val src = rootProject.file("gradle/$scriptName")
            if (src.exists()) {
                src.copyTo(m2Dir.resolve(scriptName), overwrite = true)
            }
        }
    }
}
