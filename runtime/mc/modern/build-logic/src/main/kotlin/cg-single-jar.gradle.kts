import cgbuildlogic.Licence
import cgbuildlogic.ModDescriptor
import cgbuildlogic.ShippedJar
import cgbuildlogic.SingleJarSpec
import cgbuildlogic.has1710
import cgbuildlogic.legacyNodes
import cgbuildlogic.modernLoaderNodes
import cgbuildlogic.modernNodes
import cgbuildlogic.publishShippedJar
import cgbuildlogic.registerSingleJarPipeline
import cgbuildlogic.shippedEntryPaths
import cgbuildlogic.thinJarTask

// ── One jar for every loader (J4) ────────────────────────────────────────────────────────────────
//
// Four thin jars, each this loader's own classes at its own production names, plus the renderer and
// its libraries ONCE. Every loader reads its own descriptor, constructs its own entry class, and
// never defines a class from another variant -- so those classes' references to a Minecraft it is not
// running are never resolved.
//
// The PIPELINE is shared with every project on this build and lives in ../../singlejar-logic; what is
// here is the part that is CrystalGraphics' own.

plugins {
    // `java` rather than `base`: jvmdg's DowngradeJar reads `sourceSets` when it is created.
    java
    id("com.gradleup.shadow")
    id("xyz.wagyourtail.jvmdowngrader")
}

tasks.named<Jar>("jar") { enabled = false }

group = providers.gradleProperty("modGroup").orElse("com.crystalgraphics").get()
version = providers.gradleProperty("modVersion").orElse("1.0.0").get()

jvmdg.defaultShadeTask { enabled = false }
jvmdg.defaultTask { enabled = false }
jvmdg.multiReleaseVersions.set(emptySet<JavaVersion>())
jvmdg.multiReleaseOriginal.set(false)

repositories {
    mavenCentral()
}

// Captured at SCRIPT scope: inside a task-configuration block `property(...)` resolves against the
// TASK, not the project.
val singleJarModId = providers.gradleProperty("modId").orElse("crystalgraphics").get()

// ── The 1.20.x thin jars, one per NODE, read off the tree ────────────────────────────────────────
//
// Every node of :runtime:mc:modern ships a thin jar, so nothing here names one: a version added in
// settings.gradle.kts is merged, counted and checked with no edit to this file. Each node's production
// step is `thinJarTask`'s answer, which is per node rather than per loader: Forge changed names at 1.20.6.

/** Declared once by cg-descriptors, which the root applies first. */
@Suppress("UNCHECKED_CAST")
val modDescriptors = extra["cgModDescriptors"] as Map<String, ModDescriptor>

/** The manifest's mixin configs. @see cgbuildlogic.ModDescriptor.manifestMixinConfigs */
val mixinConfigs = modDescriptors.getValue("main").manifestMixinConfigs()

/** One relocated copy of each common class per loader node: each thin jar carries its own common. */
val modernCopies = modernLoaderNodes(project).size

