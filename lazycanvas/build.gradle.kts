import com.android.build.api.artifact.SingleArtifact
import org.jetbrains.kotlin.gradle.dsl.JvmTarget
import java.io.File
import java.util.zip.ZipFile

plugins {
    alias(libs.plugins.android.library)
    alias(libs.plugins.compose.compiler)
    alias(libs.plugins.dokka)
    alias(libs.plugins.maven.publish)
}

android {
    namespace = "io.github.hagosalema.lazycanvas"
    // 37 is the floor imposed by androidx.core 1.19+, which Compose depends on.
    compileSdk = 37

    defaultConfig {
        minSdk = 24
        consumerProguardFiles("consumer-rules.pro")
    }

    buildFeatures {
        compose = true
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    testOptions {
        // Required by Robolectric, which runs the Compose UI tests host-side so
        // culling behaviour is verified in CI without a device.
        unitTests.isIncludeAndroidResources = true
    }
}

// AGP 9 compiles Kotlin itself, but the KGP `kotlin` extension is still the
// place to configure it — the plugin just must not be applied explicitly.
kotlin {
    // Every public declaration needs an explicit visibility modifier and return
    // type. Non-negotiable for a library: it makes accidental public API
    // impossible to add by omission.
    explicitApi()

    compilerOptions {
        jvmTarget.set(JvmTarget.JVM_17)
    }
}

// --- API documentation -------------------------------------------------------------

dokka {
    moduleName.set("LazyCanvas")
    dokkaSourceSets.configureEach {
        // "Every public declaration is documented" is only meaningful if undocumented
        // ones are visible, so they are reported rather than silently skipped.
        reportUndocumented.set(true)
        skipEmptyPackages.set(true)
        jdkVersion.set(17)

        // Deep links from the docs back to the exact line of source. Requires the repo
        // to exist at this URL, which it does not yet — harmless until then, and one
        // less thing to remember at release time.
        sourceLink {
            localDirectory.set(file("src/main/kotlin"))
            remoteUrl("https://github.com/HagosAlema/LazyCanvas/tree/master/lazycanvas/src/main/kotlin")
            remoteLineSuffix.set("#L")
        }
    }
    pluginsConfiguration.html {
        footerMessage.set("LazyCanvas — Apache 2.0")
    }
}

// --- Public ABI tracking -----------------------------------------------------------
//
// A checked-in dump of the public ABI, so a breaking change has to be an explicit,
// reviewable commit rather than an accident.
//
// This is hand-rolled because neither off-the-shelf option works under AGP 9's
// built-in Kotlin:
//  - the standalone binary-compatibility-validator plugin registers no tasks at all,
//    because it keys off the Kotlin plugin being *applied*, which AGP 9 forbids;
//  - KGP's experimental `abiValidation` fails for every `binariesSource` value
//    (MAIN_COMPILATION, NON_TEST_COMPILATIONS, MAVEN_PUBLICATIONS) — its Android
//    compilation lookup finds nothing under built-in Kotlin.
//
// So: `javap` over the release classes, filtered and sorted. Less clever than a real
// ABI tool, but it is ~80 lines, has no dependencies, and answers the only question
// that matters — did the public surface change without anyone saying so?
//
// Tasks: `dumpPublicApi` regenerates the baseline, `checkPublicApi` verifies it.

private val apiBaseline = layout.projectDirectory.file("api/lazycanvas.api")

abstract class GeneratePublicApiTask : DefaultTask() {

    /**
     * The release AAR, taken from AGP's artifact API. Wiring a variant *task* by name
     * does not work: those tasks do not exist yet while this file is being configured.
     */
    @get:InputFile
    abstract val aar: RegularFileProperty

    @get:Input
    abstract val javaHome: Property<String>

    /**
     * Kotlin sources, scanned for `internal` declarations.
     *
     * Kotlin `internal` *classes* compile to public JVM classes — only internal
     * functions get name-mangled — so bytecode alone cannot distinguish real API from
     * implementation detail, and the dump would otherwise be full of types like
     * SpatialIndex that no consumer can even reference from Kotlin. Reading the
     * declarations back out of the sources is a heuristic, but a deterministic one that
     * maintains itself: mark a class `internal` and it leaves the baseline.
     *
     * The alternative is moving implementation types into an `.internal` subpackage and
     * filtering on that, which is tidier and also warns off Java consumers. It is a
     * whole-codebase move, so it is not being done in the same breath as freezing the
     * API.
     */
    @get:InputFiles
    abstract val sources: ConfigurableFileCollection

    @get:OutputFile
    abstract val output: RegularFileProperty

    @TaskAction
    fun generate() {
        val jar = File(temporaryDir, "classes.jar")
        ZipFile(aar.get().asFile).use { archive ->
            val entry = archive.getEntry("classes.jar")
                ?: error("no classes.jar inside ${aar.get().asFile}")
            archive.getInputStream(entry).use { input ->
                jar.outputStream().use { output -> input.copyTo(output) }
            }
        }
        val internalDeclarations = scanInternalDeclarations()
        val classNames = ZipFile(jar).use { zip ->
            zip.entries().asSequence()
                .map { it.name }
                .filter { it.endsWith(".class") }
                .map { it.removeSuffix(".class").replace('/', '.') }
                .filter { isPublicApiCandidate(it, internalDeclarations.types) }
                .sorted()
                .toList()
        }
        if (classNames.isEmpty()) error("no classes found in $jar")

        val javap = File(javaHome.get(), "bin/javap")
        val process = ProcessBuilder(
            listOf(javap.absolutePath, "-public", "-classpath", jar.absolutePath) + classNames,
        ).redirectErrorStream(true).start()
        val raw = process.inputStream.bufferedReader().readText()
        check(process.waitFor() == 0) { "javap failed:\n$raw" }

        output.get().asFile.apply { parentFile.mkdirs() }
            .writeText(renderDump(raw, internalDeclarations.callables))
    }

    /**
     * Compiler-generated classes are not API. Anonymous classes and lambdas get numeric
     * `$` segments, Compose generates `ComposableSingletons`, and `when` over enums
     * generates `WhenMappings`. Legitimate nested classes (`CanvasState$Companion`)
     * must survive, so this cannot just filter on `$`.
     */
    private fun isPublicApiCandidate(className: String, internalNames: Set<String>): Boolean {
        if (className.contains("$$")) return false
        if (className.contains("ComposableSingletons")) return false
        if (className.contains("WhenMappings")) return false
        if (className.split('$').drop(1).any { it.isEmpty() || it.first().isDigit() }) return false
        // Also drops nested classes of internal types, since the outer name is checked.
        return className.substringAfterLast('.').split('$')
            .none { it in internalNames }
    }

    private class InternalDeclarations(val types: Set<String>, val callables: Set<String>)

    /**
     * Internal *functions and properties* are not name-mangled either — only internal
     * members of classes are — so `canvasInput` and friends land in the dump looking
     * exactly like API. They have to be filtered by name too, or renaming a private
     * helper would trip the gate and the gate would stop being believed.
     */
    private fun scanInternalDeclarations(): InternalDeclarations {
        val typeRegex = Regex(
            """^\s*internal\s+(?:expect\s+|actual\s+)?(?:abstract\s+|sealed\s+|open\s+|data\s+|value\s+|inline\s+|enum\s+|annotation\s+|fun\s+)*(?:class|interface|object)\s+(\w+)""",
            RegexOption.MULTILINE,
        )
        val callableRegex = Regex(
            """^\s*internal\s+(?:expect\s+|actual\s+|inline\s+|suspend\s+|const\s+|lateinit\s+|open\s+|override\s+)*(?:fun|val|var)\s+(?:<[^>]*>\s+)?(?:[\w.<>?, ]+\.)?(\w+)""",
            RegexOption.MULTILINE,
        )
        val texts = sources.asFileTree.files.filter { it.extension == "kt" }.map { it.readText() }
        val types = texts.flatMap { typeRegex.findAll(it).map { m -> m.groupValues[1] } }.toSet()
        val callables = texts.flatMap { callableRegex.findAll(it).map { m -> m.groupValues[1] } }
            .flatMap { name ->
                // A property also emits accessors, which carry the same visibility.
                val capitalized = name.replaceFirstChar { it.uppercaseChar() }
                listOf(name, "get" + capitalized, "set" + capitalized)
            }
            .toSet()
        return InternalDeclarations(types, callables)
    }

    /** Sorts members within each class and classes against each other, for a stable diff. */
    private fun renderDump(javapOutput: String, internalCallables: Set<String>): String {
        val blocks = mutableMapOf<String, MutableList<String>>()
        var current: String? = null
        javapOutput.lineSequence().forEach { line ->
            val trimmed = line.trim()
            when {
                trimmed.isEmpty() || trimmed.startsWith("Compiled from") -> Unit
                trimmed.endsWith("{") -> {
                    // javap reports visibility, so non-public types filter themselves
                    // out — this catches Kotlin `private` classes, which compile to
                    // package-private and are not API either.
                    current = trimmed.takeIf { it.startsWith("public") }
                    current?.let { blocks.getOrPut(it) { mutableListOf() } }
                }
                trimmed == "}" -> current = null
                // Members with `$` are internal (name-mangled with the module name) or
                // synthetic (`access$`, `$default`), neither of which is public API.
                trimmed.contains('$') || trimmed == "static {};" -> Unit
                memberName(trimmed) in internalCallables -> Unit
                else -> current?.let { blocks.getValue(it).add(trimmed) }
            }
        }
        return buildString {
            blocks.keys.sorted()
                // A file facade left with nothing public in it is noise, not API.
                .filterNot { it.substringBefore(" {").endsWith("Kt") && blocks.getValue(it).isEmpty() }
                .forEach { declaration ->
                    appendLine(declaration)
                    blocks.getValue(declaration).sorted().forEach { appendLine("    $it") }
                    appendLine("}")
                    appendLine()
                }
        }
    }

    /**
     * Method or field name from a javap signature line.
     *
     * Kotlin appends a `-HASH` suffix to any function taking an inline value class
     * (`Offset` is a `long` underneath), so `edgeBounds` appears as
     * `edgeBounds-Wko1d7g`. Identifiers cannot contain `-`, so anything after one is
     * mangling and is dropped before matching. The printed signature keeps it, because
     * the mangled name *is* the ABI.
     */
    private fun memberName(line: String): String =
        line.substringBefore('(').trimEnd(';').substringAfterLast(' ').substringBefore('-')
}

val dumpPublicApi = tasks.register<GeneratePublicApiTask>("dumpPublicApi") {
    group = "verification"
    description = "Regenerates the checked-in public ABI dump."
    javaHome.set(providers.systemProperty("java.home"))
    sources.from(layout.projectDirectory.dir("src/main/kotlin"))
    output.set(apiBaseline)
}

val checkPublicApi = tasks.register<GeneratePublicApiTask>("checkPublicApi") {
    group = "verification"
    description = "Fails when the public ABI differs from the checked-in dump."
    javaHome.set(providers.systemProperty("java.home"))
    sources.from(layout.projectDirectory.dir("src/main/kotlin"))
    output.set(layout.buildDirectory.file("reports/api/lazycanvas.api"))

    val baseline = apiBaseline
    doLast {
        val expected = baseline.asFile
        val actual = output.get().asFile
        if (!expected.exists()) {
            error("No ABI baseline at ${expected.path}. Run :lazycanvas:dumpPublicApi.")
        }
        if (expected.readText() != actual.readText()) {
            error(
                "Public ABI changed. Review the difference, and if it is intended run " +
                    ":lazycanvas:dumpPublicApi and commit the result.\n" +
                    "  expected: ${expected.path}\n  actual:   ${actual.path}",
            )
        }
    }
}

androidComponents {
    onVariants(selector().withName("release")) { variant ->
        val releaseAar = variant.artifacts.get(SingleArtifact.AAR)
        dumpPublicApi.configure { aar.set(releaseAar) }
        checkPublicApi.configure { aar.set(releaseAar) }
    }
}

tasks.named("check") { dependsOn(checkPublicApi) }

dependencies {
    api(platform(libs.androidx.compose.bom))
    api(libs.androidx.compose.foundation)
    api(libs.androidx.compose.ui)
    // Declared explicitly rather than leaned on transitively through foundation:
    // the camera animation API exposes AnimationSpec in its public signature.
    api(libs.androidx.compose.animation.core)

    testImplementation(libs.junit)
    testImplementation(libs.kotlinx.coroutines.test)
    testImplementation(libs.androidx.compose.ui.test.junit4)
    testImplementation(libs.androidx.test.ext.junit)
    testImplementation(libs.robolectric)
    debugImplementation(libs.androidx.compose.ui.test.manifest)
}

mavenPublishing {
    publishToMavenCentral()

    // Signing is only wired up when the key is actually present, so
    // `publishToMavenLocal` works on a machine with no GPG setup.
    if (providers.gradleProperty("signingInMemoryKey").isPresent) {
        signAllPublications()
    }

    coordinates(
        groupId = providers.gradleProperty("GROUP").get(),
        artifactId = "lazycanvas",
        version = providers.gradleProperty("VERSION_NAME").get(),
    )

    pom {
        name.set("LazyCanvas")
        description.set(
            "A virtualized, infinitely pannable and zoomable 2D canvas for " +
                "Jetpack Compose. Renders arbitrary composable content with " +
                "viewport culling, level-of-detail, and node connections.",
        )
        inceptionYear.set("2026")
        url.set("https://github.com/HagosAlema/LazyCanvas")

        licenses {
            license {
                name.set("The Apache License, Version 2.0")
                url.set("https://www.apache.org/licenses/LICENSE-2.0.txt")
            }
        }
        developers {
            developer {
                id.set("hagosalema")
                name.set("Hagos Alema")
                url.set("https://github.com/HagosAlema")
            }
        }
        scm {
            url.set("https://github.com/HagosAlema/LazyCanvas")
            connection.set("scm:git:git://github.com/HagosAlema/LazyCanvas.git")
            developerConnection.set("scm:git:ssh://git@github.com/HagosAlema/LazyCanvas.git")
        }
    }
}
