enableFeaturePreview("TYPESAFE_PROJECT_ACCESSORS")

dependencyResolutionManagement {
    repositories {
        mavenCentral() // SnakeYaml, json-simple, Guava, Kyori event, bStats, mysql-connector-j, lmili-api
        maven("https://repo.viaversion.com/") // ViaVersion (bukkit hook)
        maven("https://repo.papermc.io/repository/maven-public/") // paperweight, Adventure
        maven("https://repo.extendedclip.com/content/repositories/placeholderapi/") // PlaceholderAPI
        maven("https://repo.opencollab.dev/maven-snapshots/") // Floodgate
        maven("https://repo.purpurmc.org/snapshots") // Purpur API
        maven("https://jitpack.io") // Vault, YamlAssist, PremiumVanish
        maven("https://mvn.lib.co.nz/public") // LibsDisguises
    }
}

pluginManagement {
    includeBuild("build-logic")
    repositories {
        maven("https://repo.spongepowered.org/repository/maven-public/")
        maven("https://maven.aliyun.com/repository/public")
        mavenCentral()
        maven("https://maven.fabricmc.net/")
        maven("https://maven.architectury.dev/")
        maven("https://maven.minecraftforge.net/")
        maven("https://maven.neoforged.net/releases/")
        gradlePluginPortal()
    }
}

rootProject.name = "TAB-LMili"

include(":api")
include(":shared")
include(":bukkit")
include(":bukkit:paper_26_2")
include(":jar")
