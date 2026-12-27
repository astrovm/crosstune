import java.lang.management.ManagementFactory
import java.security.MessageDigest
import java.util.HexFormat
import java.util.zip.ZipFile
import kotlinx.kover.gradle.plugin.dsl.CoverageUnit
import org.gradle.api.artifacts.FileCollectionDependency
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.artifacts.component.ProjectComponentIdentifier
import org.gradle.api.artifacts.result.ResolvedComponentResult
import org.gradle.api.artifacts.result.ResolvedDependencyResult

plugins {
    id("com.android.application")
    id("org.jetbrains.kotlin.plugin.compose")
    id("org.jetbrains.kotlinx.kover")
    id("androidx.baselineprofile")
    id("pl.droidsonroids.pitest")
}

// projectM comes as a submodule. A checkout without it, like GitHub's own code scanning, still
// builds, just with no visuals: they need the native library, and the app runs fine without it.
val projectM = rootProject.file("third_party/projectm/CMakeLists.txt").exists()
if (!projectM) logger.warn("third_party/projectm is missing, so this build has no MilkDrop visuals. Run: git submodule update --init --recursive")

android {
    namespace = "com.astrovm.crosstune"
    compileSdk {
        version = release(37) { minorApiLevel = 2 }
    }

    // The Android fixtures and their JVM tests share these helpers.
    sourceSets.named("test") { kotlin.directories += "src/sharedTest/kotlin" }
    sourceSets.named("androidTest") { kotlin.directories += "src/sharedTest/kotlin" }

    defaultConfig {
        applicationId = "com.astrovm.crosstune"
        minSdk = 26
        targetSdk = 37
        // For X.Y.Z use X*1000000 + Y*10000 + Z*100. Update both values for each release.
        versionCode = 2300100
        versionName = "2.30.1"

        testInstrumentationRunner = providers.gradleProperty("crosstuneTestRunner").orElse("androidx.test.runner.AndroidJUnitRunner").get()

        // MilkDrop visuals, drawn by projectM, built for phones and for emulators.
        ndk {
            // One per line: Renovate reads listOf("a", "b", "c") as a Maven library.
            abiFilters += "arm64-v8a"
            abiFilters += "armeabi-v7a"
            abiFilters += "x86_64"
        }
        if (projectM) {
            externalNativeBuild {
                cmake {
                    // One library, with nothing else to ship alongside it.
                    arguments += "-DANDROID_STL=c++_static"
                }
            }
        }
    }

    // Pinned, so every build, F-Droid's too, makes the same native library.
    ndkVersion = "30.0.16248370"
    if (projectM) {
        externalNativeBuild {
            cmake {
                path = file("src/main/cpp/CMakeLists.txt")
                version = "4.1.2"
            }
        }
    }

    buildTypes {
        release {
            isMinifyEnabled = true
            isShrinkResources = true
            proguardFiles(
                getDefaultProguardFile("proguard-android-optimize.txt"),
                "proguard-rules.pro"
            )
        }
        // "Crosstune Dev": what Android Studio runs, so Live Edit works, and what's tried on a phone.
        // Its own package, so it installs next to the released app.
        debug {
            applicationIdSuffix = ".dev"
            versionNameSuffix = "-dev"
        }
        // With -PperfBuild: the release build, minified and not debuggable, as "Crosstune Dev", to
        // measure how smooth it is with scripts/perf/perf.py. A debug build runs most of its code in
        // Android's interpreter, so its frames are slower than anyone's phone draws them.
        if (providers.gradleProperty("perfBuild").isPresent) {
            create("perf") {
                initWith(getByName("release"))
                applicationIdSuffix = ".dev"
                versionNameSuffix = "-perf"
                signingConfig = signingConfigs.getByName("debug")
                isProfileable = true
                matchingFallbacks += "release"
            }
        }
    }

    compileOptions {
        sourceCompatibility = JavaVersion.VERSION_17
        targetCompatibility = JavaVersion.VERSION_17
    }

    buildFeatures {
        compose = true
    }

    packaging {
        resources {
            // Kuromoji's core and dictionary jars each carry the same notes; one copy is enough.
            pickFirsts += setOf("META-INF/CONTRIBUTORS.md", "META-INF/LICENSE.md", "META-INF/NOTICE.md")
            // UniDic's dictionary is fetched, see UniDic.kt, rather than making the app 46 MB bigger.
            excludes += "com/atilika/kuromoji/unidic/*.bin"
        }
    }

    bundle {
        // The in-app language picker needs every language on the phone, not only the phone's own.
        language {
            enableSplit = false
        }
    }

    testOptions {
        unitTests {
            isIncludeAndroidResources = true
        }
    }

    lint {
        // Lint runs in full on the debug build in CI, so a release build doesn't check again.
        checkReleaseBuilds = false
    }
}

baselineProfile {
    // One profile for every build, kept in src/main so F-Droid's build of a tag has the same one.
    mergeIntoMain = true
    // Builds only use the committed profile. Generating one needs a device, which CI doesn't have.
    automaticGenerationDuringBuild = false
}

val composeStability = layout.projectDirectory.file("compose-stability.conf")
composeCompiler {
    stabilityConfigurationFiles.add(composeStability)
}

// The Kotlin compile isn't told that the Compose compiler reads that file, so a change to it alone left the classes
// as they were, unstable as before (StableStateTest failed on a build made before the change). As an input of its
// own, a change to it makes Gradle compile everything again, not only the files that changed.
tasks.matching { it.name.startsWith("compile") && it.name.endsWith("Kotlin") }.configureEach {
    inputs.file(composeStability).withPathSensitivity(PathSensitivity.NONE).withPropertyName("composeStability")
}

