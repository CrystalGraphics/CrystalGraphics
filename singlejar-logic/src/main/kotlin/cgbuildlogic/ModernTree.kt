package cgbuildlogic

import org.gradle.api.GradleException
import org.gradle.api.Project
import java.io.File

/**
 * The Stonecutter tree at `:runtime:mc:modern` — one BRANCH per loader, one NODE per Minecraft version
 * that loader targets — and the only place that knows how to find a node. Shared by every build laid
 * out this way: CrystalGraphics and everything built on it.
 *
 * A node is `:runtime:mc:modern:<branch>:<version>`, so on a node `project.name` is the VERSION and the
 * branch is the loader (or `common`). Adding a version is a `versions(...)` line in settings plus that
 * node's `versions/<version>/gradle.properties`; nothing that reads the tree through here needs an edit.
 *
 * ```kotlin
 * project.modernLoader              // "forge", on :runtime:mc:modern:forge:1.20.1
 * project.commonNode                // :runtime:mc:modern:common:1.20.1, for any 1.20.1 node
 * modernNodes(project, "fabric")    // every fabric node, oldest version first
 * modernLoaderNodes(project)        // every node that ships a thin jar
 * ```
 *
 * A build built ON another reaches the other build's node of the SAME loader and version:
 *
 * ```kotlin
 * project.sameVersionNodePath("common")                        // a composite task path
 * project.sameVersionNodeDir(graphicsBuildDir, "fabric")       // its directory, for build outputs
 * project.sameVersionNodeCoordinate("com.crystalgraphics", "common")   // what a substitution maps
 * ```
 *
 * - `commonNode` throws for a version `common` has no node for. A loader node must never borrow a
 *   common compiled against another Minecraft: it compiles, and tests nothing.
 * - Reading another project's TASKS at configuration time needs it evaluated first —
 *   `evaluationDependsOn(commonNode.path)`. Listing nodes does not: the hierarchy exists before any
 *   project is configured.
 */
const val MODERN_TREE = ":runtime:mc:modern"

/** The loaders that ship a thin jar, in merge order. `common` is a branch and not a loader. */
val MODERN_LOADERS = listOf("forge", "neoforge", "fabric")

/** The branch this node belongs to: its loader, or `common`. */
val Project.modernLoader: String
    get() = parent?.takeIf { it.parent?.path == MODERN_TREE }?.name
        ?: throw GradleException("$path is not a node of $MODERN_TREE")

/** The common node built against this node's Minecraft. */
val Project.commonNode: Project
    get() = rootProject.findProject("$MODERN_TREE:common:$name")
        ?: throw GradleException(
            "$path has no common node: add \"$name\" to the common branch in settings.gradle.kts. "
                + "A loader node may not compile against a common built for another Minecraft.")

/** Every node of one branch, oldest Minecraft first. Empty when the branch is absent (embedded builds). */
fun modernNodes(project: Project, branch: String): List<Project> =
    project.rootProject.findProject("$MODERN_TREE:$branch")?.childProjects?.values
        ?.filterNot { it.buildFile.name == IDE_SHELL }
        ?.sortedWith(compareBy(MinecraftVersionOrder) { it.name })
        .orEmpty()

/** Every node that ships a thin jar: each loader's nodes, in [MODERN_LOADERS] order. */
fun modernLoaderNodes(project: Project): List<Project> = MODERN_LOADERS.flatMap { modernNodes(project, it) }

/**
 * A node's Maven coordinates: group per BRANCH, name per version — `<modGroup>.mc.<tree>.<branch>`,
 * `com.crystalgraphics.mc.modern.forge` or `com.crystalgraphics.mc.legacy.forge`.
 *
 * Load-bearing, not tidy. Every node of a version shares a project name, so with one group for the
 * whole tree `forge:1.20.1` and `common:1.20.1` are one coordinate, Gradle resolves the loader's
 * dependency on common to the loader itself, and the build fails on `compileJava` depending on
 * `compileJava`.
 */
fun Project.useNodeCoordinates() {
    val branch = parent ?: throw GradleException("$path is not a tree node")
    val tree = branch.parent ?: throw GradleException("$path is not a tree node")
    group = "${property("modGroup")}.mc.${tree.name}.${branch.name}"
    version = property("modVersion").toString()
}

