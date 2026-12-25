package cgbuildlogic

import dev.kikugie.stonecutter.settings.StonecutterSettingsExtension
import org.gradle.api.Action
import org.gradle.api.GradleException
import org.gradle.api.Plugin
import org.gradle.api.Project
import org.gradle.api.initialization.Settings
import org.gradle.api.invocation.Gradle
import org.gradle.plugins.ide.idea.model.IdeaModel
import java.io.File
import javax.inject.Inject

/** Stonecutter's committed active modern version, which a build of one node keeps beside it. */
private const val ACTIVE_MODERN = "1.20.1"

/** The build file of a node an IntelliJ sync only lists. @see SingleJarSettings */
internal const val IDE_SHELL = "ide-shell.gradle"

/** Where a consumer names the ONE target it includes this build for: `loader:minecraft`, e.g. `forge:1.20.1`. */
const val CHECKOUT_TARGET = "singlejar.checkout.target"

/** `com.crystalgraphics.singlejar`: a build's Minecraft nodes, from the versions it declares. @see SingleJarSettings */
class SingleJarSettingsPlugin : Plugin<Settings> {
    override fun apply(settings: Settings) {
        settings.extensions.create("singlejar", SingleJarSettings::class.java, settings)
        // A build that does not hold singlejar-logic still compiles its nodes against these stubs.
        stubDatabaseBeside()?.let { settings.gradle.extensions.extraProperties.set(STUB_DATABASE, it) }
        sweepExpandedArchives(settings.gradle)
    }
}

/**
 * The `singlejar` block of a settings script: the Minecraft versions a build targets, which become its
 * nodes -- the Stonecutter trees, the 1.7.10 host, and every node's pins from the [Catalog].
 *
 * ```kotlin
 * // settings.gradle.kts
 * pluginManagement { includeBuild("CrystalGraphics/singlejar-logic") }
 * plugins {
 *     id("dev.kikugie.stonecutter") version "0.9.8"
 *     id("com.crystalgraphics.singlejar")
 * }
 * singlejar {
 *     targets {
 *         forge("1.7.10".."1.21.11")      // 1.7.10's host, the legacy tree and the modern forge branch
 *         neoforge("1.20.2".."1.21.11")
 *         fabric("1.20.1", "1.21.11")     // single versions: the node claiming each
 *     }
 * }
 * ```
 *
 * The same block in a Groovy script takes a range as `forge(between('1.16.5', '1.21.11'))`.
 *
 * - A range selects every node whose claimed range touches it; a single version selects the node claiming
 *   it, and fails naming what is claimed when none does.
 * - The modern tree's `common` branch is derived: one common node per selected loader node's version.
 * - Nodes live at `runtime/mc/<tree>/<branch>/versions/<version>/`, created when missing; a
 *   `gradle.properties` there adds per-project keys; one repeating a pin wins over the catalog.
 * - When another build includes this one, only what it can configure is selected: the node claiming the
 *   target it names in [CHECKOUT_TARGET], else the modern forge node claiming 1.20.1.
 * - So is it when [enginesOnly]: a harness run, or `-PcgNodes=none`, needs no Minecraft node, and loading the others
 *   costs a third of its time. `./gradlew :gl-debug-harness:runHarness` is the one task named that way.
 * - So is it for [onlyNode]: every task named belongs to one modern node (`:runtime:mc:modern:forge:1.20.1:runClient`),
 *   a run is of one version, and loading the other hundred projects and the 1.7.10 host costs most of its set-up.
 * - An IntelliJ sync selects only what the IDE edits: the hosts whose sources it compiles as written, 1.7.10 and
 *   each tree's active version. IntelliJ reads every source set and dependency it is shown, minutes of it for
 *   versions nobody opens. Every other node is LISTED: a project with its task names and nothing else, so
 *   "Execute Gradle Task" still finds `:runtime:mc:modern:forge:1.19.2:runClient`, and running it loads that node.
 *   `cgAllNodes=true` in `~/.gradle/gradle.properties` syncs them all.
 * - Declared once, before anything reads the nodes -- [modernNodes] is empty until then.
 * - Nodes compile against the stub database shipped beside this build logic (@see stubMode), so a build
 *   holding no copy of singlejar-logic still needs no Minecraft toolchain to build its jar.
 */
abstract class SingleJarSettings @Inject constructor(private val settings: Settings) {

    /** The modern tree by branch, `common` first: what this build has. Empty before [targets]. */
    var modernNodes: Map<String, List<String>> = emptyMap()
        private set

