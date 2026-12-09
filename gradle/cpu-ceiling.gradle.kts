// Several builds at once can take every thread and leave none for the person at the machine. Each build's process is
// pinned to the same few threads, and what it starts inherits that, so all builds together stay off the rest. A game is
// handed every thread back.
//
// Half the threads by default. -PcgCpus=<n>, or cgCpus=<n> in ~/.gradle/gradle.properties, sets how many; 0 turns it off.
// Windows only. A build that includes this one is not pinned.

// Every thread of the machine: what the process itself may use shrinks once it is pinned
val threads = System.getenv("NUMBER_OF_PROCESSORS")?.toIntOrNull() ?: 0
val asked = providers.gradleProperty("cgCpus").orNull?.toInt() ?: (threads / 2)
// The daemon outlives the build, so each build says again what it wants. The JVM counts what its affinity allows.
fun pin(count: Int) {
    if (count == Runtime.getRuntime().availableProcessors()) return
    val command = "(Get-Process -Id ${ProcessHandle.current().pid()}).ProcessorAffinity = ${(1L shl count) - 1}"
    val done = ProcessBuilder("powershell", "-NoProfile", "-NonInteractive", "-Command", command).inheritIO().start().waitFor()
    if (done != 0) logger.warn("[cpu] could not limit this build to $count threads")
    else logger.info("[cpu] this build runs on $count of $threads threads")
}

if (gradle.parent == null && System.getProperty("os.name").startsWith("Windows") && System.getenv("CI") == null && threads in 2..63) {
    pin(if (asked in 1 until threads) asked else threads)

    // A game, and the installed clients a smoke run opens, inherit what the daemon has as they start
    allprojects {
        tasks.configureEach {
            if (name.startsWith("run") && this is JavaExec || name.startsWith("prodSmoke")) doFirst("every thread for the game") { pin(threads) }
        }
    }
}
