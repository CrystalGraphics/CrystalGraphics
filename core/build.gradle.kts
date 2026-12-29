import cgbuildlogic.abstractModule
import cgbuildlogic.consumerApi
import cgbuildlogic.consumerApiPreferring
import cgbuildlogic.publishedModule
import cgbuildlogic.registerDownloadTasks
import java.net.URI
import java.security.MessageDigest
import java.io.File as JFile

plugins {
    `java-library`
}

group = "com.crystalgraphics"
version = rootProject.version.toString()

// Version shorthands from gradle.properties
val lombokVer     = rootProject.properties["dep.lombok"].toString()
val jomlVer       = rootProject.properties["dep.joml"].toString()
val lwjglVer      = rootProject.properties["dep.lwjgl"].toString()
val log4jVer      = rootProject.properties["dep.log4j"].toString()
val jabelVer      = rootProject.properties["dep.jabel"].toString()
val junitVer      = rootProject.properties["dep.junit"].toString()
val downgraderVer = rootProject.properties["dep.jvmdowngrader"]?.toString() ?: "0.9.0"

// 1. TOOLCHAIN SETUP
// An abstract module: Java 25, with a Java 8 copy for every consumer below it. @see cgbuildlogic.abstractModule
abstractModule("com/crystalgraphics/jvmdg/core")
publishedModule("CrystalGraphics Core", "A modern GL rendering engine for Minecraft: materials, meshes, framebuffers, text.")

tasks.withType<Jar>().configureEach {
    archiveBaseName.set("graphicsCore")
}

tasks.withType<JavaCompile>().configureEach {
    options.encoding = "UTF-8"
}
//// 2. CONFIGURATIONS & VARIANTS
//val jvmAttr = Attribute.of("org.gradle.jvm.version", Int::class.javaObjectType)
//
//// Isolated tool configurations (won't leak into compilation/runtime)
//val downgraderConfig by configurations.creating
//val jabelConfig by configurations.creating
//
//val java8Variant by configurations.creating {
//    isCanBeConsumed = true
//    isCanBeResolved = false
//    attributes {
//        attribute(jvmAttr, 8)
//        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
//    }
//}
//
//val java17Variant by configurations.creating {
//    isCanBeConsumed = true
//    isCanBeResolved = false
//    attributes {
//        attribute(jvmAttr, 17)
//        attribute(Usage.USAGE_ATTRIBUTE, objects.named(Usage::class.java, Usage.JAVA_RUNTIME))
//    }
//}

// 3. REPOSITORIES
repositories {
    maven {
        name = "Minecraft Libraries"
        url = uri("https://libraries.minecraft.net/")
    }
    maven {
        name = "GTNH Maven"
        url = uri("https://nexus.gtnewhorizons.com/repository/public/")
    }
    maven {
        name = "WagYourTail Maven"
        url = uri("https://maven.wagyourtail.xyz/releases")
    }
    maven {
        name = "Minecraft Libraries"
        url = uri("https://libraries.minecraft.net/")
    }
    mavenCentral()
}

