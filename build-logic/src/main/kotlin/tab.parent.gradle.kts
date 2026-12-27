plugins {
    id("tab.parent")
}

allprojects {
    group = "me.neznamy"
    version = "6.2.2-SNAPSHOT"
    description = "An all-in-one solution that works"

    ext.set("id", "tab-lmili")
    ext.set("website", "https://github.com/NEZNAMY/TAB")
    ext.set("author", "NEZNAMY")
    ext.set("credits", "Joseph T. McQuigg (JT122406)")
}

// LMili 专版：只保留服务端平台与其 NMS 实现。
val platformPaths = setOf(
    ":bukkit",
    ":bukkit:paper_26_2"
)

val specialPaths = setOf(
    ":api",
    ":shared"
)

subprojects {
    when (path) {
        in platformPaths -> plugins.apply("tab.platform-conventions")
        in specialPaths -> plugins.apply("tab.standard-conventions")
        else -> plugins.apply("tab.base-conventions")
    }
}