// The Compose compiler's reports, with -PcomposeReports: which classes it can't call stable, and which
// composables it can't skip, so a screen composed again for nothing shows. Off by default. They land
// in app/build/compose/, which git leaves out.
if (providers.gradleProperty("composeReports").isPresent) {
    composeCompiler {
        reportsDestination = layout.buildDirectory.dir("compose/reports")
        metricsDestination = layout.buildDirectory.dir("compose/metrics")
    }
}

// CI runs the unit tests in a few jobs at once, and judges their coverage together in one more: -PkoverOfJobs names the
// folder with each job's results, whose coverage is read in place of running the tests here. Kover says nothing of one
// that's missing, so scripts/test-shards/shards.py checks that each job's is there first.
val koverOfJobs = providers.gradleProperty("koverOfJobs").orNull?.let { fileTree(rootProject.file(it)) { include("**/*.ic") }.files }

kover {
    if (koverOfJobs != null) currentProject { instrumentation { disabledForTestTasks.add("testDebugUnitTest") } }
    reports {
        filters {
            excludes {
                // The MilkDrop visuals' native library and GL thread need a GPU, which unit tests
                // don't have; they're checked on a phone. What they're told to do is tested, and that the
                // GL thread stops them however it ends, under Robolectric's stand-in for EGL.
                classes("com.astrovm.crosstune.NativeMilkdrop*", "com.astrovm.crosstune.GlThread", "com.astrovm.crosstune.MilkdropView*", "com.astrovm.crosstune.MilkdropBehind*")
                // Shizuku runs on a phone, where it's checked; what it's told to run is tested, and that
                // each command's output is read to its end, through a fake process.
                classes("com.astrovm.crosstune.ShizukuShell*")
                // Waking another music app binds to it, which needs a phone, where it's checked.
                classes("com.astrovm.crosstune.MediaBrowserWaker*")
                // A music app's shuffle and repeat are told through its own session, which needs a phone, where it's checked.
                classes("com.astrovm.crosstune.SessionModes*")
                // Hearing words runs whisper.cpp's native library, which unit tests don't load; it's
                // checked on a phone. What it hears is parsed, and lined up, in tested code.
                classes("com.astrovm.crosstune.NativeWhisper*")
                // Capturing what music apps play needs Android's projection, given only on a phone,
                // where it's checked. Which sound is heard, and when it's silent, is tested.
                classes("com.astrovm.crosstune.PlaybackCapture*", "com.astrovm.crosstune.Projections*", "com.astrovm.crosstune.CaptureAsk*", "com.astrovm.crosstune.CaptureService*")
            }
        }
        variant("debug") {
            if (koverOfJobs != null) additionalBinaryReports.addAll(koverOfJobs)
            verify {
                rule {
                    minBound(100)
                }
                // Not every branch is worth a test, so this only keeps the share from falling.
                rule("Branches") {
                    minBound(88, CoverageUnit.BRANCH)
                }
            }
        }
    }
}

dependencies {
    val composeBom = platform("androidx.compose:compose-bom:2026.12.00")
    implementation(composeBom)
    testImplementation(composeBom)
    androidTestImplementation(composeBom)

    implementation("androidx.core:core-ktx:1.20.0")
    implementation("androidx.lifecycle:lifecycle-runtime-ktx:2.11.1")
    implementation("androidx.lifecycle:lifecycle-viewmodel-ktx:2.11.1")
    implementation("org.jetbrains.kotlinx:kotlinx-coroutines-android:1.11.0")
    implementation("androidx.activity:activity-compose:1.13.1")

    implementation("androidx.compose.ui:ui")
    implementation("androidx.compose.ui:ui-graphics")
    implementation("androidx.compose.ui:ui-tooling-preview")
    implementation("androidx.compose.material3:material3")
    // Songs up next dragged into another order, scrolling the list on as they near its edge.
    implementation("sh.calvin.reorderable:reorderable:3.1.0")

    // The home screen widget, in the app's own Material You style.
    implementation("androidx.glance:glance-appwidget:1.2.0")
    implementation("androidx.glance:glance-material3:1.2.0")

    // Reads Japanese lyrics' kanji, for the kana over them; its dictionary is in the jar, so it works offline.
    implementation("com.atilika.kuromoji:kuromoji-ipadic:0.9.0")
    // UniDic, which knows far more kanji. Its dictionary, 150 MB, is left out of the app and fetched
    // when it's first needed; tests read it from the jar.
    implementation("com.atilika.kuromoji:kuromoji-unidic:0.9.0")

    // Sets everything up in one tap for people who run Shizuku, which can do what otherwise only the user can.
    implementation("dev.rikka.shizuku:api:13.1.5")
    implementation("dev.rikka.shizuku:provider:13.1.5")

    // A music app's shuffle, which Android's own media sessions have no word for; most apps' sessions
    // are the support library's, which has, and Media3 speaks it.
    implementation("androidx.media3:media3-session:1.11.2")
    // Media3's own is older, with a known flaw (GHSA-xxph-c9ww-hj94).
    implementation("com.google.guava:guava:33.7.2-jre")

    implementation("com.squareup.okhttp3:okhttp:5.5.1")
    implementation("com.squareup.okhttp3:okhttp-coroutines:5.5.1")
    // Installs the baseline profile on first launch when the app store didn't, e.g. F-Droid or a GitHub APK.
    implementation("androidx.profileinstaller:profileinstaller:1.4.1")
    baselineProfile(project(":baselineprofile"))

    testImplementation("junit:junit:4.13.2")
    testImplementation("org.jetbrains.kotlinx:kotlinx-coroutines-test:1.11.0")
    testImplementation("org.robolectric:robolectric:4.18.1")
    testImplementation("androidx.test:core:1.7.0")
    testImplementation("androidx.compose.ui:ui-test-junit4")
    // Compose's tests already run on it; ComposeIdleLimit sets how long they wait for the screen to settle.
    testImplementation("androidx.test.espresso:espresso-core:3.7.0")
    testImplementation("androidx.glance:glance-appwidget-testing:1.2.0")
    // Glance draws a placed widget through WorkManager, so a test that places one starts it, as Glance's version of it.
    testImplementation("androidx.work:work-testing:2.12.0")

    pitest(project(":pitest-changed-lines"))

    debugImplementation("androidx.compose.ui:ui-tooling")
    debugImplementation("androidx.compose.ui:ui-test-manifest")
}

