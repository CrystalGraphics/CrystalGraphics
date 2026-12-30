// The `neoforge` branch — NeoForge through ModDevGradle, one node per Minecraft version
// (`versions/<version>/`, whose gradle.properties pins mc.version, neoforge.version and Parchment).
// Its first node is 1.20.2: NeoForge published no 20.1.x series.
//
// A node that also pins `neoform.version` (1.20.2, 1.20.3 -- NeoForge 20.2/20.3, which ModDevGradle does
// not set up) is built from parts: NeoForm's Minecraft, NeoForge's jars compileOnly, and no dev run.
// @see cgbuildlogic.useNeoForgeApi

import cgbuildlogic.commonNode
import cgbuildlogic.devRunProperties
import cgbuildlogic.devRunSourceSet
import cgbuildlogic.renderDocRun
import cgbuildlogic.shaderToolchainRun
import cgbuildlogic.stubMode
import cgbuildlogic.useNeoForgeApi
import cgbuildlogic.useLoaderAccess
import net.neoforged.moddevgradle.dsl.NeoForgeExtension

plugins {
    id("cg-modern-loader")
    // ModDevGradle is applied below, on a real node only (cgbuildlogic.StubMode); its classes are
    // already on build-logic's classpath, which is how common nodes apply it too.
    id("com.gradleup.shadow")
}

// ADHOC: Re-declare two Maven repos that net.neoforged.moddev.repositories (settings plugin)
// should provide at project level. The cg-modern-loader convention plugin's repositories block
// runs at project configuration time and takes precedence over settings-level repos in Gradle 9,
// causing moddev's NeoForge/Mojang repos to go missing during dependency resolution.
//
// Removal condition: if ModDevGradle changes its settings plugin to use
// DependencyResolutionManagement (exclusive, settings-owned) instead of per-project repos,
// these declarations can be removed and the dependency resolution failure will confirm it.
repositories {
    maven("https://maven.neoforged.net/mojang-meta/") { name = "NeoForge Mojang Meta" }
    maven("https://libraries.minecraft.net/") {
        name = "MC Libraries"
        metadataSources { mavenPom() }
    }
}

val fromParts = findProperty("neoform.version") != null
// What NeoForge's access transformer opens at runtime, open to javac too (MenuScreens.register). @see useLoaderAccess
if (fromParts) useLoaderAccess()
if (!stubMode) {
    pluginManager.apply("net.neoforged.moddev")
    if (fromParts) useNeoForgeApi()
}

if (!stubMode) configure<NeoForgeExtension> {
    if (fromParts) neoFormVersion = property("neoform.version").toString()
    else version = property("neoforge.version").toString()

    // Parchment publishes nothing for 26.x: a node pinning none gets Mojang's names alone.
    if (findProperty("parchment.version") != null) parchment {
        minecraftVersion = property("parchment.mc").toString()
        mappingsVersion = property("parchment.version").toString()
    }

    // Per NODE, as Forge's and Fabric's: `project.file` resolves under versions/<version>/.
    if (!fromParts) runs {
        create("client") {
            client()
            gameDirectory = project.file("runs/client")
            // The command line's -Dcrystalgraphics.* and -Dcrystalgui.*, into the game's JVM
            devRunProperties().forEach { (key, value) -> systemProperty(key, value) }
            renderDocRun(this)
            shaderToolchainRun(this)
        }
    }

    if (!fromParts) mods {
        create("crystalgraphics") {
            sourceSet(sourceSets.main.get())
            // Dev-run classpath: platform, core, and the common node are compileOnly for production
            // (shadowJar bundles them via from(zipTree(...))), but ModDevGradle dev runs only see
            // what's declared in this mods{} block. Adding their source sets here puts their
            // compiled classes in the mod's virtual JAR, making them visible to ModuleClassLoader
            // and resolving ClassNotFoundException: com/crystalgraphics/platform/CgPlatformService.
            sourceSet(devRunSourceSet(project(":platform")))
            sourceSet(devRunSourceSet(project(":core")))
            sourceSet(project.commonNode.extensions.getByType<SourceSetContainer>()["main"])
            sourceSet(project(":freetype-msdfgen-harfbuzz-bindings").extensions.getByType<SourceSetContainer>()["main"])
            sourceSet(project(":loader").extensions.getByType<SourceSetContainer>()["main"])
            sourceSet(project(":desktop").extensions.getByType<SourceSetContainer>()["main"])
            sourceSet(project(":media").extensions.getByType<SourceSetContainer>()["main"])
            sourceSet(devRunSourceSet(project(":runtime:lwjgl:desktop-host")))
            // The LWJGL tiers the common node is built on (api there), bundled as Fabric's dev jar bundles them
            sourceSet(devRunSourceSet(project(":runtime:lwjgl:3")))
            sourceSet(devRunSourceSet(project(":runtime:lwjgl:vulkan")))
            sourceSet(devRunSourceSet(project(":runtime:lwjgl:sdl")))
        }
    }
}