// 4. DEPENDENCIES
dependencies {

    // --- STANDARD DEPENDENCIES ---
    compileOnly("xyz.wagyourtail.jvmdowngrader:jvmdowngrader-java-api:$downgraderVer:downgraded-8")

    consumerApi(project(":freetype-msdfgen-harfbuzz-bindings"))
    consumerApi(project(":media"))
    compileOnly("com.google.code.findbugs:jsr305:3.0.2")
    // The command model, as in :platform (consumerApi, never bundled); the tests run on the newest.
    consumerApiPreferring("com.mojang:brigadier", "1.0.14")
    testImplementation("com.mojang:brigadier:1.3.11")
    compileOnly("de.javagl:obj:0.4.0")
    compileOnly("de.javagl:jgltf-model:2.0.4")
    compileOnly("commons-io:commons-io:2.4")
    // CgFiles.JSON: every Minecraft ships Gson, 1.7.10 the oldest, 2.2.4. Compile against that one: a later
    // API (static JsonParser.parseString, 2.8.6) is a NoSuchMethodError in game.
    compileOnly("com.google.code.gson:gson:2.2.4")
    // CgFiles.YAML: no Minecraft ships YAML. The single jar shades and relocates it; consumerApi puts it on a
    // consumer's dev runtime, where CgFiles would otherwise fail to load. Never import org.yaml outside core:
    // in game it is relocated.
    consumerApi("org.yaml:snakeyaml:2.7")
    compileOnly("org.hotswapagent:hotswap-agent-core:1.4.1")

    compileOnly("org.lwjgl.lwjgl:lwjgl:$lwjglVer")
    // The API names org.joml; the real artifact, which Minecraft ships from 1.19.3.
    consumerApi("org.joml:joml:$jomlVer")

    compileOnly("org.projectlombok:lombok:1.18.44")
    annotationProcessor("org.projectlombok:lombok:1.18.44")
    testCompileOnly("org.projectlombok:lombok:1.18.44")
    testAnnotationProcessor("org.projectlombok:lombok:1.18.44")

    // Keep compileOnly so `import ...Desugar` doesn't crash the plain compile
    // Notice: We NO LONGER have annotationProcessor(jabel) here.
    compileOnly("com.github.bsideup.jabel:jabel-javac-plugin:$jabelVer")

    consumerApi(project(":platform"))
    compileOnly("org.apache.logging.log4j:log4j-api:$log4jVer")

    // A LOGGING PROVIDER FOR THE TEST RUNTIME. Main compiles against log4j-api 2.0-beta9 because
    // 1.7.10 ships it and the binary signatures have to match; nothing provides it under `test`, so
    // every test that touched a class holding a `LogManager.getLogger` field died in its static
    // initialiser with NoClassDefFoundError -- which is most of the material pipeline.
    //
    // MODERN here, not beta9: compiling against beta9 binds the parameterised calls to the varargs
    // overload every later log4j still has, and beta9's own ThrowableProxy is a hazard the invariants
    // record. log4j-core brings a matching api transitively.
    testImplementation("org.apache.logging.log4j:log4j-core:2.26.1")

    testImplementation("junit:junit:$junitVer")
    testImplementation("org.lwjgl.lwjgl:lwjgl:$lwjglVer")
    testImplementation("org.joml:joml-jdk8:$jomlVer")
    testImplementation("de.javagl:obj:0.4.0")
    testImplementation("de.javagl:jgltf-model:2.0.4")
    testImplementation("com.google.code.gson:gson:2.11.0")
    testImplementation("org.yaml:snakeyaml:2.7")
    testImplementation(project(":freetype-msdfgen-harfbuzz-bindings"))
    testImplementation(project(":media"))
    testImplementation(project(":platform"))
}

// ── headlessTest: what a dedicated server runs ───────────────────────────────
// core and platform with no LWJGL, no font bindings and no GL context: a test that needs one of those cannot
// compile here, which is the assertion.
val headlessTest: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}

dependencies {
    "headlessTestImplementation"(project(":platform"))
    // AVIF is decoded on a server too
    "headlessTestImplementation"(project(":media"))
    "headlessTestImplementation"("junit:junit:$junitVer")
    "headlessTestImplementation"("org.yaml:snakeyaml:2.7")
    "headlessTestImplementation"("org.joml:joml-jdk8:$jomlVer")
    "headlessTestImplementation"("org.apache.logging.log4j:log4j-core:2.26.1")
    // The bible gate reads the format's JSON schemas.
    "headlessTestImplementation"("com.google.code.gson:gson:2.11.0")
    "headlessTestCompileOnly"("com.google.code.findbugs:jsr305:3.0.2")
    "headlessTestCompileOnly"("org.projectlombok:lombok:1.18.44")
    "headlessTestAnnotationProcessor"("org.projectlombok:lombok:1.18.44")
}