registerSingleJarPipeline(SingleJarSpec(
    modId = singleJarModId,
    fileName = "$singleJarModId-${project.version}.jar",
    shadePath = "com/crystalgraphics/shadow",

    // A version's host classes sit under a package of its own; those every version compiles alike are kept once
    dedupeNodePrefix = "com/crystalgraphics/mc/modern",

    // 1.7.10's production step is its own; every tree node's is read off its tree.
    thinJars = listOfNotNull((":runtime:mc:1710" to "reobfThinJar").takeIf { has1710(project) }) +
        legacyNodes(project).map { it.path to "reobfThinShadowJar" } +
        modernLoaderNodes(project).map { it.path to thinJarTask(it, "thinShadowJar") },
    // Tier 1 (§12) joins the library list rather than any loader's thin jar: one compiled copy of
    // each LWJGL family, added once for every variant, never remapped -- which is the whole reason
    // the tier exists. A loader bundling its own would put four copies in the merge to reject.
    libraryProjects = listOf(":core", ":platform", ":freetype-msdfgen-harfbuzz-bindings",
                             ":loader", ":desktop", ":media", ":runtime:lwjgl:desktop-host",
                             ":runtime:mc:shared", ":runtime:mc:forge-bootstrap", ":runtime:lwjgl:2", ":runtime:lwjgl:3",
                             ":runtime:lwjgl:vulkan", ":runtime:lwjgl:sdl"),
    serviceOwners = listOf(":core", ":platform", ":runtime:lwjgl:desktop-host"),

    // JOML IS NOT RELOCATED AND IS NOT IN THIS JAR. Both halves of that are D2, decided the hard way.
    //
    // CrystalGraphics' public API takes JOML types -- PoseStack, CgHostView, CgPassConstants,
    // CgViewFrustum, CgShaderBindings, CgShaderProgram, CgVertexConsumer -- so a relocation rewrites
    // OUR OWN API, and a consumer holding the org.joml.Matrix4f Minecraft just handed them cannot
    // pass it to us. Vendoring under our own package respells that breakage rather than fixing it.
    //
    // And carrying `org/joml` unrelocated is not an option either. MEASURED 2026-09-10 (E-J9-JOML):
    // Forge 1.20.1 dies in module resolution before any log line is written --
    //     java.lang.module.ResolutionException:
    //         Modules org.joml and crystalgraphics export package org.joml to module minecraft
    // -- because MC 1.19.3+ has a real named org.joml module. ModLauncher reads the package list off
    // the archive, so F1's "a class is inert until defined" does not reach it.
    //
    // So the jar ships NONE, and each target gets JOML from where it already lives: the game supplies
    // it on 1.19.3+, and 1.7.10 -- which has no JOML and no module system -- takes the companion
    // `jomlJar` below. The forbidden prefix keeps a transitive from putting it back.
    relocations = listOf(
        "de.javagl" to "com.crystalgraphics.shadow.de.javagl",
        "com.fasterxml.jackson" to "com.crystalgraphics.shadow.com.fasterxml.jackson",
        // CgFiles.YAML; another mod may carry its own SnakeYAML
        "org.yaml.snakeyaml" to "com.crystalgraphics.shadow.org.yaml.snakeyaml",
    ),

    manifest = mapOf(
        "FMLCorePluginContainsFMLMod" to true,
        "ForceLoadAsMod" to true,
        "TweakClass" to "org.spongepowered.asm.launch.MixinTweaker",
        // 1.7.10's config and every Forge node's: both loaders find mixin configs here.
        "MixinConfigs" to mixinConfigs,
        "Implementation-Version" to project.version.toString(),
        "Automatic-Module-Name" to singleJarModId,
    ),
    // Any Fabric node's manifest will do; none in a build that has no Fabric node, which builds no jar.
    fabricThinJar = modernNodes(project, "fabric").firstOrNull()?.let { it.path to "remapThinJar" },

    extraContent = {
        // Kotlin rides in on a JOML transitive and is never used.
        exclude("module-info.class", "kotlin/**", "org/jetbrains/kotlin/**", "*.xcf")

        // JACKSON'S OWN SERVICE FILES, WHICH RELOCATION DOES NOT REWRITE -- the entry is named for the
        // service and its body names the provider, both left at the original coordinates. An automatic
        // module takes `provides` from META-INF/services, so the module ends up claiming
        // `com.fasterxml.jackson.databind`, and against the Jackson module MC 1.21.x ships that is a
        // split package: measured on 1.21.4, Forge dies in module resolution --
        //     Modules com.fasterxml.jackson.databind and crystalgraphics
        //         export package com.fasterxml.jackson.databind to module mixin.synthetic
        // They are dead entries either way, naming classes this jar no longer has under those names.
        // `forbiddenPrefixes` cannot catch it: that check reads entry PATHS, and nothing reads inside
        // a service file.
        exclude("META-INF/services/com.fasterxml.jackson.*", "META-INF/maven/**")
        // SnakeYAML's Java 9 module-info, which would name an org.yaml module this jar does not have
        exclude("META-INF/versions/**")
        // The animation demo's characters: dev runs and the harness read them from the source tree
        exclude("assets/gokukit/**")
        // The text library's natives, which the client downloads once (CgFontNatives): 8 MB of a jar that needs one of five
        exclude("natives/*/*freetype*")

        // The notice for what THIS jar carries, in the jar: MIT, BSD, Apache 2.0 and the FTL each
        // require it to reach whoever receives the binary.
        from(project.rootProject.file("notices/crystalgraphics.md")) {
            into("META-INF")
            rename { "NOTICE.md" }
        }
        // The licence itself: LGPL-3.0 is a set of additions to the GPL-3.0, and both require every
        // recipient of the object code to get a copy.
        from(project.rootProject.files("COPYING.LESSER", "COPYING")) {
            into("META-INF")
        }
    },

    configureCheck = {
        forbiddenPrefixes.set(
            listOf("META-INF/versions/", "org/joml/", "de/javagl/", "com/fasterxml/", "org/yaml/", "com/mojang/brigadier/",
                   // The text library's, by platform; the desktop library's natives ship in the jar
                   "natives/windows-x64/freetype", "natives/linux-x64/libfreetype", "natives/linux-aarch64/libfreetype",
                   "natives/macos-x64/libfreetype", "natives/macos-aarch64/libfreetype"))
        // The `:core` MODULE's packages, which are not called `core`: api is the public surface, gpu and
        // material the implementation, text the font stack.
        expectSingle.set(listOf("com/crystalgraphics/api/", "com/crystalgraphics/gpu/", "com/crystalgraphics/material/",
                                "com/crystalgraphics/text/"))
        relocatedClasses.set(mapOf("com/crystalgraphics/mc/modern/platform/LifecycleModern.class" to modernCopies))
        requiredEntries.set(listOf(
            "META-INF/mods.toml", "META-INF/neoforge.mods.toml", "fabric.mod.json", "mcmod.info", "pack.mcmeta",
            "META-INF/NOTICE.md", "META-INF/COPYING", "META-INF/COPYING.LESSER",
            "com/crystalgraphics/mc/shared/LoaderProbe.class",
            "com/crystalgraphics/mc/v1710/mixins/early/CrystalGraphicsMixins.class",
            // J11.0. The table decides which variant runs, and the three bootstrappers are what the
            // loaders actually construct -- the entry classes carry no annotation any more, so a jar
            // missing one of these loads nothing at all on that loader and says nothing about why.
            "META-INF/crystalgraphics/variants.json",
            "com/crystalgraphics/desktophost/DesktopLibraryHost.class",
            "META-INF/services/com.crystalgraphics.platform.CgDesktopLibrary",
            "natives/windows-x64/crystal_desktop.dll",
            "com/crystalgraphics/mc/modern/fabric/FabricBootstrap.class",
            "com/crystalgraphics/mc/forge/ForgeBootstrap.class",
            "com/crystalgraphics/mc/modern/neoforge/NeoForgeBootstrap.class",
            // The device a 26.2+ client hosts under Minecraft's Vulkan backend. Missing, that client stands
            // the engine down, and nothing older notices.
            "com/crystalgraphics/vulkan/CgVulkanDevice.class",
        // EVERY ENTRY POINT THE TABLE NAMES, at its shipped name: one per node, relocated into that
        // node's package (cgbuildlogic.ModernVariants). A table naming a class absent from the jar is a
        // crash at mod construction on that version alone.
        ) + modDescriptors.getValue("main").shippedEntryPaths()
          + modDescriptors.getValue("main").variants.flatMap { it.mixinConfigs }.distinct())
        requiredManifest.set(mapOf(
            "FMLCorePluginContainsFMLMod" to "true",
            "ForceLoadAsMod" to "true",
            "TweakClass" to "org.spongepowered.asm.launch.MixinTweaker",
            "MixinConfigs" to mixinConfigs,
            "Fabric-Loom-Mixin-Remap-Type" to "",
        ))
    },
    publication = ShippedJar("com.crystalgraphics", "crystalgraphics", "CrystalGraphics",
        "The CrystalGraphics mod: one jar for every loader and Minecraft version."),
))

