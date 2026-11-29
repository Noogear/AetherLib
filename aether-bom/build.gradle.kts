plugins {
    `java-platform`
    `maven-publish`
}

dependencies {
    constraints {
        rootProject.subprojects
            .filter { it.name != project.name }
            .forEach { sub ->
                api("${sub.group}:${sub.name}:${sub.version}")
            }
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
