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
