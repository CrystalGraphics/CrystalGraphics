package cgbuildlogic

import org.objectweb.asm.ClassReader
import org.objectweb.asm.ClassVisitor
import org.objectweb.asm.MethodVisitor
import org.objectweb.asm.Opcodes
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.nio.channels.FileLock
import java.nio.channels.OverlappingFileLockException
import java.security.MessageDigest
import java.util.Properties
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream

/**
 * What [DowngradeShadeJar] keeps between runs so that only the classes that changed are downgraded again.
 *
 * ```kotlin
 * IncrementalDowngrade.use(File(temporaryDir, "incremental")) { cache ->
 *     if (!cache.update(input, classpath, key) { stage, out -> /* downgrade the jar `stage` into `out` */ }) return@use
 *     // cache.classes is now the whole downgraded jar, unshaded
 *     cache.publish(shaded, classesDirectory)
 *     cache.commit()   // last: without it the next run starts from nothing
 * }
 * ```
 *
 * - The unit is a top-level class with its nested classes: the downgrade rewrites nestmates together.
 * - Everything is redone when [key] changes, or when a class of the input or the classpath that was there
 *   before changes what the downgrade resolves through: its supertypes, or the methods of a class that
 *   extends a JDK one. A class added or removed redoes nothing else: whatever names it was recompiled.
 * - A second daemon on the same module gets a throwaway cache and redoes everything, rather than waiting.
 */
internal class IncrementalDowngrade private constructor(private val dir: File) {

    /** The downgraded, unshaded classes of the whole input, with its manifest. */
    val classes = File(dir, "downgraded.jar")

    private val stateFile = File(dir, "state.properties")
    private val shapesFile = File(dir, "shapes.txt")
    /** By classpath entry as [stamp] names it, each class's shape; the input's own under [INPUT]. */
    private val shapes = linkedMapOf<String, Map<String, String>>()
    private val state = Properties()
    private val next = Properties()

    /**
     * Brings [classes] up to date with [input]; [downgrade] is handed a jar of the classes to redo. False when
     * neither the classes nor the input jar changed, so what was made of them stands (and is committed).
     */
    fun update(input: File, classpath: Collection<File>, key: String, downgrade: (stage: File, out: File) -> Unit): Boolean {
        if (stateFile.isFile) stateFile.inputStream().use(state::load)
        // Gone until commit(): a run killed halfway leaves a cache nobody trusts
        stateFile.delete()

        val groups = sortedMapOf<String, MutableList<Pair<String, ByteArray>>>()
        var manifest = ByteArray(0)
        ZipFile(input).use { zip ->
            for (entry in zip.entries()) {
                if (entry.name == MANIFEST) manifest = zip.getInputStream(entry).use { it.readBytes() }
                if (!isClass(entry.name)) continue
                groups.getOrPut(group(entry.name)) { mutableListOf() }.add(entry.name to zip.getInputStream(entry).use { it.readBytes() })
            }
        }

        val before = readShapes()
        val own = hashMapOf<String, String>()
        groups.values.forEach { members -> members.forEach { (_, bytes) -> shape(bytes, own) } }
        shapes[INPUT] = own
        for (entry in classpath) if (entry.exists() && entry != input) {
            val stamp = stamp(entry)
            shapes[stamp] = before[stamp] ?: shapesOf(entry)
        }
        val old = merged(before)
        val reshaped = merged(shapes).any { (name, shape) -> old[name].let { it != null && it != shape } }
        val fullKey = digest(listOf(key, String(manifest, Charsets.ISO_8859_1)))
        val full = !classes.isFile || reshaped || state.getProperty("key") != fullKey
        next["key"] = fullKey
        next["input"] = "${input.length()}|${input.lastModified()}"

        val changed = groups.filter { (name, members) ->
            val crc = CRC32()
            members.sortedBy { it.first }.forEach { (path, bytes) -> crc.update(path.toByteArray()); crc.update(bytes) }
            next["g.$name"] = crc.value.toString(16)
            full || state.getProperty("g.$name") != next.getProperty("g.$name")
        }
        val gone = if (full) emptySet() else state.stringPropertyNames()
            .filter { it.startsWith("g.") }.map { it.substring(2) }.filterTo(mutableSetOf()) { it !in groups }
        if (changed.isEmpty() && gone.isEmpty() && !full) return state.getProperty("input") != next.getProperty("input")

        val redone = sortedMapOf<String, ByteArray>()
        if (changed.isNotEmpty()) {
            val stage = File(dir, "stage.jar")
            val out = File(dir, "stage-downgraded.jar").apply { delete() }
            val entries = sortedMapOf<String, ByteArray>()
            changed.values.forEach { members -> members.forEach { (path, bytes) -> entries[path] = bytes } }
            if (manifest.isNotEmpty()) entries[MANIFEST] = manifest
            write(stage, entries, 0)
            downgrade(stage, out)
            redone.putAll(read(out) { it == MANIFEST || isClass(it) })
        }
        if (!full) {
            for ((name, bytes) in read(classes) { isClass(it) }) {
                val owner = group(name)
                if (owner !in changed && owner !in gone) redone.putIfAbsent(name, bytes)
            }
            if (MANIFEST !in redone) read(classes) { it == MANIFEST }[MANIFEST]?.let { redone[MANIFEST] = it }
        }
        write(classes, redone, 0)
        return true
    }

    /** Whether [into] still holds what the last [publish] left there; keeps its record when it does. */
    fun published(into: File): Boolean {
        val files = state.stringPropertyNames().filter { it.startsWith("p.") }
        if (files.isEmpty() || !files.all { File(into, it.substring(2)).isFile }) return false
        files.forEach { next[it] = state.getProperty(it) }
        return true
    }

    /** Makes [into] hold exactly [jar]'s classes, writing only the files that differ so the others keep their time. */
    fun publish(jar: File, into: File) {
        val wanted = HashSet<File>()
        ZipFile(jar).use { zip ->
            for (entry in zip.entries()) {
                if (entry.isDirectory || !entry.name.endsWith(".class")) continue
                val file = File(into, entry.name)
                wanted.add(file)
                val crc = entry.crc.toString(16)
                next["p.${entry.name}"] = crc
                if (state.getProperty("p.${entry.name}") == crc && file.length() == entry.size) continue
                file.parentFile.mkdirs()
                file.writeBytes(zip.getInputStream(entry).use { it.readBytes() })
            }
        }
        into.walkBottomUp().forEach { file ->
            if (file.isFile && file !in wanted) file.delete()
            else if (file.isDirectory && file != into && file.list().isNullOrEmpty()) file.delete()
        }
    }

    fun commit() {
        shapesFile.bufferedWriter().use { out ->
            for ((stamp, classes) in shapes) {
                out.write("@$stamp\n")
                for ((name, shape) in classes) out.write("$name $shape\n")
            }
        }
        // Last: it is what says the rest can be trusted
        stateFile.outputStream().use { next.store(it, null) }
    }

    private fun readShapes(): Map<String, Map<String, String>> {
        val read = linkedMapOf<String, HashMap<String, String>>()
        if (state.isEmpty || !shapesFile.isFile) return read
        var current = HashMap<String, String>()
        shapesFile.forEachLine { line ->
            if (line.startsWith("@")) current = HashMap<String, String>().also { read[line.substring(1)] = it }
            else current[line.substringBefore(' ')] = line.substringAfter(' ')
        }
        return read
    }

    /** A jar is read once while its size and time stand; a directory every time. */
    private fun stamp(entry: File) =
        if (entry.isFile) "${entry.absolutePath}|${entry.length()}|${entry.lastModified()}" else "${entry.absolutePath}|${System.nanoTime()}"

    private fun shapesOf(entry: File): Map<String, String> {
        val found = hashMapOf<String, String>()
        if (entry.isFile) {
            ZipFile(entry).use { zip ->
                for (e in zip.entries()) if (isClass(e.name)) shape(zip.getInputStream(e).use { it.readBytes() }, found)
            }
        } else {
            entry.walkTopDown().filter { it.isFile && it.name.endsWith(".class") }.forEach { shape(it.readBytes(), found) }
        }
        return found
    }

    /** One shape a class: the first entry naming it wins, as it does on a classpath. */
    private fun merged(all: Map<String, Map<String, String>>): Map<String, String> {
        val merged = HashMap<String, String>()
        all.values.forEach { classes -> classes.forEach { (name, shape) -> merged.putIfAbsent(name, shape) } }
        return merged
    }

    companion object {
        private const val MANIFEST = "META-INF/MANIFEST.MF"
        private const val INPUT = "input"

        /** Runs [work] on the cache under [dir], or on a throwaway one while another process holds it. */
        fun <T> use(dir: File, work: (IncrementalDowngrade) -> T): T {
            dir.mkdirs()
            RandomAccessFile(File(dir, "lock"), "rw").use { file ->
                val lock: FileLock? = try { file.channel.tryLock() } catch (_: OverlappingFileLockException) { null }
                if (lock != null) return lock.use { work(IncrementalDowngrade(dir)) }
            }
            val own = File.createTempFile("alone", "", dir).apply { delete(); mkdirs() }
            try {
                return work(IncrementalDowngrade(own))
            } finally {
                own.deleteRecursively()
            }
        }

        /** [entries] and their directories, in name order with one fixed time. */
        fun write(jar: File, entries: Map<String, ByteArray>, level: Int) {
            val names = sortedSetOf<String>()
            for (name in entries.keys) {
                var slash = name.indexOf('/')
                while (slash >= 0) {
                    names.add(name.substring(0, slash + 1))
                    slash = name.indexOf('/', slash + 1)
                }
                names.add(name)
            }
            // The manifest first, as JarInputStream expects
            val ordered = listOf("META-INF/", MANIFEST).filter { it in names } + names.filter { it != "META-INF/" && it != MANIFEST }
            val bytes = ByteArrayOutputStream()
            ZipOutputStream(bytes).use { zip ->
                zip.setLevel(level)
                for (name in ordered) {
                    zip.putNextEntry(ZipEntry(name).apply { time = FIXED_TIME })
                    entries[name]?.let(zip::write)
                    zip.closeEntry()
                }
            }
            jar.parentFile.mkdirs()
            jar.writeBytes(bytes.toByteArray())
        }

        fun read(jar: File, wanted: (String) -> Boolean): Map<String, ByteArray> = ZipFile(jar).use { zip ->
            zip.entries().asSequence().filter { !it.isDirectory && wanted(it.name) }
                .associate { e -> e.name to zip.getInputStream(e).use { it.readBytes() } }
        }

        // Gradle's own constant for a reproducible archive
        private const val FIXED_TIME = 318_211_200_000L

        private fun isClass(name: String) = name.endsWith(".class") && !name.startsWith("META-INF/versions/")

        /** `a/b/Outer$Inner.class` and `a/b/Outer.class` are both `a/b/Outer`. */
        private fun group(name: String): String {
            val base = name.removeSuffix(".class")
            val nested = base.indexOf('$', base.lastIndexOf('/') + 2)
            return if (nested < 0) base else base.substring(0, nested)
        }

        private fun shape(bytes: ByteArray, into: MutableMap<String, String>) {
            val reader = ClassReader(bytes)
            val line = StringBuilder().append(reader.access and Opcodes.ACC_INTERFACE)
                .append(' ').append(reader.superName).append(' ').append(reader.interfaces.joinToString(","))
            val superName = reader.superName
            // A method here can shadow one the downgrade would stub on the JDK type
            if (superName != null && superName.startsWith("java/") && superName !in PLAIN_SUPERS) {
                reader.accept(object : ClassVisitor(Opcodes.ASM9) {
                    override fun visitMethod(access: Int, name: String, descriptor: String, signature: String?, exceptions: Array<out String>?): MethodVisitor? {
                        line.append(' ').append(name).append(descriptor)
                        return null
                    }
                }, ClassReader.SKIP_CODE or ClassReader.SKIP_DEBUG or ClassReader.SKIP_FRAMES)
            }
            into[reader.className] = digest(listOf(line.toString()))
        }

        private val PLAIN_SUPERS = setOf("java/lang/Object", "java/lang/Enum", "java/lang/Record")

        private fun digest(lines: List<String>): String {
            val sha = MessageDigest.getInstance("SHA-1")
            lines.forEach { sha.update(it.toByteArray()); sha.update(10) }
            return sha.digest().joinToString("") { "%02x".format(it) }
        }
    }
}
