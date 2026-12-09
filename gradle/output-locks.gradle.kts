// Two builds of one checkout run at once: compiling against a class folder or a jar the other is rewriting fails with
// "cannot access", "package does not exist" or "unable to delete". So a task locks each module whose build/ folder it
// writes or reads, for as long as it runs. Builds touching different modules, or only reading one, run side by side.
//
// A game and a test run are long, so they hold nothing once they start: they read copies of their own instead
// (CrystalGUI's gradle/run-copies.gradle.kts for games, below for tests).
//
// Both root build scripts apply this. -PcgNoOutputLocks builds without it.

import org.gradle.tooling.events.FinishEvent
import org.gradle.tooling.events.OperationCompletionListener
import org.gradle.tooling.events.task.TaskFinishEvent
import java.io.File
import java.io.RandomAccessFile
import javax.inject.Inject

/**
 * The holders of the checkout's locks, in {@code .gradle/output-locks.txt}: a line each, process|build|task|mode|module.
 * A task is named by its path in the whole build tree, as the events of its finish name it. It takes all of its locks at
 * once or none, so nothing waits for a lock while holding one. A wait that lasts too long is given up: a build that goes
 * ahead unprotected can be run again, and one that waits for ever cannot.
 */
abstract class OutputLocks : BuildService<OutputLocks.Settings>, OperationCompletionListener, AutoCloseable,
    java.util.function.BiFunction<String, List<Any?>, Any?> {
    interface Settings : BuildServiceParameters {
        val checkout: Property<String>
        val build: Property<String>
    }

    private class Entry(val pid: Long, val build: String, val task: String, val mode: String, val module: String) {
        override fun toString() = "$pid|$build|$task|$mode|$module"
    }

    private val PATIENCE = System.getProperty("cg.locks.patience", "600000").toLong()
    private val logger = Logging.getLogger("output-locks")
    private val me = ProcessHandle.current().pid()
    private val checkout = parameters.checkout.get()
    private val build = parameters.build.get()
    private val table = File("$checkout/.gradle/output-locks.txt")

    /** A file lock is the whole JVM's, so its threads take turns on one object every build in it sees. */
    private fun <T> withTable(change: (MutableList<Entry>) -> T): T = synchronized("cg.output-locks".intern()) {
        table.parentFile.mkdirs()
        RandomAccessFile(table, "rw").use { file ->
            file.channel.lock().use {
                val bytes = ByteArray(file.length().toInt()).also { all -> file.readFully(all) }
                val entries = String(bytes).lineSequence().filter { it.isNotBlank() }.map { it.split('|') }
                    .map { Entry(it[0].toLong(), it[1], it[2], it[3], it[4]) }
                    // A killed build's entries go with its process
                    .filter { ProcessHandle.of(it.pid).isPresent }.toMutableList()
                val result = change(entries)
                val out = entries.joinToString("\n").toByteArray()
                file.setLength(0)
                file.seek(0)
                file.write(out)
                result
            }
        }
    }

    /** The module whose build folder {@code file} is in; null for anything a build does not write. */
    fun moduleOf(file: File): String? {
        val path = file.absoluteFile.invariantSeparatorsPath
        if (!path.startsWith("$checkout/")) return null
        val at = "$path/".indexOf("/build/", checkout.length)
        return if (at < 0) null else path.substring(checkout.length, at).ifEmpty { "/" }
    }

    fun acquire(task: String, writes: Set<String>, reads: Set<String>) {
        if (writes.isEmpty() && reads.isEmpty()) return
        val began = System.currentTimeMillis()
        var said = 0L
        while (true) {
            val blocker = withTable { all ->
                all.removeAll { it.pid == me && it.build == build && it.task == task }
                val others = all.filter { it.pid != me }
                // A waiting writer holds back new readers, or a stream of them would never let it in
                val blocking = others.firstOrNull { it.module in writes && it.mode != "want" }
                    ?: others.firstOrNull { it.module in reads && it.mode != "read" }
                if (blocking == null) {
                    writes.forEach { all.add(Entry(me, build, task, "write", it)) }
                    reads.forEach { all.add(Entry(me, build, task, "read", it)) }
                } else writes.forEach { all.add(Entry(me, build, task, "want", it)) }
                blocking
            } ?: break
            if (System.currentTimeMillis() - began > PATIENCE) {
                logger.warn("[locks] $task gives up on process ${blocker.pid}'s ${blocker.task} after ${PATIENCE / 1000} s and runs without its locks")
                release(task)
                return
            }
            if (System.currentTimeMillis() - said > 60_000) {
                said = System.currentTimeMillis()
                logger.lifecycle("[locks] $task waits for process ${blocker.pid}'s ${blocker.task} on ${blocker.module}")
            }
            Thread.sleep(100)
        }
        if (said != 0L) logger.lifecycle("[locks] $task waited ${System.currentTimeMillis() - began} ms")
    }

    // By process and task alone: a build tree's task paths are unique, and any of its builds may hear of the finish
    fun release(task: String) = withTable { all -> all.removeAll { it.pid == me && it.task == task } }

    /**
     * The calls other code makes, through a JDK type: this script is loaded once for CrystalGUI and once for each build
     * that applies it, and a service the configuration cache restores can come from the other load, whose class is not
     * this one.
     */
    @Suppress("UNCHECKED_CAST")
    override fun apply(call: String, arguments: List<Any?>): Any? = when (call) {
        "acquire" -> acquire(arguments[0] as String, arguments[1] as Set<String>, arguments[2] as Set<String>)
        "release" -> release(arguments[0] as String)
        "moduleOf" -> moduleOf(arguments[0] as File)
        else -> throw IllegalArgumentException(call)
    }

    override fun onFinish(event: FinishEvent) {
        if (event is TaskFinishEvent) release(event.descriptor.taskPath)
    }

    /** At the end of the build: nothing of it outlives it in a daemon that does. */
    override fun close() {
        withTable { all -> all.removeAll { it.pid == me && it.build == build } }
    }
}

