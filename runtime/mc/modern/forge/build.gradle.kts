// The `forge` branch — MinecraftForge, one node per Minecraft version (`versions/<version>/`, whose
// gradle.properties pins the toolchain and Parchment). Three toolchains, chosen by those pins
// (cgbuildlogic.useModernMinecraft):
//
//   - below 1.17 the node pins `minecraft.unimined`: Unimined, compile only. See below.
//
//   - 1.20.1 pins `forge.version` alone: ModDevGradle's legacyForge, Forge's userdev, dev runs included.
//     legacyForge stops at 1.20.1.
//   - 1.20.2+ pins `neoform.version` too: vanilla Minecraft through NeoForm with Forge's own jars
//     compileOnly, and no dev run. @see cgbuildlogic.useForgeApi
//
// Previously used dev.architectury.loom:1.14.473, replaced because:
//   - Architectury-loom's Forge mode eagerly resolves a detachedConfiguration inside the
//     jvmArguments property getter, which is a Gradle 9 hard error.
//   - No fix exists upstream (1.14.473 is the last published build, March 2026).
//   - There is no Gradle 9 property to suppress the exclusive-lock requirement.

import cgbuildlogic.commonNode
import cgbuildlogic.devRunProperties
import cgbuildlogic.graphicsDevMixinArgs
import cgbuildlogic.devRunSourceSet
import cgbuildlogic.registerSrgReobf
import cgbuildlogic.renderDocRun
import cgbuildlogic.registerThinRename
import cgbuildlogic.stubMode
import cgbuildlogic.useForgeApi
import cgbuildlogic.useLoaderAccess
import cgbuildlogic.useModernMinecraft
import cgbuildlogic.backportedMojmap
import cgbuildlogic.shaderToolchainRun
import cgbuildlogic.usesUniminedMinecraft
import net.neoforged.moddevgradle.dsl.NeoForgeExtension
import net.neoforged.moddevgradle.legacyforge.dsl.LegacyForgeExtension
import net.neoforged.moddevgradle.legacyforge.dsl.ObfuscationExtension
import xyz.wagyourtail.unimined.api.UniminedExtension

plugins {
    id("cg-modern-loader")
    id("com.gradleup.shadow")
    // Declared here and applied only on a node below 1.17, so it loads in this branch alone.
    id("xyz.wagyourtail.unimined") version "1.4.1" apply false
}

useModernMinecraft()
val legacyForge = extensions.findByType<LegacyForgeExtension>()

// Forge below 1.17 through Unimined, which neither ModDevGradle mode reaches: Forge's userdev at
// Mojang's names to compile against. No dev run -- Forge 1.15 needs Java 8, and a dev run would load
// classes built for 17 -- so prodSmoke is this node's runtime check, as for the NeoForm nodes.
if (!stubMode && usesUniminedMinecraft) {
    apply(plugin = "xyz.wagyourtail.unimined")
    // Its objects are not storable: a build naming any task here runs without the configuration cache, not fails
    tasks.configureEach { notCompatibleWithConfigurationCache("Unimined (Forge below 1.17) cannot be stored") }
    the<UniminedExtension>().minecraft {
        version(property("mc.version").toString())
        mappings {
            searge()
            // Mojang named nothing before 1.14.4: the backported names stand in, under the same namespace.
            val backport = backportedMojmap()
            if (backport != null) mapping(backport, "mojmap") { requires("official"); provides("mojmap" to true) }
            else mojmap()
        }
        minecraftForge { loader(property("forge.version").toString()) }
        // The shipped jar is the thin shadow jar, renamed by SrgReobfJar like the NeoForm nodes'.
        defaultRemapJar = false
    }
    // Unimined attaches Minecraft to `main` alone; the language mod's source set needs it too.
    sourceSets.findByName("lang")?.let { lang ->
        the<UniminedExtension>().minecraft(lang) { combineWith(sourceSets.main.get()) }
    }
}

// What Forge's access transformer opens at runtime, open to javac too (MenuScreens.register). @see useLoaderAccess
if (findProperty("neoform.version") != null) useLoaderAccess()

if (!stubMode && legacyForge == null && !usesUniminedMinecraft) {
    useForgeApi()
    configure<NeoForgeExtension> {
        // Parchment publishes nothing for 26.x: a node pinning none gets Mojang's names alone.
        if (findProperty("parchment.version") != null) parchment {
            minecraftVersion = property("parchment.mc").toString()
            mappingsVersion = property("parchment.version").toString()
        }
    }
}