    /**
     * Whether what was asked for needs no Minecraft node: only the harness's `runHarness`, or `-PcgNodes=none`.
     * Any other task, or one the build cannot tell, gets every node.
     */
    val enginesOnly: Boolean by lazy {
        val start = generateSequence(settings.gradle, Gradle::getParent).last().startParameter
        val named = start.taskRequests.mapNotNull { it.args.firstOrNull() }
        start.projectProperties["cgNodes"] == "none" ||
            named.isNotEmpty() && named.all { it == "runHarness" || it.removePrefix(":") == "gl-debug-harness:runHarness" }
    }

    /**
     * The one modern node, as `loader:version`, that every task named belongs to; null when any names something else
     * or a node of another version, and always with -PcgAllNodes. Such a build needs that node, its common node and the engines, and nothing more.
     */
    val onlyNode: String? by lazy {
        if (enginesOnly) return@lazy null
        val start = generateSequence(settings.gradle, Gradle::getParent).last().startParameter
        if (start.projectProperties["cgAllNodes"] != null) return@lazy null
        val named = start.taskRequests.mapNotNull { it.args.firstOrNull() }
        if (named.isEmpty()) return@lazy null
        val node = Regex("^:?runtime:mc:modern:(forge|neoforge|fabric):([^:]+):")
        named.map { task -> node.find(task)?.destructured?.let { (loader, version) -> "$loader:$version" } }
            .distinct().singleOrNull()
    }

    /** Resolves [action]'s versions against the catalog and creates the nodes. */
    fun targets(action: Action<Targets>) {
        if (declared) throw GradleException("singlejar: targets { } may be declared once")
        declared = true
        configure(select(Targets().also(action::execute).resolve()))
    }

    private var declared = false

    private fun select(declared: List<CatalogNode>): List<CatalogNode> {
        if (invokedHere() && !enginesOnly) {
            if (System.getProperty("idea.sync.active") == "true" && !settings.providers.gradleProperty("cgAllNodes").isPresent) {
                val (edited, others) = declared.partition(::edited)
                listed = others
                return edited
            }
            val only = onlyNode ?: return declared
            val node = declared.firstOrNull { it.tree == Catalog.MODERN && it.branch == only.substringBefore(':') &&
                it.claims?.contains(only.substringAfter(':')) == true }
            // Stonecutter's active version, 1.20.1, stays registered: the tree compiles it from its sources
            val active = declared.firstOrNull { it.tree == Catalog.MODERN && it.branch == "forge" && it.claims?.contains(ACTIVE_MODERN) == true }
            return if (node != null) listOfNotNull(node, active).distinct() else declared
        }
        val target = System.getProperty(CHECKOUT_TARGET)
        if (target != null) {
            val loader = target.substringBefore(':')
            val minecraft = target.substringAfter(':')
            val node = declared.firstOrNull { it.branch == loader && it.claims?.contains(minecraft) == true }
                ?: throw GradleException("singlejar: ${settings.rootProject.name} declares no $loader node claiming " +
                    "Minecraft $minecraft, which the build including it targets")
            settings.gradle.extensions.extraProperties.set(CONSUMER_CHECKOUT, true)
            return listOf(node)
        }
        return declared.filter { it.tree == Catalog.MODERN && it.branch == "forge" && it.claims?.contains(ACTIVE_MODERN) == true }
    }

    /** The loader nodes an IDE sync lists without loading. */
    private var listed: List<CatalogNode> = emptyList()

    /** Whether the IDE compiles [node]'s sources as written: the 1.7.10 host, and its tree's active version. */
    private fun edited(node: CatalogNode): Boolean =
        node.tree == Catalog.HOST_1710 || node.claims?.contains(active(node.tree)) == true

    /** [tree]'s active version, as its `stonecutter.gradle.kts` says: Stonecutter's switch rewrites that line. */
    private fun active(tree: String): String {
        val script = File(settings.settingsDir, "runtime/mc/$tree/stonecutter.gradle.kts")
        return script.takeIf { it.isFile }?.let { Regex("stonecutter active \"([^\"]+)\"").find(it.readText())?.groupValues?.get(1) }
            ?: ACTIVE_MODERN
    }