// Everything CI verifies, so `./gradlew :app:ci` locally runs exactly what the CI job does.
tasks.register("ci") {
    group = "verification"
    description = "Unit tests with the 100% line and 88% branch coverage gates, the notices check, lint, detekt, and the debug and minified release APKs."
    dependsOn(
        "testDebugUnitTest",
        "checkTestForks",
        "growthTests",
        "notices",
        ":pitest-changed-lines:test",
        "koverLogDebug",
        "koverXmlReportDebug",
        "koverVerifyDebug",
        "lintDebug",
        "detekt",
        "assembleDebug",
        "assembleRelease"
    )
}

// Kover doesn't hook its gate into `check`, so without this a local check passes below 100%.
tasks.named("check") {
    dependsOn("koverVerifyDebug", "detekt")
}

// detekt keeps new logic from tangling: a function with too many paths, a condition with too many
// parts, blocks nested too deep. It runs on its own classpath, apart from the Kotlin the app builds with.
val detektCli = configurations.create("detektCli")
dependencies {
    detektCli("io.gitlab.arturbosch.detekt:detekt-cli:1.23.8")
}
tasks.register<JavaExec>("detekt") {
    group = "verification"
    description = "Checks the app's code for tangled logic, past what config/detekt/baseline.xml already lists."
    val sources = layout.projectDirectory.dir("src/main/java")
    val config = rootProject.layout.projectDirectory.file("config/detekt/detekt.yml")
    val baseline = rootProject.layout.projectDirectory.file("config/detekt/baseline.xml")
    val report = layout.buildDirectory.file("reports/detekt/detekt.txt")
    inputs.dir(sources).withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.files(config, baseline).withPathSensitivity(PathSensitivity.RELATIVE)
    outputs.file(report)
    classpath = detektCli
    mainClass.set("io.gitlab.arturbosch.detekt.cli.Main")
    // The Kotlin compiler inside detekt reads memory the old way, which Java 24 and up warn about.
    jvmArgs("--sun-misc-unsafe-memory-access=allow")
    args(
        "--input", sources.asFile.path,
        "--config", config.asFile.path,
        "--baseline", baseline.asFile.path,
        "--report", "txt:" + report.get().asFile.path,
    )
}

// No null assertion in the app's code or its tests. NoUnsafeCallsTest reads every source folder as text, so it
// needs no types resolved to find one, as detekt's rule for it did. Nor a media session read but through
// SessionReads: SessionReadsOnlyTest reads the compiled app, where the compiler resolved each call's type.
val noUnsafeCalls = tasks.register<Test>("noUnsafeCalls") {
    group = "verification"
    description = "Checks source for null assertions, and the app for media sessions read outside SessionReads, where detekt cannot resolve the type."
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    filter.includeTestsMatching("com.astrovm.crosstune.NoUnsafeCallsTest")
    filter.includeTestsMatching("com.astrovm.crosstune.SessionReadsOnlyTest")
    inputs.files(fileTree("src") { include("**/*.kt", "**/*.java") }).withPathSensitivity(PathSensitivity.RELATIVE)
}
tasks.named("detekt") { dependsOn(noUnsafeCalls) }

// The store's screenshots and the site's clips, drawn on this computer frame by frame: one test
// class per language, side by side. scripts/shots/shots.py runs it, with the visuals drawn ahead.
val shots = tasks.register<Test>("shots") {
    group = "documentation"
    description = "Draws the store screenshots and the site's clips in every language. Run scripts/shots/shots.py instead."
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    filter.includeTestsMatching("com.astrovm.crosstune.shots.*")
    systemProperty("shots.out", layout.buildDirectory.dir("shots").get().asFile.path)
    systemProperty("shots.visuals", providers.gradleProperty("shotsVisuals").getOrElse(rootProject.file("build/shots-visuals").path))
    outputs.upToDateWhen { false }
}

// The app's lookups on the songs people play most, against the real services, a report per song.
// scripts/songcheck/songcheck.py runs it, with the songs and their previews fetched ahead.
val songcheckTest = providers.gradleProperty("songcheckTest").orElse("com.astrovm.crosstune.songcheck.SongCheck")
val songCheck = tasks.register<Test>("songCheck") {
    group = "verification"
    description = "Checks lyrics, timing, chords, readings and translations on the top songs. Run scripts/songcheck/songcheck.py instead."
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    filter.includeTestsMatching(songcheckTest.get())
    systemProperty("songcheck.dir", providers.gradleProperty("songcheckDir").getOrElse(rootProject.file("build/songcheck").path))
    // Where ReadingsAudit writes the readings: scripts/readingsaudit/readingsaudit.py names a new folder for each run.
    providers.gradleProperty("readingsauditOut").orNull?.let { systemProperty("readingsaudit.out", it) }
    providers.gradleProperty("liveDryRun").orNull?.let { systemProperty("live.dryRun", it) }
    testLogging.showStandardStreams = true
    outputs.upToDateWhen { false }
}

