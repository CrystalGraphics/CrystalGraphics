package cgbuildlogic

import org.gradle.process.JavaExecSpec

/**
 * The JVM for a tool a task starts, runs for seconds and discards: a renamer, a remapper.
 *
 * ```kotlin
 * exec.javaexec {
 *     shortToolJvm()
 *     classpath(remapper); mainClass.set("net.fabricmc.tinyremapper.Main")
 * }
 * ```
 *
 * - Without it each one starts at a 64th of the machine's RAM, and a build running several fails to
 *   start one when commit runs short: "The paging file is too small".
 * - Not for anything long-running or large: 1 GB is the ceiling.
 */
fun JavaExecSpec.shortToolJvm() {
    maxHeapSize = "1g"
    // Serial GC and C1 alone: a run this short never repays G1's threads or C2
    jvmArgs("-Xms64m", "-XX:+UseSerialGC", "-XX:TieredStopAtLevel=1")
}