// The companion's contents, and deliberately NOT `singleJarLibs`: nothing here reaches the merged jar.
val jomlCompanion: Configuration by configurations.creating

dependencies {
    jomlCompanion("org.joml:joml-jdk8:1.10.1") { exclude(group = "org.jetbrains.kotlin") }
    "singleJarLibs"("de.javagl:obj:0.4.0")
    "singleJarLibs"("de.javagl:jgltf-model:2.0.4")
    "singleJarLibs"("org.yaml:snakeyaml:2.7")
}

// ── The JOML companion, for LWJGL2 targets only (D2) ────────────────────────────────────────────
//
// A plain library jar: `org/joml/**` at its real names and nothing else. FML 1.7.10 puts every jar in
// `mods/` on the LaunchWrapper classpath whether or not it declares a mod, which is what makes this
// work with no descriptor and no entry point.
//
// INSTALL IT BELOW 1.19.3 ONLY. On 1.19.3+ the game already has JOML as a named module, and a second
// one in `mods/` reproduces exactly the ResolutionException the note above records -- so this is the
// one artefact here that is NOT "install everywhere". `deploySingleJars` knows that.
// ── The companion's own descriptor, so MODERN Forge loads it too ────────────────────────────────
//
// FML 1.7.10 puts every jar in `mods/` on the LaunchWrapper classpath whether or not it declares a
// mod. ModLauncher does not. MEASURED on MC 1.19.2: the companion sat in `mods/` with
// `org/joml/Matrix4fc.class` inside it and CrystalGUI still died with
// `NoClassDefFoundError: org/joml/Matrix4fc` -- a jar reaches the transforming classloader by being
// a MOD, and `mods.toml` is what makes it one.
//
// `javafml`, with an EMPTY @Mod class: javafml resolves every declared modId to an @Mod class, and a
// jar with none is "has mods that were not found" -- measured on 1.19.2. `lowcodefml`, the loader for a
// mod with no code, would need no class but arrived only in Forge 40.1.41, and 1.17.1-1.18.1 need JOML
// too. The class is compiled against a stand-in for Forge's annotation (`jomlStub`), so no Forge is on
// this build's classpath; only the annotation's name and value reach the class file.
//
// BOTH `value` AND `modid`, as the Forge bootstrapper carries: FML 1.8-1.12.2 scans for the same annotation
// and reads `modid`, and puts every jar in `mods/` on the classpath as 1.7.10 does.
//
// THE RANGE STOPS AT 1.19.3, which is where Minecraft adopted JOML and where a second copy becomes
// the split package E-J9-JOML measured. Being refused by range names the reason; a ResolutionException
// does not. 1.7.10 reads `mcmod.info` and never looks at this file.
val jomlDescriptor by tasks.registering {
    group = "single jar"
    description = "The JOML companion's mods.toml and fabric.mod.json, so both loaders load it below 1.19.3."
    val outDir = layout.buildDirectory.dir("generated/joml-companion")
    val modVersion = project.version.toString()
    outputs.dir(outDir)
    doLast {
        val root = outDir.get().asFile
        File(root, "META-INF").mkdirs()
        File(root, "META-INF/mods.toml").writeText("""
            modLoader = "javafml"
            loaderVersion = "[1,)"
            license = "MIT"

            [[mods]]
                modId = "crystalgraphics_joml"
                version = "$modVersion"
                displayName = "JOML (for CrystalGraphics)"
                description = "JOML, for Minecraft versions that ship none. Install below 1.19.3 only."

            [[dependencies.crystalgraphics_joml]]
                modId = "minecraft"
                mandatory = true
                versionRange = "[1.13,1.19.3)"
                ordering = "NONE"
                side = "BOTH"
        """.trimIndent() + "\n")
        // Knot ignores a jar with no fabric.mod.json, which leaves org.joml off the game's classpath.
        File(root, "fabric.mod.json").writeText("""
            {
              "schemaVersion": 1,
              "id": "crystalgraphics_joml",
              "version": "$modVersion",
              "name": "JOML (for CrystalGraphics)",
              "description": "JOML, for Minecraft versions that ship none. Install below 1.19.3 only.",
              "license": "MIT",
              "depends": { "minecraft": "<1.19.3" }
            }
        """.trimIndent() + "\n")
        // Pack format is cosmetic here -- the jar carries no assets -- but its ABSENCE is a warning
        // on every boot from 1.18 on.
        File(root, "pack.mcmeta").writeText(
                "{\"pack\":{\"description\":\"JOML for CrystalGraphics\",\"pack_format\":9}}\n")
    }
}