abstract class Listening @Inject constructor(val events: BuildEventsListenerRegistry)

/**
 * The one hook before Gradle reads a task's inputs to see whether it is up to date. A class of its own, holding no
 * script reference, so the configuration cache can store it.
 */
class HoldsLocks(val locks: Provider<out java.util.function.BiFunction<String, List<Any?>, Any?>>, val path: String) : Spec<Task> {
    /** The files and folders a collection is made of, without listing what is inside a folder: a task's sources are thousands. */
    private fun roots(collection: FileCollection): List<File> {
        val out = ArrayList<File>()
        (collection as org.gradle.api.internal.file.FileCollectionInternal).visitStructure(object : org.gradle.api.internal.file.FileCollectionStructureVisitor {
            override fun visitCollection(source: org.gradle.api.internal.file.FileCollectionInternal.Source, contents: Iterable<File>) { contents.forEach { out.add(it) } }
            override fun visitFileTree(root: File, patterns: org.gradle.api.tasks.util.PatternSet, fileTree: org.gradle.api.internal.file.FileTreeInternal) { out.add(root) }
            override fun visitFileTreeBackedByFile(file: File, fileTree: org.gradle.api.internal.file.FileTreeInternal, sourceTree: org.gradle.api.internal.file.collections.FileSystemMirroringFileTree) { out.add(file) }
        })
        return out
    }

    override fun isSatisfiedBy(task: Task): Boolean {
        val service = locks.get()
        fun modules(files: () -> Iterable<File>) = files().mapNotNullTo(sortedSetOf()) { service.apply("moduleOf", listOf(it)) as String? }
        val writes = modules { task.outputs.files.files + ((task as? Delete)?.targetFiles?.files ?: emptySet()) }
        service.apply("acquire", listOf(path, writes, modules { roots(task.inputs.files) } - writes))
        return true
    }
}

/** The directory whose builds share these locks: CrystalGUI's when this is its CrystalGraphics, else this build's. */
val checkout: File = rootDir.absoluteFile.let { here ->
    val parent = here.parentFile
    if (here.name == "CrystalGraphics" && File(parent, "settings.gradle.kts").isFile) parent else here
}

if (!providers.gradleProperty("cgNoOutputLocks").isPresent) {
    val buildRoot = rootDir.absolutePath
    val locks = gradle.sharedServices.registerIfAbsent("cgOutputLocks:$buildRoot", OutputLocks::class) {
        parameters.checkout.set(checkout.invariantSeparatorsPath.trimEnd('/'))
        parameters.build.set(buildRoot)
    }
    objects.newInstance<Listening>().events.onTaskCompletion(locks)

    allprojects {
        val projectFiles = objects
        val checkoutDir = checkout
        val calls: Provider<out java.util.function.BiFunction<String, List<Any?>, Any?>> = locks
        tasks.configureEach {
            val task = this
            // As the event of its finish names it, in a build this one includes too
            val path = project.buildTreePath.trimEnd(':') + ":" + task.name
            usesService(locks)
            onlyIf("holds its output locks", HoldsLocks(locks, path))
            // Released by the finish event, not a doLast: after the actions Gradle still reads the outputs, to
            // fingerprint them and, with the build cache on, to pack them
            if (task is JavaExec) task.doFirst("hold nothing while it runs") { calls.get().apply("release", listOf(path)) }
            if (task is Test) task.doFirst("run from copies") {
                val service = calls.get()
                val copies = File(checkoutDir, "build/run-copies")
                // Folders left by test runs whose daemon is gone
                copies.listFiles { f -> f.name.startsWith("test-") }?.forEach { old ->
                    val pid = old.name.split('-')[1].toLongOrNull()
                    if (pid != null && !ProcessHandle.of(pid).isPresent) old.deleteRecursively()
                }
                val into = copies.resolve("test-${ProcessHandle.current().pid()}-${Integer.toHexString((buildRoot + path).hashCode())}")
                into.deleteRecursively()
                fun place(file: File): File {
                    if (service.apply("moduleOf", listOf(file)) == null || !file.exists()) return file
                    val copy = into.resolve(file.absoluteFile.relativeTo(checkoutDir))
                    if (!copy.exists()) file.copyRecursively(copy)
                    return copy
                }
                task.classpath = projectFiles.fileCollection().from(task.classpath.files.map(::place))
                task.testClassesDirs = projectFiles.fileCollection().from(task.testClassesDirs.files.map(::place))
                service.apply("release", listOf(path))
            }
        }
    }
}