    /**
     * Whether this build is the one being worked on: invoked from inside it, or from inside a build that
     * contains it -- CrystalGUI, for CrystalGraphics. Nesting depth cannot tell: Gradle flattens a
     * composite, so every included build reports the root as its parent.
     */
    private fun invokedHere(): Boolean {
        if (settings.gradle.parent == null) return true
        val invoked = generateSequence(settings.gradle, Gradle::getParent).last().startParameter.currentDir.canonicalFile
        val ours = settings.settingsDir.canonicalFile
        val parent = ours.parentFile
        fun under(dir: File) = invoked.toPath().startsWith(dir.toPath())
        return under(ours) || parent != null && File(parent, "settings.gradle.kts").isFile && under(parent)
    }

    private fun configure(selected: List<CatalogNode>) {
        val loaders = MODERN_LOADERS.associateWith { branch ->
            selected.filter { it.tree == Catalog.MODERN && it.branch == branch }.map { it.version }
        }.filterValues { it.isNotEmpty() }
        val common = loaders.values.flatten().distinct().sortedWith(MinecraftVersionOrder).onEach { version ->
            if (Catalog.nodes.none { it.tree == Catalog.MODERN && it.branch == "common" && it.version == version })
                throw GradleException("singlejar: the catalog has no common node for $version")
        }
        modernNodes = if (common.isEmpty()) emptyMap() else linkedMapOf("common" to common) + loaders
        val legacy = selected.filter { it.tree == Catalog.LEGACY }.map { it.version }

        val nodes = modernNodes.flatMap { (branch, versions) -> versions.map { Triple(Catalog.MODERN, branch, it) } } +
            legacy.map { Triple(Catalog.LEGACY, "forge", it) }
        nodes.forEach { (tree, branch, version) ->
            File(settings.settingsDir, "runtime/mc/$tree/$branch/versions/$version").mkdirs()
        }

        val stonecutter = settings.extensions.getByType(StonecutterSettingsExtension::class.java)
        if (modernNodes.isNotEmpty()) stonecutter.create("runtime:mc:modern") {
            // Every branch declares its versions and the tree none: a tree-level version is inherited by a
            // branch naming none, and is also a node of the tree itself, with no script, building nothing.
            modernNodes.forEach { (branch, versions) -> branch(branch) { versions(versions) } }
        }
        if (legacy.isNotEmpty()) stonecutter.create("runtime:mc:legacy") {
            branch("forge") { versions(legacy) }
        }
        if (selected.any { it.tree == Catalog.HOST_1710 }) settings.include(HOST_1710.removePrefix(":"))
        list(listed)

        val pins = nodes.associate { (tree, branch, version) ->
            ":runtime:mc:$tree:$branch:$version" to Catalog.nodes.single {
                it.tree == tree && it.branch == branch && it.version == version
            }.pins
        }
        val sync = System.getProperty("idea.sync.active") == "true"
        settings.gradle.projectsLoaded {
            rootProject.allprojects {
                pins[path]?.forEach { (key, value) ->
                    if (!hasProperty(key)) extensions.extraProperties.set(key, value)
                }
                if (sync) excludeNodeOutputs()
                // After the node's loader plugin: applied before it, ModDevGradle asked a Java 21 toolchain of 26.2
                if (path in pins) afterEvaluate { excludeRuns() }
            }
        }
    }

    /** A project for each of [nodes] holding its task names alone. */
    private fun list(nodes: List<CatalogNode>) {
        if (nodes.isEmpty()) return
        val shells = File(settings.settingsDir, ".gradle/ide-shells").apply { mkdirs() }
        val node = File(shells, IDE_SHELL).apply { writeText(SHELL) }
        val branch = File(shells, "ide-shell-branch.gradle").apply { writeText("") }
        val loaded = modernNodes.keys
        nodes.forEach { listing ->
            val tree = "runtime:mc:${listing.tree}"
            val dir = File(settings.settingsDir, "runtime/mc/${listing.tree}/${listing.branch}/versions/${listing.version}").apply { mkdirs() }
            settings.include("$tree:${listing.branch}:${listing.version}")
            settings.project(":$tree:${listing.branch}:${listing.version}").apply {
                projectDir = dir
                buildFileName = node.relativeTo(dir).invariantSeparatorsPath
            }
            // A branch with no loaded node is this include's own project, and its folder's script is a NODE's
            if (listing.tree == Catalog.MODERN && listing.branch !in loaded) settings.project(":$tree:${listing.branch}").apply {
                buildFileName = branch.relativeTo(projectDir).invariantSeparatorsPath
            }
        }
    }
}

