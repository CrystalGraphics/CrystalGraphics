import java.io.File

// Several builds at once can take every thread and leave none for the person at the machine. Each build's process is
// pinned to the same few threads, and what it starts inherits that, so all builds together stay off the rest. A game is
// handed every thread back.
//
// Half the threads by default. -PcgCpus=<n>, or cgCpus=<n> in ~/.gradle/gradle.properties, sets how many; 0 turns it off.
// Windows only. A build that includes this one is not pinned.

// Every thread of the machine: what the process itself may use shrinks once it is pinned
val threads = System.getenv("NUMBER_OF_PROCESSORS")?.toIntOrNull() ?: 0
val asked = providers.gradleProperty("cgCpus").orNull?.toInt() ?: (threads / 2)
// A build started from the IDE is one somebody is waiting for: it runs at normal priority and outranks the sessions'
// builds on the threads they share. The daemon starts at low priority, and goes back to it for a build that is not.
val waiting = System.getProperty("idea.active") != null
// A file, because the daemon forgets system properties between builds
val raised = File(System.getProperty("java.io.tmpdir"), "cg-raised-${ProcessHandle.current().pid()}")

/**
 * Windows' own calls for what PowerShell would do, made from this JVM: starting PowerShell for each costs 0.3 s.
 * Needs --enable-native-access=ALL-UNNAMED to avoid a warning; where it fails, PowerShell does it.
 */
object Windows {
    private val linker = java.lang.foreign.Linker.nativeLinker()
    private val kernel = java.lang.foreign.SymbolLookup.libraryLookup("kernel32", java.lang.foreign.Arena.global())
    private val self = java.lang.foreign.MemorySegment.ofAddress(-1L)
    private val setAffinity = linker.downcallHandle(kernel.find("SetProcessAffinityMask").get(), java.lang.foreign.FunctionDescriptor.of(
        java.lang.foreign.ValueLayout.JAVA_INT, java.lang.foreign.ValueLayout.ADDRESS, java.lang.foreign.ValueLayout.JAVA_LONG))
    private val setPriority = linker.downcallHandle(kernel.find("SetPriorityClass").get(), java.lang.foreign.FunctionDescriptor.of(
        java.lang.foreign.ValueLayout.JAVA_INT, java.lang.foreign.ValueLayout.ADDRESS, java.lang.foreign.ValueLayout.JAVA_INT))

    fun affinity(mask: Long): Boolean = (setAffinity.invoke(self, mask) as Int) != 0

    /** [normal] or below normal. */
    fun priority(normal: Boolean): Boolean = (setPriority.invoke(self, if (normal) 0x20 else 0x4000) as Int) != 0
}

/** What a build says to Windows about its threads and priority. A class of its own, so a task's action can hold one. */
class Ceiling(val threads: Int, val waiting: Boolean, val raisedPath: String) {
    private fun viaPowerShell(mask: Long?, priority: String?): Boolean {
        val command = "\$p = Get-Process -Id ${ProcessHandle.current().pid()}; " + listOfNotNull(
            mask?.let { "\$p.ProcessorAffinity = $it" }, priority?.let { "\$p.PriorityClass = '$it'" }).joinToString("; ")
        return ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", command).inheritIO().start().waitFor() == 0
    }

    // The daemon outlives the build, so each build says again what it wants. The JVM counts what its affinity allows.
    fun pin(count: Int) {
        val raised = File(raisedPath)
        val log = org.gradle.api.logging.Logging.getLogger("cpu-ceiling")
        val affinity = count != Runtime.getRuntime().availableProcessors()
        val priority = when {
            waiting && !raised.exists() -> "Normal"
            !waiting && raised.exists() -> "BelowNormal"
            else -> null
        }
        if (!affinity && priority == null) return
        val mask = (1L shl count) - 1
        val done = try {
            (!affinity || Windows.affinity(mask)) && (priority == null || Windows.priority(priority == "Normal"))
        } catch (failed: Throwable) {
            viaPowerShell(if (affinity) mask else null, priority)
        }
        if (!done) log.warn("[cpu] could not limit this build to $count threads")
        else {
            log.info("[cpu] this build runs on $count of $threads threads${priority?.let { " at $it priority" } ?: ""}")
            if (priority == "Normal") raised.createNewFile() else if (priority != null) raised.delete()
        }
    }
}

/** The action that hands a game every thread; holds no script reference, so the configuration cache can store it. */
class GameThreads(val ceiling: Ceiling, val every: Int) : Action<Task> {
    override fun execute(task: Task) = ceiling.pin(every)
}

/** Says the ceiling again before each task: a build that reuses the configuration cache never ran the script's own call. */
class Pinned(val ceiling: Ceiling, val count: Int) : Spec<Task> {
    override fun isSatisfiedBy(task: Task): Boolean { ceiling.pin(count); return true }
}

if (gradle.parent == null && System.getProperty("os.name").startsWith("Windows") && System.getenv("CI") == null && threads in 2..63) {
    val ceiling = Ceiling(threads, waiting, raised.path)
    val count = if (asked in 1 until threads) asked else threads
    ceiling.pin(count)

    // A game, and the installed clients a smoke run opens, inherit what the daemon has as they start
    allprojects {
        tasks.configureEach {
            onlyIf("on its threads", Pinned(ceiling, count))
            if (name.startsWith("run") && this is JavaExec || name.startsWith("prodSmoke")) {
                val every = threads
                doFirst("every thread for the game", GameThreads(ceiling, every))
            }
        }
    }
}
