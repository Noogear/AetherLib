val snakeYamlVersion: String by project

dependencies {
    api(project(":aether-config-core"))
    api("org.yaml:snakeyaml:$snakeYamlVersion")
}
