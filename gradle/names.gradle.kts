// SPDX-License-Identifier: Apache-2.0
//
// Native code finds Java classes by their names, and R8 changes names and leaves out what nobody seems to use. What
// that breaks is broken in a release only, where no test looks. So each release is compared with what its native
// libraries say themselves; app/rules.pro names what has to stay.

import java.util.zip.ZipFile

/** As many letters tell where in a library the name of a class may begin. */
val firstLetters = 8

val checkNames = tasks.register("checkNames") {
    group = "verification"
    description = "Checks that the release has every class its native libraries name, whole and under that name."
    val mapping = layout.projectDirectory.dir("app/build/outputs/mapping/release")
    val apks = layout.projectDirectory.dir("app/build/outputs/apk/release")
    inputs.dir(mapping)
    inputs.dir(apks)
    val letters = firstLetters
    doLast {
        // Every class by the name it has in its sources, and what became of it; null if it is as it was.
        val changes = HashMap<String, String?>()
        var owner = ""
        // The names of its members: those that are still there, and what others turned into. One that was built into
        // another one shows up among these as well, so only a name that is nowhere the same any more is lost.
        val same = HashSet<String>()
        val renamed = LinkedHashMap<String, String>()
        fun close() {
            if (changes[owner] == null) renamed.entries.firstOrNull { it.key !in same }?.let { changes[owner] = "calls its ${it.key} ${it.value}" }
            same.clear()
            renamed.clear()
        }
        mapping.file("mapping.txt").asFile.forEachLine { line ->
            if (line.trimStart().startsWith("#") || " -> " !in line) return@forEachLine
            val (before, now) = line.trim().removeSuffix(":").split(" -> ")
            if (!line.startsWith(" ")) {
                close()
                owner = before
                changes[owner] = if (now == before) null else "is called $now"
            } else {
                val member = before.substringBefore('(').substringAfterLast(' ')
                // Constructors, what comes from another class, and what only the compiler gave a name.
                val own = member.none { it in ".<$" }
                if (member == now) same += member else if (own) renamed[member] = now
            }
        }
        close()
        // What was left out. A line without indent is a class, or with a colon one that lost the members below it.
        mapping.file("usage.txt").asFile.forEachLine { line ->
            if (!line.startsWith(" ")) {
                owner = line.removeSuffix(":")
                if (!line.endsWith(":")) changes[owner] = "is gone"
            } else if ("<clinit>" !in line && changes[owner] == null) changes[owner] = "lost ${line.trim()}"
        }

        // Libraries write names with slashes or with dots, some of them one right after the other. The longest that
        // fits is meant: a shorter one may only be how it begins.
        val names = changes.keys.filter { it.length >= letters }.flatMap { setOf(it, it.replace('.', '/')) }
            .groupBy { it.take(letters) }.mapValues { (_, all) -> all.sortedByDescending { it.length } }
        val lost = sortedSetOf<String>()
        for (apk in apks.asFile.listFiles().orEmpty().filter { it.extension == "apk" }) ZipFile(apk).use { zip ->
            for (library in zip.entries().asSequence().filter { it.name.endsWith(".so") }) {
                val text = zip.getInputStream(library).use { it.readBytes() }.toString(Charsets.ISO_8859_1)
                for (i in 0..text.length - letters) {
                    val name = names[text.substring(i, i + letters)]?.firstOrNull { text.startsWith(it, i) }?.replace('/', '.') ?: continue
                    changes[name]?.let { lost += "${library.name.substringAfterLast('/')} looks for $name, which $it" }
                }
            }
        }
        if (lost.isNotEmpty()) throw GradleException("${lost.size} classes are missing in the release, see app/rules.pro:\n" + lost.take(20).joinToString("\n"))
    }
}

project(":app") {
    tasks.matching { it.name == "assembleRelease" }.configureEach { finalizedBy(checkNames) }
}
