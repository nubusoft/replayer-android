// SPDX-License-Identifier: GPL-3.0-or-later
// Copyright the Replayer authors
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
rootProject.name = "replayer-android"
include(":app")
include(":baselineprofile")
