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
rootProject.name = "xyzcar"
include(":app")

// local.properties 里写 gradle.offline=true 时只用本机缓存，适合连不上 dl.google.com 的网络；升级依赖时改回 false
val localProps = java.util.Properties().apply {
    rootDir.resolve("local.properties").takeIf { it.isFile }?.inputStream()?.use { load(it) }
}
if (localProps.getProperty("gradle.offline").toBoolean()) gradle.startParameter.isOffline = true
