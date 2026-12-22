// SPDX-License-Identifier: Apache-2.0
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
        // Signal publishes libsignal and RingRTC here only.
        maven("https://build-artifacts.signal.org/libraries/maven/") {
            content { includeGroupByRegex("org\\.signal.*") }
        }
    }
}

rootProject.name = "sotto"

// What each module may know is checked by gradle/rules.gradle.kts and explained in docs/architecture.md.
include(":app", ":ui", ":calls", ":signal", ":core", ":store", ":protos")

// The building blocks of every screen, a git submodule: https://github.com/Serigalan/kompakt-kit
include(":kit")
project(":kit").projectDir = file("kompakt-kit/kit")
