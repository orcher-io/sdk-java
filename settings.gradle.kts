pluginManagement {
    repositories {
        gradlePluginPortal()
        mavenCentral() // for the libraries the plugins use
    }
}

rootProject.name = "orcher"

include("proto", "processor", "sdk", "testing", "examples", "contract", "native")