val headlessTestTask = tasks.register<Test>("headlessTest") {
    description = "Server-side tests: core and platform with no LWJGL, fonts or GL context on the classpath."
    group = "verification"
    testClassesDirs = headlessTest.output.classesDirs
    classpath = headlessTest.runtimeClasspath
    useJUnit()
    // The format's schemas, where the private plan checkout sits beside this one; the bible gate skips without them.
    val spec = rootProject.file("../plan/crystalgraphics/vfx-aaa/spec")
    if (spec.isDirectory) systemProperty("crystalgraphics.spec", spec.absolutePath)
    // Caches a test fills go under build/, not into the source tree
    systemProperty("crystalgraphics.cache.dir", layout.buildDirectory.dir("test-cache").get().asFile.absolutePath)
    // The user docs' generated reference tables rewritten (ReferenceDocsTest): -PupdateDocs=true
    providers.gradleProperty("updateDocs").orNull?.let { systemProperty("crystalgraphics.docs.update", it) }
    // The kits' round-trip gate, asked for: -Pkits=<namespace>=<dir>;...
    providers.gradleProperty("kits").orNull?.let {
        systemProperty("crystalgraphics.kits", it)
        maxHeapSize = "3g"   // a batch of resolved kit assets and their closures
    }
    // The kits' whole load timed, every asset in one pipeline: -PkitsTimed [-PkitsCache=<registry cache file>]
    if (providers.gradleProperty("kitsTimed").isPresent) {
        systemProperty("crystalgraphics.kits.timed", "true")
        maxHeapSize = "8g"
    }
    providers.gradleProperty("kitsCache").orNull?.let { systemProperty("crystalgraphics.kits.cache", it) }
    // Only these kinds and what they reach, as a game loading what it plays: -PkitsPrimaries=cue
    providers.gradleProperty("kitsPrimaries").orNull?.let { systemProperty("crystalgraphics.kits.primaries", it) }
    // A game's tonemapper table, to check the film LUT's bake cell by cell: -PgameLut=<x,y,z,r,g,b csv>
    providers.gradleProperty("gameLut").orNull?.let { systemProperty("crystalgraphics.gameLut", it) }
    // The shape census over a slice of the kits' moves: -PcensusPacks=<text>,...
    providers.gradleProperty("censusPacks").orNull?.let { systemProperty("crystalgraphics.census.packs", it) }
    // And systems whose id contains one, in a move or not: -PcensusSystems=<text>,...
    providers.gradleProperty("censusSystems").orNull?.let { systemProperty("crystalgraphics.census.systems", it) }
    // -PcensusMaterials=false leaves materials uncompiled: each emitter then compiles to its renderers' materials,
    // which fail last, so the census shows the emitters' own causes past the materials not ported yet
    providers.gradleProperty("censusMaterials").orNull?.let { systemProperty("crystalgraphics.census.materials", it) }
    // The kits' binaries (a field's FGA) read as a game reads them: -PkitRoots=<a folder holding assets/<kit>>
    providers.gradleProperty("kitRoots").orNull?.let { systemProperty("crystalgraphics.resourceOverrideDirs", it) }
    // GeckoLib models and animations, each folder's geo/ and animations/ loaded and converted: -PgeckoAssets=<dir>;...
    providers.gradleProperty("geckoAssets").orNull?.let { systemProperty("crystalgraphics.geckoAssets", it) }
    // A longer fuzz of the image codecs: -Pfuzz=<iterations>
    providers.gradleProperty("fuzz").orNull?.let {
        systemProperty("crystalgraphics.fuzz.iterations", it)
        jvmArgs("-XX:-OmitStackTraceInFastThrow")
    }
    // An imported anim_graph file checked against the census it was imported from: -PanimGraphFile= -PanimGraphCensus=
    providers.gradleProperty("animGraphFile").orNull?.let { systemProperty("crystalgraphics.animGraph.file", it) }
    providers.gradleProperty("animGraphCensus").orNull?.let { systemProperty("crystalgraphics.animGraph.census", it) }
    providers.gradleProperty("animGraphParent").orNull?.let { systemProperty("crystalgraphics.animGraph.parent", it) }
    providers.gradleProperty("animGraphKit").orNull?.let { systemProperty("crystalgraphics.animGraph.kit", it) }
    // The kits' shading models, registered before their materials compile: -PkitShading=<namespace>=<kit dir>;...
    providers.gradleProperty("kitShading").orNull?.let { systemProperty("crystalgraphics.kits.shading", it) }
    // A move's materials, every one required to compile: -PkitMaterials=<file of ids, one a line>
    providers.gradleProperty("kitMaterials").orNull?.let { systemProperty("crystalgraphics.kits.materials", it) }
}

