package com.astrovm.crosstune

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/** Runs commands through su, which may ask the user the first time. */
internal class RootShell(
    private val fileExists: (File) -> Boolean = File::exists,
    private val launch: (ProcessBuilder) -> Process = ProcessBuilder::start
) : Shell {
    override val root = true

    // Magisk shows su to every app; KernelSU only to apps already let in, in its own app.
    override fun ready(): Boolean = SU.any { fileExists(File(it)) }

    override fun watch(changed: () -> Unit): () -> Unit = {}

    override suspend fun allowed(): Boolean = run(listOf("id"))

    override suspend fun run(command: List<String>): Boolean = withContext(Dispatchers.IO) {
        try {
            // Quoted, so su's shell runs it as given.
            val line = command.joinToString(" ") { "'" + it.replace("'", "'\\''") + "'" }
            val process = launch(ProcessBuilder("su", "-c", line).redirectErrorStream(true))
            // Read to the end, so the command never waits on a full pipe.
            process.inputStream.use { it.readBytes() }
            process.waitFor() == 0
        } catch (_: Exception) {
            false
        }
    }

    private companion object {
        val SU = listOf("/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su", "/su/bin/su")
    }
}