// The companion's @Mod class, and a stand-in for the annotation it carries. Generated, not checked in:
// it exists only so javafml has a class to construct.
val jomlStubSources by tasks.registering {
    val outDir = layout.buildDirectory.dir("generated/joml-stub")
    outputs.dir(outDir)
    doLast {
        val root = outDir.get().asFile
        File(root, "net/minecraftforge/fml/common").mkdirs()
        File(root, "net/minecraftforge/fml/common/Mod.java").writeText(
            "package net.minecraftforge.fml.common;\n\n" +
            "@java.lang.annotation.Retention(java.lang.annotation.RetentionPolicy.RUNTIME)\n" +
            "public @interface Mod { String value() default \"\"; String modid() default \"\"; }\n")
        File(root, "com/crystalgraphics/joml").mkdirs()
        File(root, "com/crystalgraphics/joml/JomlCompanion.java").writeText(
            "package com.crystalgraphics.joml;\n\n" +
            "/** The mod javafml constructs for the JOML companion; it does nothing else. */\n" +
            "@net.minecraftforge.fml.common.Mod(value = \"crystalgraphics_joml\", modid = \"crystalgraphics_joml\")\n" +
            "public final class JomlCompanion {\n    public JomlCompanion() {}\n}\n")
    }
}

val jomlStub by sourceSets.creating {
    java.srcDir(jomlStubSources)
}