tasks.named<Test>("test") {
    systemProperty("crystalgraphics.graph.check", "throw")   // CgGraphCheck: undeclared accesses refused
    systemProperty("crystalgraphics.cache.dir", layout.buildDirectory.dir("test-cache").get().asFile.absolutePath)
    // The kits, for what a client loads of them (a puppet's model and clip): -Pkits=<namespace>=<dir>;...
    providers.gradleProperty("kits").orNull?.let { systemProperty("crystalgraphics.kits", it) }
    // Skinned glTFs loaded and cooked both ways: -PskinnedMeshes=<folder of .glb>,...
    providers.gradleProperty("skinnedMeshes").orNull?.let { systemProperty("crystalgraphics.skinnedMeshes", it) }
    // A mesh and a folder of clips of its own files, played on it: -PskinnedClips=<mesh.glb>=<folder>,...
    providers.gradleProperty("skinnedClips").orNull?.let { systemProperty("crystalgraphics.skinnedClips", it) }
}

tasks.named("check") { dependsOn(headlessTestTask) }

// ── examples: the docs' example mods, each compiled on its own against the API it teaches ──
// At Java 8 against the Java 8 copies of core and platform: what a reader on the oldest versions builds with. Their
// pages' code blocks are checked against these files by DocsRulesTest; what a lesson promises on screen, by
// DocsExamplesTest.
val compileExamples = tasks.register("compileExamples") {
    description = "Compiles every example mod under examples/."
    group = "verification"
}
val examplesRoot = rootProject.file("examples")
examplesRoot.walkTopDown()
    .filter { it.isDirectory && it.invariantSeparatorsPath.endsWith("/src/main/java") }
    .forEach { src ->
        val example = src.parentFile.parentFile.parentFile.relativeTo(examplesRoot).invariantSeparatorsPath
        val task = tasks.register<JavaCompile>("compileExample_" + example.replace(Regex("[^A-Za-z0-9]+"), "_")) {
            description = "Compiles the example mod examples/$example."
            val platform = project(":platform").layout.buildDirectory
            val platformBuild = platform.get().asFile.toPath()
            val coreMain = sourceSets["main"].output
            dependsOn(":platform:downgradedJar", "downgradedJar")
            source = fileTree(src)
            classpath = sourceSets["downgraded"].output + files(platform.dir("downgraded/classes")) +
                    headlessTest.compileClasspath.filter { f -> f !in coreMain.files && !f.toPath().startsWith(platformBuild) }
            javaCompiler.set(tasks.compileJava.get().javaCompiler)
            options.release.set(8)
            options.compilerArgs.addAll(listOf("-Xlint:-options", "-proc:none"))
            destinationDirectory.set(layout.buildDirectory.dir("examples/$example"))
        }
        compileExamples { dependsOn(task) }
    }
tasks.named("check") { dependsOn(compileExamples) }

