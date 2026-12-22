// SPDX-License-Identifier: Apache-2.0
//
// Rules of this repository that a compiler does not check. `./gradlew rules` runs them, and so does `check`.

/** Which imports a module must do without, by the start of the package name. */
val forbidden = mapOf(
    "store" to listOf("android.", "androidx.", "org.signal.", "org.webrtc.", "org.whispersystems.", "org.thoughtcrime."),
    "core" to listOf("android.", "androidx.", "org.signal.", "org.webrtc.", "org.whispersystems.", "org.thoughtcrime."),
    "signal" to listOf("android.", "androidx.", "org.signal.ringrtc.", "org.webrtc."),
    "calls" to listOf("org.signal.libsignal.", "org.whispersystems.", "com.serigalan.sotto.signal."),
    "ui" to listOf("org.signal.", "org.webrtc.", "com.serigalan.sotto.store.", "com.serigalan.sotto.signal.", "com.serigalan.sotto.core."),
    "app" to listOf("org.signal.ringrtc.", "org.webrtc.", "org.whispersystems.", "org.thoughtcrime."),
)

/** Longer files are split by topic. */
val mostLines = 500

val rules = tasks.register("rules") {
    group = "verification"
    description = "Checks module boundaries, licence headers and the length of files."
    val root = layout.projectDirectory.asFile
    val sources = files(forbidden.keys.map { fileTree("$it/src") { include("**/*.kt", "**/*.sq", "**/*.sqm") } })
    inputs.files(sources)
    val modules = forbidden
    val most = mostLines
    doLast {
        val problems = ArrayList<String>()
        for (file in sources) {
            val path = file.relativeTo(root).invariantSeparatorsPath
            val lines = file.readLines()
            val mark = if (file.extension == "kt") "//" else "--"
            if (lines.firstOrNull() != "$mark SPDX-License-Identifier: Apache-2.0") problems += "$path: the first line must name the licence"
            if (lines.size > most) problems += "$path: ${lines.size} lines, at most $most"
            if ("/test/" in path) continue
            val banned = modules.getValue(path.substringBefore('/'))
            for ((i, line) in lines.withIndex()) {
                val name = line.substringAfter("import ", "").trim()
                if (banned.any { name.startsWith(it) }) problems += "$path:${i + 1}: this module must not know $name"
            }
        }
        if (problems.isNotEmpty()) throw GradleException(problems.joinToString("\n", prefix = "Rules broken:\n"))
    }
}

subprojects {
    if (name != "kit") tasks.matching { it.name == "check" }.configureEach { dependsOn(rules) }
}