// The census of the app's mutants (ExcludedLinesTest, in tools/pitest-changed-lines) reads the classes the Kotlin compiler
// leaves. They're the app's code only if the compile ran on what it reads now and nothing changed them since. So the compile
// itself notes a hash of all it read, each file by its path and bytes and the settings that change what it writes (the
// compiler's flags, its plugins' options, the JDK's version), and a hash of the classes it wrote. kotlinInputsNow hashes
// what it would read now, without compiling. A compile left out (-x), or taken as up to date when it wasn't, leaves an
// older note, which the census then fails on. The compile makes each of its outputs a folder before it runs, so its note
// is a file in one. What runs as the tasks run holds only files, file lists and lazy values, and the hashing lives in an
// object, so the configuration cache can store them.
object CompileNote {
    fun inputs(files: Set<File>, root: File, settings: String): String {
        val digest = MessageDigest.getInstance("SHA-256")
        // Files in the checkout by their path in it, so a copy of the checkout reads the same; the rest, as the Gradle
        // cache's jars, by name, as their path there differs from one machine to another.
        files.flatMap { if (it.isDirectory) it.walk().filter(File::isFile).toList() else listOf(it) }.filter(File::isFile)
            .map { (if (it.startsWith(root)) it.relativeTo(root).invariantSeparatorsPath else it.name) to it }
            .sortedWith(compareBy({ it.first }, { it.second.path })).forEach { (name, file) -> add(digest, name, file) }
        digest.update(settings.toByteArray())
        return HexFormat.of().formatHex(digest.digest())
    }

    // Each file under [dir] by its path in it and its bytes, as ExcludedLinesTest.treeHash reads them again.
    fun tree(dir: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        dir.walk().filter(File::isFile).map { it.relativeTo(dir).invariantSeparatorsPath to it }.sortedBy { it.first }
            .forEach { (name, file) -> add(digest, name, file) }
        return HexFormat.of().formatHex(digest.digest())
    }

    private fun add(digest: MessageDigest, name: String, file: File) {
        digest.update(name.toByteArray())
        digest.update(0)
        digest.update(file.readBytes())
        digest.update(0)
    }

    // The compile's settings that change the classes it writes, one a line, an unset one empty.
    fun settings(task: org.jetbrains.kotlin.gradle.tasks.KotlinCompile): Provider<String> {
        val options = task.compilerOptions
        // Compose gives the stability file's absolute path. The build cache can restore this note
        // in another checkout, so name files here as inputs() does. It still hashes their contents.
        val checkout = task.project.rootDir.path + File.separator
        val parts: List<Provider<String>> = listOf(
            options.freeCompilerArgs.map { "freeCompilerArgs=$it" },
            options.optIn.map { "optIn=$it" },
            options.jvmTarget.map { "jvmTarget=$it" },
            options.jvmDefault.map { "jvmDefault=$it" },
            options.languageVersion.map { "languageVersion=$it" },
            options.apiVersion.map { "apiVersion=$it" },
            options.javaParameters.map { "javaParameters=$it" },
            options.progressiveMode.map { "progressiveMode=$it" },
            options.moduleName.map { "moduleName=$it" },
            task.kotlinJavaToolchain.javaVersion.map { "jdk=$it" },
            task.pluginOptions.map { configs ->
                "plugins=" + configs.flatMap { config ->
                    config.allOptions().flatMap { (plugin, options) ->
                        options.map { "$plugin:${it.key}=${it.value.removePrefix(checkout)}" }
                    }
                }.sorted()
            },
        )
        return parts.map { it.orElse("") }.reduce { all, part -> all.zip(part) { a, b -> "$a\n$b" } }
    }
}

val kotlinCompiled = layout.buildDirectory.dir("crosstune/kotlin-compiled")
val kotlinInputsNowFile = layout.buildDirectory.file("crosstune/kotlin-inputs-now.txt")

tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().matching { it.name == "compileDebugKotlin" }.configureEach {
    outputs.dir(kotlinCompiled).withPropertyName("crosstuneCompiled")
    val note = kotlinCompiled.get().file("note.txt").asFile
    val classes = destinationDirectory
    val read = inputs.files
    val settings = CompileNote.settings(this)
    val checkout = rootDir
    doLast {
        note.parentFile.mkdirs()
        note.writeText("inputs ${CompileNote.inputs(read.files, checkout, settings.get())}\nclasses ${CompileNote.tree(classes.get().asFile)}\n")
    }
}

tasks.register("kotlinInputsNow") {
    val compile = tasks.withType<org.jetbrains.kotlin.gradle.tasks.KotlinCompile>().getByName("compileDebugKotlin")
    // What makes the files the compile reads, as resources' R classes, runs first; the compile itself doesn't.
    val read = compile.inputs.files
    inputs.files(read).withPropertyName("read")
    val settings = CompileNote.settings(compile)
    val checkout = rootDir
    val now = kotlinInputsNowFile.get().asFile
    outputs.file(now)
    outputs.upToDateWhen { false }
    doLast {
        now.parentFile.mkdirs()
        now.writeText(CompileNote.inputs(read.files, checkout, settings.get()) + "\n")
    }
}