/** Tests matching {@code pattern}, run against the Java 8 copies of core and platform instead of their Java 25 classes. */
fun onJava8Copy(name: String, about: String, pattern: String) = tasks.register<Test>(name) {
    description = about
    group = "verification"
    useJUnit()
    val test = sourceSets["test"]
    val platform = project(":platform").layout.buildDirectory
    val platformBuild = platform.get().asFile.toPath()
    val coreMain = sourceSets["main"].output
    dependsOn(":platform:downgradedJar", "downgradedJar")
    testClassesDirs = test.output.classesDirs
    classpath = test.output + sourceSets["downgraded"].output +
            files(platform.dir("downgraded/classes"), platform.dir("resources/main")) +
            test.runtimeClasspath.filter { f -> f !in coreMain.files && !f.toPath().startsWith(platformBuild) }
    filter { includeTestsMatching(pattern) }
}

// T5: the allocation proofs again on the Java 8 copies, where a jvmdg stub on a hot path would allocate.
// By hand: ./gradlew :core:allocationProofsOnJava8Copy
onJava8Copy("allocationProofsOnJava8Copy", "The *AllocationTest proofs against the Java 8 copies of core and platform.",
        "*AllocationTest")
// A codec from a class's fields reflects on what the downgrade made of it: ./gradlew :core:fieldsOfOnJava8Copy
onJava8Copy("fieldsOfOnJava8Copy", "CgFieldsOfTest against the Java 8 copies of core and platform.", "*CgFieldsOfTest")

// ── unicodeTest: text against Unicode's own test files ──
// Compiled for Java 8 against the Java 8 copies, because what Java's own classes answer depends on the JVM that runs
// them. By hand: ./gradlew :core:unicode :core:unicodeOnJava8. CrystalGUI's `conformance` runs the first.
val unicodeFiles by tasks.registering {
    description = "Downloads Unicode's test files, once for every checkout on the computer."
    val version = "18.0.0"
    val to = File(System.getProperty("user.home"), ".cache/crystalgui/unicode/$version")
    val files = listOf("BidiTest.txt", "BidiCharacterTest.txt", "auxiliary/LineBreakTest.txt", "auxiliary/GraphemeBreakTest.txt",
            "auxiliary/WordBreakTest.txt")
    onlyIf { files.any { !File(to, it.substringAfter('/')).isFile } }
    doLast {
        to.mkdirs()
        for (file in files) {
            val into = File(to, file.substringAfter('/'))
            if (into.isFile) continue
            logger.lifecycle("Downloading Unicode's $file")
            // Moved into place, so half a download is seen as none
            val part = File(to, into.name + ".part")
            URI.create("https://www.unicode.org/Public/$version/ucd/$file").toURL().openStream().use { from -> part.outputStream().use { from.copyTo(it) } }
            if (!part.renameTo(into)) throw GradleException("could not write $into")
        }
    }
}
val unicodeTest: SourceSet by sourceSets.creating
dependencies { "unicodeTestImplementation"("junit:junit:$junitVer") }
run {
    val platform = project(":platform").layout.buildDirectory
    val platformBuild = platform.get().asFile.toPath()
    val coreMain = sourceSets["main"].output
    val java8Copies = sourceSets["downgraded"].output +
            files(platform.dir("downgraded/classes"), platform.dir("resources/main")) +
            configurations["testRuntimeClasspath"].filter { f -> f !in coreMain.files && !f.toPath().startsWith(platformBuild) }
    unicodeTest.compileClasspath = java8Copies + configurations["unicodeTestCompileClasspath"]
    tasks.named<JavaCompile>(unicodeTest.compileJavaTaskName) {
        dependsOn(":platform:downgradedJar", "downgradedJar")
        javaCompiler.set(tasks.compileJava.get().javaCompiler)
        options.release.set(8)
        options.compilerArgs.addAll(listOf("-Xlint:-options", "-proc:none"))
    }
    for ((task, java) in listOf("unicode" to 25, "unicodeOnJava8" to 8)) {
        tasks.register<Test>(task) {
            description = "Text against Unicode's test files, on Java $java."
            group = "verification"
            useJUnit()
            testClassesDirs = unicodeTest.output.classesDirs
            classpath = unicodeTest.output + java8Copies
            javaLauncher.set(javaToolchains.launcherFor { languageVersion.set(JavaLanguageVersion.of(java)) })
            systemProperty("crystalgraphics.unicode",
                    System.getProperty("user.home") + "/.cache/crystalgui/unicode/18.0.0")
            systemProperty("crystalgraphics.unicode.results",
                    providers.gradleProperty("conformanceDir")
                    .getOrElse(layout.buildDirectory.dir("conformance").get().asFile.absolutePath))
            testLogging { showStandardStreams = true }
            outputs.upToDateWhen { false }
            dependsOn(unicodeFiles)
            // CrystalGUI's command prints what failed, and still plays its other suites
            ignoreFailures = gradle.parent?.startParameter?.taskNames.orEmpty().any { it.substringAfterLast(':') == "conformance" }
        }
    }
}

