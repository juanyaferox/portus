pluginManagement {
    includeBuild("build-logic")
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

rootProject.name = "portus"

include(":app")

include(":core:domain")
include(":core:presentation")

include(":adapters:sftp-jsch")
include(":adapters:database-room")
include(":adapters:prefs-datastore")
include(":adapters:crypto-keystore")
include(":adapters:local-files")
include(":adapters:network-android")
include(":adapters:documents-provider")

include(":ui:designsystem-compose")
include(":ui:compose")