// Robolectric's Android runtimes, one for each SDK level the tests run on, fetched by Gradle and kept
// with its caches, rather than by Robolectric as the tests run: on CI, a test process once read one
// before it was all there, and so ran on Android's empty stubs instead. One configuration each, as
// Gradle would otherwise keep only the newest of one library's versions.
val robolectricRuntimes = files(
    listOf("8.0.0_r4-robolectric-r1-i7", "9-robolectric-4913185-2-i7", "10-robolectric-5803371-i7", "11-robolectric-6757853-i7", "12-robolectric-7732740-i7", "12.1-robolectric-8229987-i7", "13-robolectric-9030017-i7", "14-robolectric-10818077-i7", "16-robolectric-13921718-2-i7").map {
        configurations.detachedConfiguration(dependencies.create("org.robolectric:android-all-instrumented:$it")).apply { isTransitive = false }
    }
)

// Where each runtime is, for Robolectric to read; one it isn't told of fails the tests, not fetched.
val robolectricDeps = tasks.register("robolectricDeps") {
    val runtimes = robolectricRuntimes
    val out = layout.buildDirectory.file("robolectric-deps.properties")
    inputs.files(runtimes)
    outputs.file(out)
    doLast {
        // Keyed by each one's coordinates, their colons escaped, as a properties file reads one as "=".
        out.get().asFile.writeText(runtimes.files.sortedBy { it.name }.joinToString("") {
            "org.robolectric\\:android-all-instrumented\\:${it.name.removePrefix("android-all-instrumented-").removeSuffix(".jar")}=${it.absolutePath}\n"
        })
    }
}

// The cache writer fetches PIT's own runtime without running mutations.
tasks.register("cachePitestDependencies") {
    inputs.files(configurations.named("pitest"))
    doLast { logger.lifecycle("PIT dependencies are ready") }
}

// What the release APK is built from, for the notices task: a line per library, "maven group:module",
// with "maven group:module!path" for each licence or notice file it carries, and "file path" for each
// file the app depends on outside Maven. The notices task fails when one has no notice in Settings →
// About → Licenses, so a new library, or one a new version brings in, gets one.
val releaseLibraries = tasks.register("releaseLibraries") {
    val runtime = configurations.named("releaseRuntimeClasspath")
    val libraries = runtime.flatMap { it.incoming.resolutionResult.rootComponent }.map { root ->
        val seen = mutableSetOf<ResolvedComponentResult>()
        fun walk(component: ResolvedComponentResult) {
            if (seen.add(component)) component.dependencies.filterIsInstance<ResolvedDependencyResult>().forEach { walk(it.selected) }
        }
        walk(root)
        seen.mapNotNull { it.id as? ModuleComponentIdentifier }.map { "${it.group}:${it.module}" }.distinct()
    }
    // Each library's Java resources, which the APK packs as they are, licence and notice files too.
    val resources = runtime.flatMap { configuration ->
        configuration.incoming.artifactView {
            attributes { attribute(Attribute.of("artifactType", String::class.java), "android-java-res") }
        }.artifacts.resolvedArtifacts
    }.map { artifacts ->
        artifacts.mapNotNull { artifact -> (artifact.id.componentIdentifier as? ModuleComponentIdentifier)?.let { "${it.group}:${it.module}" to artifact.file } }
    }
    val root = rootDir
    val files = runtime.map { configuration ->
        configuration.allDependencies.withType<FileCollectionDependency>().flatMap { it.files.files }.map { "file " + it.relativeTo(root).invariantSeparatorsPath }
    }
    val out = layout.buildDirectory.file("notices/release-libraries.txt")
    inputs.property("libraries", libraries)
    inputs.property("files", files)
    inputs.files(resources.map { list -> list.map { it.second } })
    outputs.file(out)
    doLast {
        val notice = Regex("(?i)(^|/)(notice|license|licence|copying|authors|contributors|third[-_]?party)[^/]*$")
        val carried = resources.get().flatMap<Pair<String, File>, String> { (library, file) ->
            val names = when {
                file.isDirectory -> file.walkTopDown().filter { it.isFile }.map { it.relativeTo(file).invariantSeparatorsPath }.toList()
                file.isFile -> ZipFile(file).use { zip -> zip.entries().toList().filterNot { it.isDirectory }.map { it.name } }
                else -> emptyList<String>()
            }
            names.filter { notice.containsMatchIn(it) }.map { "maven $library!$it" }
        }
        val lines = libraries.get().map { "maven $it" } + carried + files.get()
        out.get().asFile.writeText(lines.distinct().sorted().joinToString("") { "$it\n" })
    }
}

// The notices check: every library, submodule, compiled source, bundled file and download in the
// release APK has a notice in Settings → About → Licenses, and each licence text is the one copied
// from its source. It reads the release build's native compile logs, so it builds those first.
val notices = tasks.register<Test>("notices") {
    group = "verification"
    description = "Fails on anything in the release APK with no notice in Settings → About → Licenses."
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    filter.includeTestsMatching("com.astrovm.crosstune.notices.*")
    dependsOn("mergeReleaseNativeLibs", releaseLibraries)
    systemProperty("notices.libraries", layout.buildDirectory.file("notices/release-libraries.txt").get().asFile.path)
    systemProperty("notices.cxx", layout.projectDirectory.dir(".cxx/RelWithDebInfo").asFile.path)
    inputs.dir(rootProject.layout.projectDirectory.dir("app/src/main"))
    outputs.upToDateWhen { false }
}