// T9: JMH for the innermost loops (GPL-2.0 with the classpath exception: a development tool, never shipped). By hand
// when a loop changes, B/op from -prof gc reading 0: ./gradlew :core:jmh [-Pjmh.include=CgCurveBench]
val jmh: SourceSet by sourceSets.creating {
    compileClasspath += sourceSets["main"].output
    runtimeClasspath += sourceSets["main"].output
}
dependencies {
    "jmhImplementation"(project(":platform"))
    "jmhImplementation"("org.openjdk.jmh:jmh-core:1.37")
    "jmhImplementation"("org.joml:joml-jdk8:$jomlVer")
    "jmhImplementation"("org.apache.logging.log4j:log4j-core:2.26.1")
    "jmhAnnotationProcessor"("org.openjdk.jmh:jmh-generator-annprocess:1.37")
}
tasks.register<JavaExec>("jmh") {
    description = "The JMH benchmarks, with the GC profiler: B/op must read 0."
    group = "verification"
    classpath = jmh.runtimeClasspath
    mainClass.set("org.openjdk.jmh.Main")
    args(providers.gradleProperty("jmh.include").orElse(".*Bench.*").get(), "-prof", "gc", "-f", "1",
            "-wi", "3", "-i", "5", "-w", "1s", "-r", "1s")
}

// ── Import guard ─────────────────────────────────────────────────────────────
//
// ENABLED 2026-08-21. Its own AGENTS.md warned that the guard below was commented out and that
// CrystalGUI's equivalent being active must not be assumed by analogy -- "silently claiming enforcement
// that does not exist is worse than having none". Both core/ and platform/ are clean today, so turning
// it on costs nothing and only prevents a regression.
//
// WHAT IT DOES NOT CATCH, said plainly because it was briefly written down as if it did: it would not
// have found any of the three failures that stopped CrystalGraphics loading on a dedicated server. All
// three were in runtime/mc/1710/, where org.lwjgl is a LEGAL import, or in CgPlatform, which imports nothing
// offending and simply CALLED platform.gl(). That class of bug is "a client-only class is constructed
// on a server", which is a runtime property no import scan can see. The dedicated-server boot is what
// catches it, and it did -- all three in one run.
//
// org.lwjgl is included here and was missing from the commented-out original.
tasks.named<JavaCompile>("compileJava") {
    val srcRoot: String = layout.projectDirectory.dir("src/main/java").asFile.absolutePath
    doLast {
        val violations = JFile(srcRoot).walkTopDown()
            .filter { it.isFile && it.extension == "java" }
            .filter { f ->
                f.readLines().any { line ->
                    val trimmed = line.trimStart()
                    trimmed.startsWith("import ") && (
                        trimmed.contains("net.minecraft") ||
                            trimmed.contains("cpw.mods.fml") ||
                            trimmed.contains("net.minecraftforge") ||
                            trimmed.contains("org.lwjgl")
                        )
                }
            }
            .toList()
        if (violations.isNotEmpty()) {
            error("MC/Forge/LWJGL imports found in core/ (this layer is loader-blind): " +
                violations.joinToString(", ") { it.relativeTo(JFile(srcRoot)).toString() })
        }
    }
}

