// Every build folder in this checkout, kept out of IntelliJ's index. A build loading one node leaves the others plain
// folders to the IDE, which then indexes their jars' expanded classes.

import org.gradle.plugins.ide.idea.model.IdeaModel

fun buildDirs(dir: File, depth: Int): List<File> = dir.listFiles().orEmpty()
    .filter { it.isDirectory && it.name != "src" && !it.name.startsWith(".") }
    .flatMap {
        when {
            it.name == "build" -> listOf(it)
            depth > 0 -> buildDirs(it, depth - 1)
            else -> emptyList()
        }
    }

// Read only while IntelliJ syncs: no other build walks the checkout.
if (System.getProperty("idea.sync.active") != null) {
    val found = buildDirs(rootDir, 6)
    extensions.configure<IdeaModel> { module.excludeDirs = module.excludeDirs + found }
}