// The tests that judge how reading grows (Growth.kt), by the work it counts. The work-count agent counts it, with the JVM
// held to its first compiler, many times slower: so only this task counts, in a JVM of its own. Elsewhere, as in the
// unit tests Kover counts, Growth reads each text once, shorter, and judges nothing, so what they run still counts.
val countedTests = listOf("GrowthTest", "LongPagesTest", "LongSheetsTest", "LongTitlesTest").map { "com.astrovm.crosstune.$it" }
// The agent's jar with what it needs (ASM), and the jar with its Work class alone, which the boot class loader holds.
val workCount: Configuration = configurations.create("workCount") {
    isCanBeConsumed = false
}
val workCountWork: Configuration = configurations.create("workCountWork") {
    isCanBeConsumed = false
    isTransitive = false
}
dependencies {
    workCount(project(":work-count"))
    workCountWork(project(":work-count", "work"))
}
/** The `--tests` patterns the command line asks of each task, by the task's name. */
val askedTests: Map<String, List<String>> = buildMap<String, MutableList<String>> {
    var task = ""
    val args = gradle.startParameter.taskRequests.flatMap { it.args }
    args.forEachIndexed { i, arg ->
        when {
            arg == "--tests" -> args.getOrNull(i + 1)?.let { getOrPut(task) { mutableListOf() } += it }
            arg.startsWith("--tests=") -> getOrPut(task) { mutableListOf() } += arg.removePrefix("--tests=")
            !arg.startsWith("-") && args.getOrNull(i - 1) != "--tests" -> task = arg.substringAfterLast(':')
        }
    }
}
tasks.register<Test>("growthTests") {
    group = "verification"
    description = "The tests that judge how reading grows, by the work the work-count agent counts."
    val unitTests = tasks.named<Test>("testDebugUnitTest").get()
    testClassesDirs = unitTests.testClassesDirs
    classpath = unitTests.classpath
    countedTests.forEach { filter.includeTestsMatching(it) }
    val agent = workCount.incoming.artifactView { componentFilter { it is ProjectComponentIdentifier } }.files
    val writer = workCount.incoming.artifactView { componentFilter { it !is ProjectComponentIdentifier } }.files
    val work = workCountWork.incoming.files
    inputs.files(workCount, workCountWork).withPropertyName("workCount")
    // The jar with Work joins the boot class path, so the JDK's classes can count, and the JVM can share only the boot
    // loader's classes from its archive then, with a warning. The agent rewrites the JDK's classes it counts anyway, so
    // the archive would save little: it's off. The flags after it are why a count is the same interpreted and compiled
    // (Agent.java).
    jvmArgumentProviders += CommandLineArgumentProvider {
        val jars = (listOf(work.singleFile) + writer.files).joinToString(File.pathSeparator) { it.path }
        listOf("-javaagent:${agent.singleFile.path}=$jars", "-Xshare:off", "-XX:TieredStopAtLevel=1", "-XX:+UnlockDiagnosticVMOptions", "-XX:-UseVectorizedMismatchIntrinsic", "-XX:-UseCRC32CIntrinsics")
    }
}

// Robolectric's Android 16 runtime reaches into JDK internals, its native graphics load a library,
// and DataStore's protobuf reads memory through sun.misc.Unsafe; the JDK warns of the last two otherwise.
val robolectricJvmArgs = listOf(
    "--add-opens=java.base/jdk.internal.access=ALL-UNNAMED",
    "--add-opens=java.base/java.io=ALL-UNNAMED",
    "--enable-native-access=ALL-UNNAMED",
    "--sun-misc-unsafe-memory-access=allow",
)

object TestForks {
    // With Kotlin in process, the daemon still held 6.5 GB after :app:ci. The next two test JVMs
    // needed another 4.9 and 2.7 GB. Leave room for native allocations and the file cache too.
    fun count(name: String, memory: Long, processors: Int): Int = when {
        name == "growthTests" || processors < 4 -> 1
        memory >= (18L shl 30) -> 3
        memory >= (15L shl 30) -> 2
        else -> 1
    }
}

// The same checkout can run in a smaller box next time. Gradle checks the value again before
// reusing the configuration cache, even when the task and command line stayed the same.
abstract class TestForkLimit : ValueSource<Int, TestForkLimit.Parameters> {
    interface Parameters : ValueSourceParameters {
        val taskName: Property<String>
    }

    override fun obtain(): Int {
        val memory = (ManagementFactory.getOperatingSystemMXBean() as com.sun.management.OperatingSystemMXBean).totalMemorySize
        return TestForks.count(parameters.taskName.get(), memory, Runtime.getRuntime().availableProcessors())
    }
}

tasks.register("checkTestForks") {
    group = "verification"
    description = "Check how many Android test processes fit alongside Gradle on small machines and CI."
    doLast {
        val gib = 1L shl 30
        fun forks(bytes: Long, cpus: Int = 4) = TestForks.count("testDebugUnitTest", bytes, cpus)
        check(forks(13_674L shl 20) == 1) // The cloud session in Issue #1460.
        check(forks(15 * gib - 1) == 1)
        check(forks(15 * gib) == 2)
        check(forks(16 * gib) == 2)
        check(forks(18 * gib - 1) == 2)
        check(forks(18 * gib) == 3)
        check(forks(24 * gib) == 3)
        check(forks(18 * gib, cpus = 3) == 1)
        check(TestForks.count("growthTests", 18 * gib, 4) == 1)
    }
}

