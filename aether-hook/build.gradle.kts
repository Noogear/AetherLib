val paperApiVersion: String by project
val packetEventsVersion: String by project

dependencies {
    compileOnly("io.papermc.paper:paper-api:$paperApiVersion")
    compileOnly("com.github.retrooper:packetevents-spigot:$packetEventsVersion")

    testImplementation("io.papermc.paper:paper-api:$paperApiVersion")
    testImplementation("com.github.retrooper:packetevents-spigot:$packetEventsVersion")
}
