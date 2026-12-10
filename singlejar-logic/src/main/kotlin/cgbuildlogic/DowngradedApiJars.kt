package cgbuildlogic

import xyz.wagyourtail.jvmdg.ClassDowngrader
import xyz.wagyourtail.jvmdg.cli.Flags
import xyz.wagyourtail.jvmdg.compile.ZipDowngrader
import xyz.wagyourtail.jvmdg.gradle.task.ShadeJar
import java.io.File
import java.nio.file.Path

private const val JAVA_8_CLASS = 52

/** jvmdg's API jars at the target Java, downgraded once beside themselves in Gradle's cache, as its ShadeJar keeps them. */
internal fun downgradedApiJars(apis: Collection<File>, flags: Flags): Set<File> = apis.map { api ->
    val version = ShadeJar::class.java.`package`.implementationVersion ?: "0.7.0"
    // Java 8's keeps jvmdg's own name; another target is a different jar
    val target = if (flags.classVersion == JAVA_8_CLASS) "" else "-${flags.classVersion}"
    val downgraded = api.resolveSibling(api.nameWithoutExtension + "-downgraded-$version$target.jar")
    if (!downgraded.exists()) {
        ClassDowngrader.downgradeTo(flags).use { ZipDowngrader.downgradeZip(it, api.toPath(), emptySet(), downgraded.toPath()) }
    }
    downgraded
}.toSet()