tasks.withType<Test>().configureEach {
    System.getProperty("user.timezone")?.let { systemProperty("user.timezone", it) }
    if (name != "shots") filter.excludeTestsMatching("com.astrovm.crosstune.shots.*")
    if (name != "songCheck") filter.excludeTestsMatching("com.astrovm.crosstune.songcheck.*")
    if (name != "notices") filter.excludeTestsMatching("com.astrovm.crosstune.notices.*")
    // Notices runs no app code. The JMdict table uses only the Japanese reader, which needs no Android APIs.
    val jmdict = name == songCheck.name && songcheckTest.get() == "com.astrovm.crosstune.songcheck.JmdictReadings"
    if (name != "notices" && !jmdict) dependsOn(robolectricDeps)
    systemProperty("robolectric-deps.properties", layout.buildDirectory.file("robolectric-deps.properties").get().asFile.path)
    // Robolectric loads a full Android runtime per SDK level the tests use.
    maxHeapSize = "3g"
    val testTask = name
    maxParallelForks = providers.of(TestForkLimit::class) { parameters.taskName.set(testTask) }.get()
    // GrowthTest checks the counting itself, so it runs only where the work is counted.
    if (name != "growthTests") filter.excludeTestsMatching("com.astrovm.crosstune.GrowthTest")
    // A counted test asked for with --tests here passes without its growth judged: say where it is judged. Which ran is
    // read from this run's results, which Gradle empties when the task starts, so it's the classes the filter chose.
    if (name != "growthTests" && askedTests[name].orEmpty().isNotEmpty()) {
        val results = reports.junitXml.outputLocation.get().asFile
        // A copy: the script's own value would take the script into the configuration cache.
        val counted = countedTests.toList()
        doLast {
            val ran = counted.filter { File(results, "TEST-$it.xml").isFile }.map { it.substringAfterLast('.') }
            if (ran.isNotEmpty()) {
                logger.lifecycle("${ran.joinToString()}: each text is read once here, shorter, and no growth is judged. Run :app:growthTests to judge it.")
            }
        }
    }
    // Each task's growths (Growth.kt) go to a file of its own, emptied when it starts, so one run's stand alone.
    val growthLog = layout.buildDirectory.file("growth/$name.tsv").get().asFile
    systemProperty("crosstune.growthLog", growthLog.path)
    doFirst { growthLog.delete() }
    jvmArgs(robolectricJvmArgs)
    // MatcherCasesTest runs a sample of its matrix and made-up searches, as all of them take minutes: all of them with
    // -PmatcherFull, and only the matrix's songs -PmatcherSongs names, so what main opens can be written in parts.
    if (providers.gradleProperty("matcherFull").isPresent) systemProperty("crosstune.matcherFull", "true")
    // The fuzzes that take most of a minute read one case in 20 (Fuzz.kt): each case with -PfuzzFull.
    if (providers.gradleProperty("fuzzFull").isPresent) systemProperty("crosstune.fuzzFull", "true")
    providers.gradleProperty("matcherSongs").orNull?.let { systemProperty("crosstune.matcherSongs", it) }
    testLogging {
        events("failed")
        exceptionFormat = org.gradle.api.tasks.testing.logging.TestExceptionFormat.FULL
    }
    // Tests read these: without being told, Gradle takes a run from before they changed for theirs.
    if (name == "testDebugUnitTest") {
        val repo = rootProject.layout.projectDirectory
        val read = listOf("README.md", "CREDITS.md", "report/worker.js", "scripts/syncreplay/songs.tsv").map(repo::file)
        val pages = repo.dir("docs").asFileTree.matching { include("**/privacy/index.html") }
        val listings = repo.dir("fastlane/metadata/android").asFileTree.matching { include("*/*.txt") }
        val tables = layout.projectDirectory.dir("src/test/regextable")
        inputs.files(read, pages, listings, tables, repo.dir("core/tests/answers")).withPathSensitivity(PathSensitivity.RELATIVE)
            .withPropertyName("readByTests")
    }
    // A thread that dies on an exception fails no test: a fake server's handler that throws on a request it
    // didn't expect looks to the app like the network failing, and the test passes on without checking what it means to.
    val threadsDied = mutableSetOf<String>()
    addTestOutputListener { test, output ->
        val who = "${test.className}.${test.name}"
        if (output.message.contains("Exception in thread \"")) threadsDied += who
        // Said as it happens, with its stack: runTest reports a coroutine that leaked its exception in the next
        // test it starts, and a failed test hides this output from the log, so only this names the one that leaked.
        if (who in threadsDied) logger.lifecycle("$who: ${output.message.trimEnd()}")
    }
    doLast {
        if (threadsDied.isNotEmpty()) throw GradleException("A thread died on an exception during ${threadsDied.sorted().joinToString()}")
    }
}

// The classes CI's other test jobs run, one a line, in the file -PskipTests names (scripts/test-shards/shards.py). They're
// left out by their files, before Gradle deals the classes to its test processes, which the jobs are split evenly by.
// A class the file doesn't name runs, so one the script misses runs in every job, not in none, and fails its check.
providers.gradleProperty("skipTests").orNull?.let { file ->
    val others = rootProject.file(file).readLines().filter { it.isNotEmpty() }.map { it.replace('.', '/') + ".class" }
    tasks.withType<Test>().matching { it.name == "testDebugUnitTest" }.configureEach { exclude(others) }
}