tasks.named<JavaCompile>(jomlStub.compileJavaTaskName) { options.release.set(8) }

val jomlJar by tasks.registering(Jar::class) {
    group = "single jar"
    description = "JOML for the targets whose Minecraft ships none (below 1.19.3)."
    archiveFileName.set("crystalgraphics-joml-${project.version}.jar")
    from(jomlCompanion.map { zipTree(it) }) {
        // Its own module descriptor would make it a named module and defeat the point on any loader
        // that reads one; the licence travels, because MIT asks it to.
        exclude("module-info.class", "META-INF/maven/**")
    }
    from(jomlDescriptor)
    // The mod class only: the annotation stand-in stays out, so the real one is what resolves.
    from(jomlStub.output) { include("com/crystalgraphics/joml/**") }
    manifest {
        attributes(
            "Implementation-Title" to "JOML, for CrystalGraphics below Minecraft 1.19.3",
            "Implementation-Version" to project.version.toString(),
        )
    }
    duplicatesStrategy = DuplicatesStrategy.EXCLUDE
}

// It is part of building the artefacts, not an extra step somebody has to remember.
tasks.named("singleJar") { dependsOn(jomlJar) }

// The animation demo's characters (Goku and the humanoids), left out of the single jar (`exclude("assets/gokukit/**")` above): models and
// textures only, no code. Not part of `singleJar`; build it with `animDemoKitJar`.
val animDemoKitJar by tasks.registering(Jar::class) {
    group = "single jar"
    description = "The animation demo's characters (assets/gokukit), shipped apart from the single jar."
    archiveFileName.set("anim-demo-kit-${project.version}.jar")
    from(project.rootProject.file("core/src/main/resources/assets/gokukit")) { into("assets/gokukit") }
    from(layout.buildDirectory.file("generated/anim-demo-kit/pack.mcmeta"))
    doFirst {
        val meta = layout.buildDirectory.file("generated/anim-demo-kit/pack.mcmeta").get().asFile
        meta.parentFile.mkdirs()
        meta.writeText("{\"pack\":{\"description\":\"Characters for the CrystalGraphics animation demo\",\"pack_format\":9}}\n")
    }
    manifest { attributes("Implementation-Title" to "Animation demo kit for CrystalGraphics",
                          "Implementation-Version" to project.version.toString()) }
}

publishShippedJar(jomlJar, ShippedJar("com.crystalgraphics", "crystalgraphics-joml", "JOML for CrystalGraphics",
    "JOML as a mod, for Minecraft below 1.19.3, which ships none.", Licence.MIT))
