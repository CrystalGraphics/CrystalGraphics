package cgbuildlogic

import groovy.lang.Closure
import org.gradle.api.file.ArchiveOperations
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.Classpath
import org.gradle.api.tasks.InputFile
import org.gradle.api.tasks.Optional
import org.gradle.api.tasks.OutputDirectory
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction
import org.gradle.jvm.tasks.Jar
import xyz.wagyourtail.jvmdg.ClassDowngrader
import xyz.wagyourtail.jvmdg.compile.ApiShader
import xyz.wagyourtail.jvmdg.compile.ZipDowngrader
import xyz.wagyourtail.jvmdg.gradle.flags.ShadeFlags
import xyz.wagyourtail.jvmdg.gradle.flags.convention
import xyz.wagyourtail.jvmdg.gradle.flags.toFlags
import xyz.wagyourtail.jvmdg.gradle.task.ShadeJar
import java.io.File
import java.util.zip.Deflater
import java.util.zip.ZipFile
import javax.inject.Inject

/**
 * jvmdg's `DowngradeJar` and `ShadeJar` as ONE task: downgrades [inputFile], shades in the jvmdg runtime
 * stubs the downgrade made it reference, and writes only the finished jar. Every downgraded jar in both
 * repositories is one of these.
 *
 * ```kotlin
 * tasks.register<DowngradeShadeJar>("singleJar") {
 *     inputFile.set(singleShadowJar.flatMap { it.archiveFile })
 *     classpath.from(sourceSets["main"].compileClasspath)   // what the downgrade resolves supertypes against
 *     downgradeTo.set(JavaVersion.VERSION_1_8)
 *     shadePath.set { "com/myproject/shadow" }              // a PACKAGE path, never the jvmdg default
 *     destinationDirectory.set(layout.buildDirectory.dir("libs")); archiveFileName.set("myproject-1.0.0.jar")
 * }
 * ```
 *
 * A copy a dev run reads sets [classesDirectory] as well, and then only the classes that changed since
 * the last run are downgraded:
 *
 * ```kotlin
 * tasks.register<DowngradeShadeJar>("downgradedJar") {
 *     /* as above */
 *     classesDirectory.set(layout.buildDirectory.dir("downgraded/classes"))   // the jar's classes, unpacked
 * }
 * ```
 *
 * - Never set [classesDirectory] on a jar that ships: it is compressed for speed and built from a cache.
 * - Downgrade before shade: the shade bundles what the rewritten bytecode references.
 * - Without [classesDirectory] the output is what the two jvmdg tasks in sequence produced, byte for byte: the same calls, the same
 *   manifest (the input's), repacked by the same reproducible `Jar`.
 */
abstract class DowngradeShadeJar @Inject constructor(private val archive: ArchiveOperations) : Jar(), ShadeFlags {

    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val inputFile: RegularFileProperty

    @get:Classpath
    abstract val classpath: ConfigurableFileCollection

    @get:OutputDirectory
    @get:Optional
    abstract val classesDirectory: DirectoryProperty

    init {
        convention(this, project.gradle.sharedServices.registrations.getByName("${project.path}:jvmdgDefaultFlags").parameters as ShadeFlags)
    }

    override fun shadePath(action: Closure<String>) {
        shadePath.set { action.call(it) }
    }

    // THE Jar action, overridden rather than joined: a second @TaskAction runs beside Jar's own `copy`,
    // which would then re-read the stage jars this deletes.
    @TaskAction
    override fun copy() {
        if (classesDirectory.isPresent) incremental() else full()
    }

    private fun incremental() {
        // What a full run of this task left behind, which Windows would not let it delete
        temporaryDir.listFiles { f -> f.isFile && f.extension == "jar" }?.forEach { it.delete() }
        val input = inputFile.get().asFile
        val flags = toFlags()
        val prefix = shadePath.get().invoke(archiveFileName.get())
        val apis = downgradedApiJars(apiJar.get(), flags)
        val key = listOf(CACHE_FORMAT, downgradeTo.get(), prefix, ShadeJar::class.java.`package`.implementationVersion,
            apis.map { it.name }.sorted()).joinToString("|")
        val urls = (classpath.files + input).map { it.toURI().toURL() }.toSet()
        IncrementalDowngrade.use(File(temporaryDir, "incremental")) { cache ->
            val changed = cache.update(input, classpath.files, key) { stage, out ->
                ClassDowngrader.downgradeTo(flags).use { ZipDowngrader.downgradeZip(it, stage.toPath(), urls, out.toPath()) }
            }
            if (!changed && archiveFile.get().asFile.isFile && cache.published(classesDirectory.get().asFile)) {
                cache.commit()
                return@use
            }
            val shaded = File(cache.classes.parentFile, "shaded.jar").apply { delete() }
            ApiShader.shadeApis(flags, prefix, cache.classes, shaded, apis)
            cache.publish(shaded, classesDirectory.get().asFile)

            val entries = HashMap(IncrementalDowngrade.read(input) { !it.endsWith(".class") })
            entries.putAll(IncrementalDowngrade.read(shaded) { true })
            IncrementalDowngrade.write(archiveFile.get().asFile, entries, Deflater.BEST_SPEED)
            cache.commit()
        }
    }

    private fun full() {
        // NAMED PER EXECUTION. An IDE sync runs this task in its own daemon beside a command-line build,
        // and with fixed names each deleted the other's intermediates: NoSuchFileException on downgraded.jar.
        val downgraded = File.createTempFile("downgraded", ".jar", temporaryDir).apply { delete() }
        val shaded = File.createTempFile("shaded", ".jar", temporaryDir).apply { delete() }
        ClassDowngrader.downgradeTo(toFlags()).use {
            ZipDowngrader.downgradeZip(it, inputFile.get().asFile.toPath(), classpath.files.map { f -> f.toURI().toURL() }.toSet(), downgraded.toPath())
        }
        ApiShader.shadeApis(toFlags(), shadePath.get().invoke(archiveFileName.get()), downgraded, shaded, downgradedApiJars(apiJar.get(), toFlags()))

        val manifestFile = File.createTempFile("input-manifest", ".MF", temporaryDir).apply { delete() }
        // The DOWNGRADED jar's manifest, as jvmdg's own tasks take it: the downgrade adds JvmDowngrader-Version.
        ZipFile(downgraded).use { zip ->
            zip.getEntry("META-INF/MANIFEST.MF")?.let { entry -> zip.getInputStream(entry).use { manifestFile.writeBytes(it.readBytes()) } }
        }
        if (manifestFile.isFile) manifest { from(manifestFile) }
        from(archive.zipTree(shaded))
        super.copy()
        downgraded.delete()
        shaded.delete()
        manifestFile.delete()
    }

    private companion object {
        /** Bumped when what [IncrementalDowngrade] keeps changes meaning. */
        const val CACHE_FORMAT = 1
    }
}