private val SHELL = """
    // Written by SingleJarSettings for an IDE sync: this node's task names, so they can be found and run.
    apply plugin: 'idea'
    idea.module.excludeDirs += ['build', '.gradle', 'runs', 'run'].collect { file(it) }
    ['runClient', 'runServer', 'serverSmoke', 'compileJava', 'jar', 'extractMcSources'].each { name ->
        tasks.register(name) {
            group = 'minecraft versions'
            description = 'Runs this version, which loads then.'
        }
    }
""".trimIndent()

/**
 * The versions a build targets, by loader. Each call adds; the nodes are the union.
 *
 * @see SingleJarSettings
 */
class Targets {
    private val requests = mutableListOf<Pair<String, Any>>()

    /** The Forge node claiming each version: 1.7.10's host, a legacy plateau, or a modern node. */
    fun forge(vararg versions: String) { versions.forEach { requests += "forge" to it } }

    /** Every Forge node whose claimed range touches [range]. */
    fun forge(range: ClosedRange<String>) { requests += "forge" to range }

    fun neoforge(vararg versions: String) { versions.forEach { requests += "neoforge" to it } }
    fun neoforge(range: ClosedRange<String>) { requests += "neoforge" to range }
    fun fabric(vararg versions: String) { versions.forEach { requests += "fabric" to it } }
    fun fabric(range: ClosedRange<String>) { requests += "fabric" to range }

    /** A range, for a script without Kotlin's `..`: `forge(between('1.16.5', '1.21.11'))`. */
    fun between(from: String, to: String): ClosedRange<String> = from..to

    internal fun resolve(): List<CatalogNode> = requests.flatMap { (loader, request) ->
        val candidates = Catalog.nodes.filter { it.branch == loader && it.claims != null }
        when (request) {
            is String -> listOf(candidates.firstOrNull { it.claims!!.contains(request) }
                ?: throw GradleException("singlejar: no $loader node claims Minecraft $request. Claimed: " +
                    candidates.joinToString { "${it.claims}" }))
            else -> {
                @Suppress("UNCHECKED_CAST")
                val range = request as ClosedRange<String>
                val wanted = McRange.parse("[${range.start},${range.endInclusive}]")
                candidates.filter { it.claims!!.overlaps(wanted) }.ifEmpty {
                    throw GradleException("singlejar: no $loader node claims anything in $wanted")
                }
            }
        }
    }.distinct()
}

/**
 * Nodes the build does not include are plain folders to IntelliJ, inside whichever project's module is nearest, and
 * their `build`, `.gradle` and dev clients' folders would be indexed with its sources. That project excludes them: every
 * `versions/<node>/` below it, to a depth that reaches a tree's branches (`runtime/mc/modern/<branch>/versions`). The
 * outermost project claims a folder. A node the build includes is a module of its own, which `excludeRuns` covers.
 *
 * Only in an IDE sync: it lists every folder of every project, and the configuration cache would then be thrown away by
 * each picture or trace a harness run writes.
 */
private fun Project.excludeNodeOutputs() {
    val claimed = rootProject.extensions.extraProperties.let {
        if (!it.has(EXCLUDED_NODES)) it.set(EXCLUDED_NODES, mutableSetOf<File>())
        @Suppress("UNCHECKED_CAST") (it.get(EXCLUDED_NODES) as MutableSet<File>)
    }
    val outputs = projectDir.walkTopDown().maxDepth(4)
        .onEnter { it.name != "build" && it.name != ".gradle" && it.name != ".git" }
        .filter { it.isDirectory && it.name == "versions" && it.parentFile.name != "build" }
        .flatMap { it.listFiles(File::isDirectory).orEmpty().asSequence() }
        .flatMap { node -> (listOf("build", ".gradle") + RUN_DIRS).asSequence().map { File(node, it) } }
        .filter { claimed.add(it) }
        .toList()
    if (outputs.isEmpty()) return
    pluginManager.apply("idea")
    extensions.configure(IdeaModel::class.java) { module.excludeDirs.addAll(outputs) }
}

/** An included node's dev clients' game folders, excluded from its module: worlds, logs and engine caches. */
private fun Project.excludeRuns() {
    pluginManager.apply("idea")
    extensions.configure(IdeaModel::class.java) { module.excludeDirs.addAll(RUN_DIRS.map { file(it) }) }
}

/** Where a node's dev clients run: `runs/<side>` on the modern trees, `run` on legacy Forge's. */
private val RUN_DIRS = listOf("runs", "run")

private const val EXCLUDED_NODES = "singlejar.excludedNodeOutputs"
