// SPDX-License-Identifier: Apache-2.0
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.kotlin.serialization)
    alias(libs.plugins.sqldelight)
}

kotlin { jvmToolchain(21) }

sqldelight {
    databases {
        create("SottoDb") {
            packageName.set("com.serigalan.sotto.store")
            dialect(libs.sqldelight.dialect)
            // A change of the tables needs a file 1.sqm, 2.sqm and so on that makes it in databases that are already
            // out there. The old ones are kept in this folder, and the build checks that the way leads to the new one:
            // ./gradlew :store:generateMainSottoDbSchema writes the present one there before the next change.
            schemaOutputDirectory.set(file("src/main/sqldelight/databases"))
            verifyMigrations.set(true)
        }
    }
}

dependencies {
    api(libs.coroutines.core)
    api(libs.serialization.json)
    api(libs.sqldelight.coroutines)

    testImplementation(libs.junit)
    testImplementation(libs.coroutines.test)
    testImplementation(libs.sqldelight.jdbc)
}

tasks.test { dependsOn("verifySqlDelightMigration") }