legacyForge?.apply {
    // Parchment publishes nothing for 26.x: a node pinning none gets Mojang's names alone.
    if (findProperty("parchment.version") != null) parchment {
        minecraftVersion = property("parchment.mc").toString()
        mappingsVersion = property("parchment.version").toString()
    }

    // Per NODE: `project.file` resolves under versions/<version>/, so two versions never share a world.
    runs {
        create("client") {
            client()
            gameDirectory = project.file("runs/client")
            devRunProperties().forEach { (key, value) -> systemProperty(key, value) }
            renderDocRun(this)
            shaderToolchainRun(this)
        }
        create("server") {
            server()
            gameDirectory = project.file("runs/server")
        }
        configureEach { programArguments.addAll(graphicsDevMixinArgs(rootDir)) }
    }

    mods {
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
            // The @Mod itself: one class for every Forge, compiled apart from any node.
            sourceSet(project(":runtime:mc:forge-bootstrap").extensions.getByType<SourceSetContainer>()["main"])
        }
    }
}

// Merge platform, core, the common node — same pattern as mc1710 and the neoforge branch.
// The Java 8 copies of the abstract modules: a fat jar runs on this node's JVM as it stands.
val platformJar = project(":platform").tasks.named<AbstractArchiveTask>("downgradedJar").flatMap { it.archiveFile }
val coreJar     = project(":core").tasks.named<AbstractArchiveTask>("downgradedJar").flatMap { it.archiveFile }
val commonJar   = project.commonNode.tasks.named<Jar>("jar").flatMap { it.archiveFile }
val freetypeJar = project(":freetype-msdfgen-harfbuzz-bindings").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val loaderJar = project(":loader").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val desktopJar = project(":desktop").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val mediaJar = project(":media").tasks.named<Jar>("jar").flatMap { it.archiveFile }
val desktopHostJar = project(":runtime:lwjgl:desktop-host").tasks.named<AbstractArchiveTask>("downgradedJar").flatMap { it.archiveFile }

tasks.named<com.github.jengelman.gradle.plugins.shadow.tasks.ShadowJar>("shadowJar") {
    configurations = listOf()
    if (System.getProperty("idea.sync.active") == null) from(zipTree(platformJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(coreJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(commonJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(freetypeJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(loaderJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(desktopJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(mediaJar))
    if (System.getProperty("idea.sync.active") == null) from(zipTree(desktopHostJar))
}
// Not on `assemble` (J7): the merged single jar is the shipping artifact. `./gradlew shadowJar` still
// builds the fat one on request.

// Extracts this node's Minecraft + Forge sources and resources into build/mc-src for local navigation.
// Sync (not Copy) removes stale files when the source jar changes between toolchain version bumps.
// A real node only: in stub mode there are no sources to extract.
/** The file and archive services an action takes, injected: a task action cannot use `project` under the configuration cache. */
abstract class McSourceOps @javax.inject.Inject constructor(val archives: ArchiveOperations, val files: FileSystemOperations)

if (!stubMode) {
    val extractMcSources = tasks.register("extractMcSources") {
        description = "Extracts this node's Minecraft + Forge sources and resources into build/mc-src for local navigation."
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

// The SHIPPED jar is reobfuscated where Forge runs SRG, and it is the SHADOW jar that ships.
//
// Forge 1.17–1.20.4 runs SRG member names; a mod is compiled against official ones. ModDevGradle
// reobfuscates `jar` by default, which here is the loader stub -- so `assemble` produced a 5 KB jar
// that was correctly mapped and had no engine in it, beside a 6.7 MB one that had everything and
// called `Minecraft.getInstance()` under a name production does not have. A dev run cannot show it:
// dev is deobfuscated, so official names are the right ones there. From 1.20.6 Forge runs official
// names too, and the jar ships as compiled. @see cgbuildlogic.forgeRunsSrg
//
// Through registerThinRename, which runs the committed stub.tsrg instead on a node in stub mode.
val main = sourceSets.main.get()
if (legacyForge != null) {
    // Not on `assemble` (J7): reobfuscating a fat jar nothing installs was pure cost.
    the<ObfuscationExtension>().reobfuscate(tasks.named<AbstractArchiveTask>("shadowJar"), main) {
        archiveClassifier.set("srg")
    }
}
// The merge's input from this node: its own classes plus its relocated common node, at SRG names.
val thinJar = registerThinRename("thinShadowJar", "thin") {
    if (legacyForge == null) registerSrgReobf("thinShadowJar", "thin", main.compileClasspath)
    else the<ObfuscationExtension>().reobfuscate(tasks.named<AbstractArchiveTask>("thinShadowJar"), main) {
        archiveClassifier.set("thin")
    }
}

// Registered by cg-modern-loader with what a CrystalGraphics thin jar may contain; only the jar is ours.
tasks.named<cgbuildlogic.CheckThinJar>("checkThinJar") {
    jar.set(thinJar.flatMap { it.archiveFile })
}
tasks.named("assemble") { dependsOn(thinJar) }