//// 5. PIPELINE A: PURE JAVA 17 COMPILATION
//val compileJava = tasks.named<JavaCompile>("compileJava") {
////    options.release.set(17)
//
//    // No Jabel flags here. Just pure Java 17 + Lombok.
//
//    val srcRoot: String = layout.projectDirectory.dir("src/main/java").asFile.absolutePath
//    doLast {
//        val violations = File(srcRoot).walkTopDown()
//            .filter { it.isFile && it.extension == "java" }
//            .filter { f ->
//                f.readLines().any { line ->
//                    val trimmed = line.trimStart()
//                    trimmed.startsWith("import ") && (
//                        trimmed.contains("net.minecraft") ||
//                            trimmed.contains("cpw.mods.fml") ||
//                            trimmed.contains("net.minecraftforge")
//                        )
//                }
//            }
//            .toList()
//        if (violations.isNotEmpty()) error("MC imports found in core/: ${violations.map { it.name }}")
//    }
//}
//
//// 6. PIPELINE B: JAVA 8 INTERMEDIATE (Jabel Active)
//val compileJabel by tasks.registering(JavaCompile::class) {
//    // FORCE THIS TASK TO USE JDK 17
//    javaCompiler.set(javaToolchains.compilerFor {
//        languageVersion.set(JavaLanguageVersion.of(17))
//    })
//
//    source = sourceSets.main.get().java
//    classpath = sourceSets.main.get().compileClasspath
//    destinationDirectory.set(layout.buildDirectory.dir("classes/java8/intermediate"))
//
//    // Target Java 8 (via Jabel)
//    options.release.set(8)
//
//    // Activate Jabel
//    options.compilerArgs.add("-Xplugin:jabel")
//
//    // Merge standard processors (Lombok) with Jabel
//    options.annotationProcessorPath = sourceSets.main.get().annotationProcessorPath.plus(jabelConfig)
//}

//// 7. PIPELINE C: JVMDOWNGRADER POST-PROCESSING
//val downgradeClasses by tasks.registering(Exec::class) {
//    // This task pulls from compileJabel, NOT compileJava
//    dependsOn(compileJabel)
//
//    val inputDir = compileJabel.get().destinationDirectory.get().asFile
//    val outputDir = layout.buildDirectory.dir("classes/java8/final").get().asFile
//
//    inputs.dir(inputDir)
//    outputs.dir(outputDir)
//    inputs.files(downgraderConfig)
//    inputs.files(sourceSets.main.get().compileClasspath)
//
//    doFirst {
//        val javaExe = javaToolchains.launcherFor {
//            languageVersion.set(JavaLanguageVersion.of(jdkVersion))
//        }.get().executablePath.asFile.absolutePath
//
//        val cliJar = downgraderConfig.files
//            .find { it.name.contains("jvmdowngrader") && it.name.endsWith(".jar") }
//            ?.absolutePath
//            ?: throw GradleException("Could not find the jvmdowngrader jar in downgraderConfig")
//
//        val cpPath = sourceSets.main.get().compileClasspath.asPath
//
//        // Execute WagYourTail Downgrader
//        commandLine(
//            javaExe,
//            "-jar", cliJar,
//            "-c", "52", // Target Class Version 52 (Java 8)
//            "downgrade",
//            "-t", inputDir.absolutePath,
//            outputDir.absolutePath,
//            "-cp", cpPath
//        )
//    }
//}
//
//// 7. UPDATED TASK
//val java8Jar by tasks.registering(Jar::class) {
//    archiveClassifier.set("java8")
//
//    // Include the downgraded classes
//    from(layout.buildDirectory.dir("classes/java8/final"))
//
//    // FIX: Reference the task directly.
//    // Passing 'tasks.processResources' tells Gradle: "I need the output of this task."
//    // This creates the implicit dependency and stops the validation error.
//    from(tasks.processResources)
//
//    // Ensure this runs after the downgrader
//    dependsOn(downgradeClasses)
//}
//
//// 8. CLEAN ARTIFACT MAPPING
//artifacts {
//    // Java 8 Consumers get the JAR
//    add(java8Variant.name, java8Jar) {
//        builtBy(java8Jar)
//    }
//
//    // Java 17 Consumers get the raw, untouched Java 17 compile
//    add(java17Variant.name, compileJava.map { it.destinationDirectory.get() }) {
//        builtBy(compileJava)
//    }
//}