/** The path of [branch]'s node at this node's version, in any build with this layout. */
fun Project.sameVersionNodePath(branch: String): String = "$MODERN_TREE:$branch:$name"

/** That node's directory, under [buildRoot] — the root of the build that owns it. */
fun Project.sameVersionNodeDir(buildRoot: File, branch: String): File =
    File(buildRoot, "runtime/mc/modern/$branch/versions/$name")

/**
 * That node's coordinates in the build whose `modGroup` is [groupRoot], per [useNodeCoordinates] —
 * versionless, because it only ever resolves through a composite substitution.
 */
fun Project.sameVersionNodeCoordinate(groupRoot: String, branch: String): String =
    "$groupRoot.mc.modern.$branch:$name"

/**
 * Whether MinecraftForge runs [minecraft] on SRG member names. It does below 1.20.6 and runs Mojang's
 * names from 1.20.6 on (read off Forge's own universal jars), so only an older node reobfuscates.
 */
fun forgeRunsSrg(minecraft: String): Boolean = MinecraftVersionOrder.compare(minecraft, "1.20.6") < 0

/**
 * Whether Fabric runs [minecraft] on intermediary names. Minecraft ships unobfuscated from 26.1, and
 * Fabric runs Mojang's names there: no intermediary, no remap, and Loom's `net.fabricmc.fabric-loom`
 * rather than `-remap`.
 */
fun fabricRunsIntermediary(minecraft: String): Boolean = MinecraftVersionOrder.compare(minecraft, "26.1") < 0

/**
 * The task that turns [node]'s [shadowTask] into what ships: its production step where the loader
 * runs other names than the node compiles against, else the task itself.
 *
 * ```kotlin
 * thinJarTask(forge1201, "thinShadowJar")       // "reobfThinShadowJar" -- SRG
 * thinJarTask(forge1211, "thinShadowJar")       // "thinShadowJar" -- Mojang names, as compiled
 * thinJarTask(fabric1201, "langThinShadowJar")  // "remapLangThinJar" -- intermediary
 * thinJarTask(fabric261, "thinShadowJar")       // "thinShadowJar" -- Mojang names, as compiled
 * ```
 */
fun thinJarTask(node: Project, shadowTask: String): String = when (node.modernLoader) {
    "forge" -> if (forgeRunsSrg(node.name)) "reobf" + shadowTask.replaceFirstChar(Char::uppercaseChar) else shadowTask
    "fabric" -> if (fabricRunsIntermediary(node.name))
        "remap" + shadowTask.removeSuffix("ShadowJar").replaceFirstChar(Char::uppercaseChar) + "Jar" else shadowTask
    else -> shadowTask
}

/** The Loom plugin id for a Fabric-toolchain [minecraft]: the remapping one while it is obfuscated. */
fun loomPluginId(minecraft: String): String =
    if (fabricRunsIntermediary(minecraft)) "net.fabricmc.fabric-loom-remap" else "net.fabricmc.fabric-loom"

/**
 * Where a ModDevGradle node puts a library its dev run needs but must not scan as a mod:
 * `additionalRuntimeClasspath`, which ModDevGradle refuses from Minecraft 1.21.10 and replaces with
 * `runtimeOnly`.
 *
 * ```kotlin
 * dependencies.add(devRunLibraries, project(":runtime:mc:shared"))
 * ```
 */
val Project.devRunLibraries: String
    get() = if (MinecraftVersionOrder.compare(property("mc.version").toString(), "1.21.10") < 0)
        "additionalRuntimeClasspath" else "runtimeOnly"

/** `1.20.1` < `1.20.4` < `1.21`: numeric per component, a missing component counting as zero. */
object MinecraftVersionOrder : Comparator<String> {
    override fun compare(a: String, b: String): Int {
        val left = a.split('.').map { it.toIntOrNull() ?: 0 }
        val right = b.split('.').map { it.toIntOrNull() ?: 0 }
        for (i in 0 until maxOf(left.size, right.size)) {
            val c = left.getOrElse(i) { 0 }.compareTo(right.getOrElse(i) { 0 })
            if (c != 0) return c
        }
        return 0
    }
}
