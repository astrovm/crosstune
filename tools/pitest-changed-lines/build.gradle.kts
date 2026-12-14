// A PIT plugin that keeps only the mutants on the lines a branch changed: scripts/mutants.py
// lists them, so a run takes minutes rather than the hours the whole app would. It leaves out what
// Kotlin and Compose add to the app's code too, which no test of the app can tell apart, and names
// the shape of what Compose adds that a test can (ComposeShape). Another plugin finds the tests
// PIT's JUnit 4 finder misses, each case of a parameterized Robolectric test.
plugins {
    `java-library`
}

// The PIT the app runs (gradle.properties).
val pitest = providers.gradleProperty("pitest.version").get()

dependencies {
    compileOnly("org.pitest:pitest-entry:$pitest")
    // PIT brings ASM, which it reads classes with.
    compileOnly("org.ow2.asm:asm-analysis:9.11.1")
    // The JUnit 4 the app's tests run on, which finding them reads.
    compileOnly("junit:junit:4.13.2")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.ow2.asm:asm-analysis:9.11.1")
    // The filter itself is tested as PIT runs it, on mutations of a class built here.
    testImplementation("org.pitest:pitest-entry:$pitest")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

abstract class RootBuildArgument : CommandLineArgumentProvider {
    @get:InputFile
    @get:PathSensitive(PathSensitivity.NONE)
    abstract val rootBuild: RegularFileProperty

    override fun asArguments() = listOf("-Dcrosstune.rootBuild=${rootBuild.get().asFile.absolutePath}")
}

val appSources = rootProject.layout.projectDirectory.dir("app/src/main/java/com/astrovm/crosstune")
val appClasses = rootProject.layout.projectDirectory.dir("app/build/intermediates/built_in_kotlinc/playDebug/compilePlayDebugKotlin/classes")

// The exclusions that name a line are checked against the app's code on that line, so a line that moved fails here; and
// against every mutant PIT makes of the app as built, so a rule that matches code outside its lines fails too.
tasks.test {
    // The classes NestedTestsPluginTest finds tests in are what it reads, not tests to run on their own.
    exclude("**/NestedTestsPluginTest$*")
    // ComposeShapesTest checks its compiled sample against the Kotlin the app builds with, named here.
    // Pass it via a path-insensitive CommandLineArgumentProvider so the checkout path stays out of the cache key.
    jvmArgumentProviders.add(objects.newInstance<RootBuildArgument>().apply {
        rootBuild.set(rootProject.layout.projectDirectory.file("build.gradle.kts"))
    })
    inputs.dir(appSources).withPropertyName("appSources").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("appSources", appSources.asFile.path)
    inputs.dir(appClasses).withPropertyName("appClasses").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("appClasses", appClasses.asFile.path)
    // The census reads the classes as the compile left them: its note of what it read and wrote, and what it would read
    // now (app/build.gradle.kts), tell classes left from other code, as with the compile left out, from the app's own.
    dependsOn(":app:compilePlayDebugKotlin", ":app:kotlinInputsNow")
    val compiled = rootProject.layout.projectDirectory.file("app/build/crosstune/kotlin-compiled/note.txt")
    val now = rootProject.layout.projectDirectory.file("app/build/crosstune/kotlin-inputs-now.txt")
    inputs.files(compiled, now).withPropertyName("appCompile")
    systemProperty("appCompiled", compiled.asFile.path)
    systemProperty("appInputsNow", now.asFile.path)
}
