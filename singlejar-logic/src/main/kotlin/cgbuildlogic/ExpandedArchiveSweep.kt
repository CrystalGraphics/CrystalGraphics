package cgbuildlogic

import org.gradle.api.invocation.Gradle
import java.io.File

/** How long an unpacked archive is kept. */
private const val KEPT_MILLIS = 24L * 60 * 60 * 1000

/**
 * Deletes what `zipTree` unpacked more than a day ago, in every project about to run a task.
 *
 * Gradle unpacks into `build/tmp/.cache/expanded`, a new folder for each new content of an archive, and removes none.
 * With every Minecraft node unpacking the jars it renames, that reaches hundreds of gigabytes in weeks. A copy still
 * wanted is unpacked again, in seconds.
 */
internal fun sweepExpandedArchives(gradle: Gradle) {
    gradle.taskGraph.whenReady {
        val cutoff = System.currentTimeMillis() - KEPT_MILLIS
        val removed = allTasks.map { it.project }.distinct().sumOf { project ->
            sweepExpanded(project.layout.buildDirectory.get().asFile.resolve("tmp/.cache/expanded"), cutoff)
        }
        if (removed > 0) println("Removed $removed unpacked archives older than a day.")
    }
}

/** Deletes [expanded]'s folders last written before [cutoff], and says how many. */
internal fun sweepExpanded(expanded: File, cutoff: Long): Int =
    expanded.listFiles().orEmpty()
        .filter { it.isDirectory && it.lastModified() < cutoff }
        .count { old ->
            // Renamed first: Windows refuses while another build holds a file of it open, which leaves it whole
            val doomed = File(expanded, "swept-" + old.name)
            old.renameTo(doomed) && doomed.deleteRecursively()
        }
