pluginManagement {
    repositories {
        google()
        mavenCentral()
        gradlePluginPortal()
    }
}
dependencyResolutionManagement {
    repositoriesMode.set(RepositoriesMode.FAIL_ON_PROJECT_REPOS)
    repositories {
        google()
        mavenCentral()
        // libadb-android (установка приложения на часы по ADB через Wi‑Fi)
        maven("https://jitpack.io") { content { includeGroupByRegex("com\\.github\\.MuntashirAkon.*") } }
    }
}
rootProject.name = "to-gis-with-love"
include(":wear")
include(":render-common", ":render-phone", ":render-wear")
include(":hybrid-wear")
include(":render-dgis")