// This jar carries no sources: only CrystalGUI's script editor reads them, so CrystalGUI's language jar
// ships `assets/crystalgraphics/sources` (5 MB) from this module's `src/main/java`.

// ── Downloads (docs/STORAGE.md §7) ───────────────────────────────────────────────────────────────────
//
// The locations file is checked by the code that reads it. The shader toolchain's pins must be the jars the Vulkan
// module is built against, each platform's natives included: a GL-era client loads exactly those beside its own LWJGL.
val downloadLocations = file("src/main/resources/assets/crystalgraphics/download/locations.json")
val downloadTool: Configuration by configurations.creating { isCanBeConsumed = false }
val shaderToolchain: Configuration by configurations.creating { isCanBeConsumed = false; isTransitive = false }
val toolchainLwjgl = rootProject.properties["dep.lwjgl3.vulkan"].toString()
val toolchainPlatforms = listOf("windows", "windows-arm64", "linux", "linux-arm64", "macos", "macos-arm64")
dependencies {
    downloadTool("com.google.code.gson:gson:2.11.0")
    downloadTool("org.apache.logging.log4j:log4j-core:2.26.1")
    for (artifact in listOf("lwjgl", "lwjgl-shaderc", "lwjgl-spvc")) {
        shaderToolchain("org.lwjgl:$artifact:$toolchainLwjgl")
        for (platform in toolchainPlatforms) shaderToolchain("org.lwjgl:$artifact:$toolchainLwjgl:natives-$platform")
    }
}
val downloadTasks = registerDownloadTasks(downloadLocations,
    files(sourceSets.main.get().output, configurations.runtimeClasspath, downloadTool)) { shaderToolchain.files }

val checkShaderToolchainPins = tasks.register("checkShaderToolchainPins") {
    group = "verification"
    description = "Fails unless the locations file pins the shader toolchain dep.lwjgl3.vulkan resolves, every platform's natives."
    inputs.file(downloadLocations)
    inputs.files(shaderToolchain)
    doLast {
        @Suppress("UNCHECKED_CAST")
        val files = (groovy.json.JsonSlurper().parse(downloadLocations) as Map<String, Any?>)["files"] as Map<String, Map<String, Any?>>
        val pinned = files.filterKeys { it.startsWith("shader-toolchain/") }.mapValues { it.value["digest"] as String? }
        val resolved = shaderToolchain.resolvedConfiguration.resolvedArtifacts.associate { artifact ->
            val folder = artifact.classifier?.removePrefix("natives-")?.let { "$it/" } ?: ""
            val sha1 = MessageDigest.getInstance("SHA-1").digest(artifact.file.readBytes()).joinToString("") { "%02x".format(it) }
            "shader-toolchain/$folder${artifact.file.name}" to "sha1:$sha1"
        }
        val offences = (resolved.keys + pinned.keys).sorted().filter { resolved[it] != pinned[it] }
            .map { "$it: pinned ${pinned[it]}, resolved ${resolved[it]}" }
        if (offences.isNotEmpty()) {
            throw GradleException("${downloadLocations.name} is not the shader toolchain of LWJGL $toolchainLwjgl:\n  " +
                offences.joinToString("\n  "))
        }
    }
}
downloadTasks.check.configure { dependsOn(checkShaderToolchainPins) }
tasks.named("check") { dependsOn(downloadTasks.check) }
