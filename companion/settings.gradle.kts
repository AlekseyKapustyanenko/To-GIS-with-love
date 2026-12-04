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
    }
}
rootProject.name = "to-gis-with-love"
include(":wear")
include(":render-common", ":render-phone", ":render-wear")
include(":hybrid-wear")
include(":render-dgis")