// Merge platform, core, the common node into this loader JAR — mirrors mc1710 pattern exactly.
// The Java 8 copies of the abstract modules: a fat jar runs on this node's JVM as it stands.
val platformJar = project(":platform").tasks.named<AbstractArchiveTask>("downgradedJar").flatMap { it.archiveFile }
val coreJar     = project(":core").tasks.named<AbstractArchiveTask>("downgradedJar").flatMap { it.archiveFile }
val commonJar   = project.commonNode.tasks.named<Jar>("jar").flatMap { it.archiveFile }
val freetypeJar = project(":freetype-msdfgen-harfbuzz-bindings").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val loaderJar = project(":loader").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val desktopJar = project(":desktop").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val mediaJar = project(":media").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val desktopHostJar = project(":runtime:lwjgl:desktop-host").tasks.named<AbstractArchiveTask>("downgradedJar").flatMap { it.archiveFile }

tasks.shadowJar {
    configurations = listOf()  // no runtime classpath shadowing — only explicit inclusions below
    if (System.getProperty("idea.sync.active") == null) from(zipTree(platformJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(coreJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(commonJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(freetypeJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(loaderJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(desktopJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(mediaJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(desktopHostJar))
}

// Not on `assemble` (J7): the merged single jar is the shipping artifact, and the fat per-loader jar
// nothing installs was the most expensive thing in this build. `./gradlew shadowJar` still builds one.

// Extracts this node's NeoForge + Minecraft sources and resources into build/mc-src for local navigation.
// Sync (not Copy) removes stale files when the source jar changes between toolchain version bumps.
// A real node only: in stub mode there are no sources to extract.
/** The file and archive services an action takes, injected: a task action cannot use `project` under the configuration cache. */
abstract class McSourceOps @javax.inject.Inject constructor(val archives: ArchiveOperations, val files: FileSystemOperations)

if (!stubMode) {
    val extractMcSources = tasks.register("extractMcSources") {
        description = "Extracts this node's NeoForge + Minecraft sources and resources into build/mc-src for local navigation."
        group = "crystalgraphics"

        // dependsOn (not mustRunAfter): mustRunAfter does not cause this task to run on a clean checkout.
        dependsOn("createMinecraftArtifacts")

        // Resolved when the task runs, never while the configuration cache is stored: the jars do not exist before
        // createMinecraftArtifacts has run, and a provider holding `singleFile` fails the store on a node never built.
        val artifacts = layout.buildDirectory.dir("moddev/artifacts")
        val outDir = layout.buildDirectory.dir("mc-src")
        val ops = objects.newInstance<McSourceOps>()
        inputs.files(artifacts.map { dir -> dir.asFileTree.matching { include("*.jar") } }).withPropertyName("artifactJars")
        outputs.dir(outDir)
        doLast {
            val dir = artifacts.get()
            val sourcesJar = dir.asFileTree.matching { include("*-sources.jar") }.singleFile
            // `client-extra-<v>.jar` on 1.20.x, `<loader>-<v>-client-extra-aka-minecraft-resources.jar` on 1.21.
            // 26.x makes none: the resources ride in the merged jar, beside its classes.
            val resourcesJar = dir.asFileTree.matching { include("*client-extra*.jar") }.files.singleOrNull()
                ?: dir.asFileTree.matching { include("*-merged.jar") }.singleFile
            // Sync removes stale files when the sources change between toolchain bumps
            ops.files.sync {
                from(ops.archives.zipTree(sourcesJar)) { into("java") }
                from(ops.archives.zipTree(resourcesJar)) { into("resources"); exclude("**/*.class", "META-INF/**") }
                into(outDir)
            }
        }
    }

    // By hand only, never on `classes` or the IDE sync: any change to this script re-runs it, and it unzips
    // every Minecraft source.
}

// -- The thin jar (J1) ----------------------------------------------------------------------------
//
// NO REMAPPING STEP, and that is the difference from forge rather than an omission: NeoForge runs
// official Minecraft names, so `thinShadowJar` already IS the production artifact. It therefore
// takes the `thin` classifier directly rather than the `thin-dev` the other two carry until mapped.
tasks.named<AbstractArchiveTask>("thinShadowJar") { archiveClassifier.set("thin") }

// Registered by cg-modern-loader with what a CrystalGraphics thin jar may contain; only the jar is ours.
tasks.named<cgbuildlogic.CheckThinJar>("checkThinJar") {
    jar.set(tasks.named<AbstractArchiveTask>("thinShadowJar").flatMap { it.archiveFile })
}
tasks.named("assemble") { dependsOn("thinShadowJar") }
