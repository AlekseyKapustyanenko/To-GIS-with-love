// Патч «To GIS with love» в формате ReVanced (.rvp). Собирается через patcher/patch.py rvp:
// он готовит набор (kit), качает revanced-cli и передаёт пути свойствами -Pkit=… -PrevancedCli=….
rootProject.name = "to-gis-with-love-patches"

pluginManagement { repositories { gradlePluginPortal(); mavenCentral() } }
dependencyResolutionManagement { repositories { mavenCentral() } }
