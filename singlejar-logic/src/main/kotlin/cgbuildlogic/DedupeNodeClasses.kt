package cgbuildlogic

import org.gradle.api.DefaultTask
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.provider.Property
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.Input
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * The merged jar with the per-version host classes that every version compiles alike kept once ([NodeDedupe]).
 *
 * ```kotlin
 * tasks.register<DedupeNodeClasses>("singleDedupe") {
 *     inputJar.set(singleShadowJar.flatMap { it.archiveFile })
 *     nodePrefix.set("com/crystalgraphics/mc/modern")
 *     outputJar.set(layout.buildDirectory.file("single-jar/merged.deduped"))
 * }
 * ```
 *
 * Fails the build when the result is not sound: [NodeDedupe.verify] re-reads it.
 */
@CacheableTask
abstract class DedupeNodeClasses : DefaultTask() {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputJar: RegularFileProperty

    /** The package path the nodes sit under, such as `com/crystalgraphics/mc/modern`. */
    @get:Input
    abstract val nodePrefix: Property<String>

    @get:OutputFile
    abstract val outputJar: RegularFileProperty

    @TaskAction
    fun dedupe() {
        val result = NodeDedupe.run(inputJar.get().asFile, outputJar.get().asFile, nodePrefix.get())
        logger.lifecycle("[dedupe] {} host classes, {} dropped as copies of another version's, {} made public to cross a package",
            result.classes, result.dropped, result.widenedClasses + result.widenedMembers)
    }
}
