import java.security.MessageDigest
import java.util.HexFormat

// A PIT plugin that keeps only the mutants on the lines a branch changed: scripts/mutants.py
// lists them, so a run takes minutes rather than the hours the whole app would. It leaves out what
// Kotlin and Compose add to the app's code too, which no test of the app can tell apart.
plugins {
    `java-library`
}

// The PIT the app runs (gradle.properties).
val pitest = providers.gradleProperty("pitest.version").get()

dependencies {
    compileOnly("org.pitest:pitest-entry:$pitest")
    // PIT brings ASM, which it reads classes with.
    compileOnly("org.ow2.asm:asm-analysis:9.11.1")
    testImplementation("junit:junit:4.13.2")
    testImplementation("org.ow2.asm:asm-analysis:9.11.1")
    // The filter itself is tested as PIT runs it, on mutations of a class built here.
    testImplementation("org.pitest:pitest-entry:$pitest")
}

tasks.withType<JavaCompile>().configureEach {
    options.release.set(17)
}

val appSources = rootProject.layout.projectDirectory.dir("app/src/main/java/com/astrovm/crosstune")
val appClasses = rootProject.layout.projectDirectory.dir("app/build/intermediates/built_in_kotlinc/debug/compileDebugKotlin/classes")

// The census of the app's mutants reads its classes as the Kotlin compiler left them. This notes, once they're built,
// which sources they were built from (ExcludedLinesTest.sourcesHash), so the census fails on classes left from other
// code, as after a change not built yet, rather than passing on them.
val appClassesSources = tasks.register("appClassesSources") {
    dependsOn(":app:compileDebugKotlin")
    inputs.dir(appSources).withPropertyName("appSources").withPathSensitivity(PathSensitivity.RELATIVE)
    inputs.dir(appClasses).withPropertyName("appClasses").withPathSensitivity(PathSensitivity.RELATIVE)
    val sources = appSources.asFile
    val stamp = layout.buildDirectory.file("app-classes-sources.txt")
    outputs.file(stamp)
    doLast {
        val digest = MessageDigest.getInstance("SHA-256")
        sources.walk().filter { it.isFile && it.name.endsWith(".kt") }.map { it.relativeTo(sources).invariantSeparatorsPath to it }
            .sortedBy { it.first }.forEach { (path, file) ->
                digest.update(path.toByteArray())
                digest.update(0.toByte())
                digest.update(file.readBytes())
                digest.update(0.toByte())
            }
        stamp.get().asFile.writeText(HexFormat.of().formatHex(digest.digest()))
    }
}

// The exclusions that name a line are checked against the app's code on that line, so a line that moved fails here; and
// against every mutant PIT makes of the app as built, so a rule that matches code outside its lines fails too.
tasks.test {
    inputs.dir(appSources).withPropertyName("appSources").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("appSources", appSources.asFile.path)
    inputs.dir(appClasses).withPropertyName("appClasses").withPathSensitivity(PathSensitivity.RELATIVE)
    systemProperty("appClasses", appClasses.asFile.path)
    val stamp = appClassesSources.map { it.outputs.files.singleFile }
    inputs.files(appClassesSources).withPropertyName("appClassesSources")
    systemProperty("appClassesSources", stamp.get().path)
}