pitest {
    pitestVersion.set(providers.gradleProperty("pitest.version"))
    targetClasses.set(providers.gradleProperty("mutateClasses").map { it.split(",") }.orElse(listOf("com.astrovm.crosstune.*")))
    providers.gradleProperty("mutateTests").orNull?.let { targetTests.set(it.split(",")) }
    // The plugin adds each kept mutant's Compose shape to labels[...], which scripts/mutants-part/mutants_part.py
    // reads to say what would kill the ones that live.
    val shapes = layout.buildDirectory.file("mutants/shapes.tsv").get().asFile.path
    providers.gradleProperty("mutateLines").orNull?.let { features.set(listOf("+CHANGED(file[$it] labels[$shapes])")) }
    // The store's screenshots aren't tests of what the app does, and take long to draw; the song check asks real services;
    // the notices check reads the build, not the app. The counted tests run as in the unit tests: each text read once,
    // shorter, and nothing judged, as only the work-count agent counts. LongTitlesTest reads thousands
    // of titles even so, and each change it covers would wait for it: the steps CutTitleTest counts catch a reading
    // that's no longer in step with a title's length.
    excludedTestClasses.set(
        listOf("com.astrovm.crosstune.shots.*", "com.astrovm.crosstune.songcheck.*", "com.astrovm.crosstune.notices.*", "com.astrovm.crosstune.LongTitlesTest", "com.astrovm.crosstune.GrowthTest"),
    )
    threads.set(2)
    // A fresh test process takes some seconds to start Robolectric, more than PIT allows a test by default.
    timeoutConstInMillis.set(30_000)
    outputFormats.set(listOf("XML", "HTML"))
    timestampedReports.set(false)
    verbose.set(providers.gradleProperty("mutateVerbose").map { it.toBoolean() }.orElse(false))
    // A weekly part runs every test before it changes anything, and one that fails then, once in a while on a slow
    // runner, stopped the whole part (Issue #1676). There PIT leaves that test out and goes on, and the part names it
    // (FailingTests, in tools/pitest-changed-lines), as what only it catches then reads as lived.
    skipFailingTests.set(providers.gradleProperty("mutateSkipFailing").map { it.toBoolean() }.orElse(false))
    // The process collecting coverage indexes the Android classpath and keeps the coverage of
    // the whole suite, even when only one part is mutated. Its heap is separate from the test JVMs.
    // Once the tests have run, the collector waits for the workers. Let G1 give back the space
    // used to build the index while it waits. On Linux also return free native pages after each
    // Android runtime is discarded. The two workers share the runner with the collector and Gradle.
    val trimPages = if (providers.systemProperty("os.name").get() == "Linux") listOf("-XX:TrimNativeHeapInterval=5000") else emptyList()
    // PIT keeps a sorted set of covering tests for each block and line until the run ends.
    // On JDK 25 compact headers cut each entry from 40 to 32 bytes, saving 0.5 GB on a large run.
    val compactHeaders = if (JavaVersion.current().isCompatibleWith(JavaVersion.VERSION_25)) {
        listOf("-XX:+UseCompactObjectHeaders")
    } else {
        emptyList()
    }
    mainProcessJvmArgs.set(
        trimPages + compactHeaders + listOf("-Xmx5g", "-XX:G1PeriodicGCInterval=20000", "-XX:MinHeapFreeRatio=12", "-XX:MaxHeapFreeRatio=22"),
    )
    // Each mutant's tests run on Robolectric, with the Android runtimes the test task is told of.
    // Each mutant's classes are loaded again, and their adapters and stubs fill the JIT's small code
    // heap for them long before the Java heap fills, which PIT reports as a MEMORY_ERROR. One code
    // cache, unsplit, gives them the room. The workers discard those classes as soon as they have
    // tried the tests. Stop after the first compiler tier so they spend less time optimizing them.
    // MatcherCasesTest's matrix and made-up searches take over a minute for each change that lives, so here only its
    // fixed cases run: the matcher job in CI runs all of them whenever the matcher or what it calls changes.
    // The fuzz tests read a few titles there, not thousands (Fuzz.kt).
    jvmArgs.set(
        robolectricJvmArgs + trimPages + listOf(
            "-Dcrosstune.mutationRun=true", "-Xmx3g", "-XX:TieredStopAtLevel=1", "-XX:-SegmentedCodeCache", "-XX:ReservedCodeCacheSize=512m",
            "-Drobolectric-deps.properties=" + layout.buildDirectory.file("robolectric-deps.properties").get().asFile.path,
        ),
    )
}

// After the plugin's own setup, which gives the tests only what they compile against.
afterEvaluate {
    tasks.withType<pl.droidsonroids.gradle.pitest.PitestTask>().configureEach {
        providers.gradleProperty("mutateLines").orNull?.let {
            inputs.file(it).withPathSensitivity(PathSensitivity.NONE)
            // The Compose shapes are part of what a run gives: a run the build cache gives back brings them too.
            // The plugin adds to the file, so each run starts it empty.
            val shapes = layout.buildDirectory.file("mutants/shapes.tsv")
            outputs.file(shapes).withPropertyName("composeShapes")
            doFirst { shapes.get().asFile.delete() }
        }
        dependsOn(robolectricDeps)
        // What the unit tests run with, like the app's resources, which Robolectric reads. The app's own
        // classes come from the folders PIT mutates, not the jar the tests get, or PIT finds nothing to mutate.
        // Their classpath alone, which needs what builds it: through the task's provider it needed the task,
        // and every unit test ran before PIT started, 12 minutes in CI.
        additionalClasspath.setFrom(
            mutableCodePaths,
            tasks.named<Test>("testDebugUnitTest").get().classpath.filter { "runtime_app_classes_jar" !in it.path },
        )
    }
}

// The plugin adds the old libraries Android once shipped, for tests run against android.jar. Ours run on
// Robolectric with the classpath above, so they're never used, and they set off security alerts.
configurations.matching { it.name == "pitestTestCompile" }.configureEach { withDependencies { clear() } }
