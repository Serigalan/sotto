// SPDX-License-Identifier: Apache-2.0
plugins {
    alias(libs.plugins.kotlin.jvm)
    alias(libs.plugins.wire)
}

kotlin { jvmToolchain(21) }

wire {
    kotlin {}
}

dependencies {
    api(libs.wire.runtime)
}
