package com.astrovm.crosstune

import android.os.Binder
import android.os.IInterface
import android.os.ParcelFileDescriptor
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import rikka.shizuku.Shizuku
import java.io.File
import java.io.FilterInputStream
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.lang.reflect.Proxy
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

/** What root and Shizuku are told to run, run as a real command would: one that writes more than a pipe holds waits until it's read. */
@RunWith(RobolectricTestRunner::class)
class ShellsTest {
    @get:Rule
    val dir = TemporaryFolder()

    /** [run]'s answer, or a failure once it's waited long enough: a command never read to its end never ends. */
    private fun <T> within(run: suspend () -> T): T = CompletableFuture.supplyAsync { runBlocking { run() } }.get(WAIT_S, TimeUnit.SECONDS)

    /** A command's output, which says when it's closed. */
    private class Output(stream: InputStream) : FilterInputStream(stream) {
        @Volatile
        var closed = false

        override fun close() {
            closed = true
            super.close()
        }
    }

    /** [real], its output watched. */
    private class Watched(private val real: Process) : Process() {
        val output = Output(real.inputStream)

        override fun getInputStream(): InputStream = output
        override fun getOutputStream(): OutputStream = real.outputStream
        override fun getErrorStream(): InputStream = real.errorStream
        override fun waitFor() = real.waitFor()
        override fun exitValue() = real.exitValue()
        override fun destroy() = real.destroy()
    }

    /** A real command in place of su: it writes [bytes], more than a pipe holds, then ends as [exit] says; unread, it fails. */
    private fun writing(bytes: Int, exit: Int = 0) = Watched(ProcessBuilder("sh", "-c", "head -c $bytes /dev/zero && exit $exit").redirectErrorStream(true).start())

    @Test
    fun rootReadsACommandsOutputToItsEndSoItEnds() {
        val asked = mutableListOf<List<String>>()
        val process = writing(PIPE_BYTES * 3)
        val root = RootShell { asked += it; process }
        assertTrue(within { root.run(listOf("pm", "grant", "it's")) })
        // Quoted, so su's shell runs it as given.
        assertEquals(listOf(listOf("su", "-c", "'pm' 'grant' 'it'\\''s'")), asked)
        assertTrue(process.output.closed)
    }

    @Test
    fun rootSaysWhetherTheCommandWorked() {
        val asked = mutableListOf<List<String>>()
        assertTrue(within { RootShell { asked += it; writing(0) }.allowed() })
        assertEquals(listOf(listOf("su", "-c", "'id'")), asked)
        assertFalse(within { RootShell { writing(PIPE_BYTES * 3, exit = 1) }.run(listOf("id")) })
        // No su to start, nothing runs.
        assertFalse(within { RootShell { throw IOException("Cannot run program \"su\"") }.run(listOf("id")) })
    }

    @Test
    fun rootStartsACommandWithItsErrorsInItsOutput() {
        // As su is started, here with sh, which every computer has.
        val process = RootShell().start(listOf("sh", "-c", "echo said; echo failed >&2; exit 3"))
        assertEquals("said\nfailed\n", process.inputStream.bufferedReader().use { it.readText() })
        assertEquals(3, process.waitFor())
    }

    @Test
    fun rootIsReadyOnlyWithSu() {
        // This computer has no su in Android's places for it.
        assertFalse(RootShell().ready())
        // Nothing tells when root comes or goes.
        RootShell().watch { error("Root never says it changed") }()
    }

    /** A pipe in the file system: a command that writes more than it holds waits until it's read. */
    private fun pipe(name: String): File {
        val file = File(dir.root, name)
        assertEquals(0, ProcessBuilder("mkfifo", file.path).start().waitFor())
        return file
    }

    /**
     * A command Shizuku runs, writing [outBytes] to its output and then [errorBytes] to its errors, through pipes, as
     * Shizuku hands them over. It ends once all of it is written, so only once it's read; failing to, it fails.
     */
    private inner class ShizukuCommand(outBytes: Int, errorBytes: Int) : IRemoteProcess.Default() {
        private val out = pipe("out")
        private val errors = pipe("errors")
        val given = mutableListOf<ParcelFileDescriptor>()

        @Volatile
        private var written = false
        private val writer = thread {
            try {
                out.outputStream().use { it.write(ByteArray(outBytes)) }
                errors.outputStream().use { it.write(ByteArray(errorBytes)) }
                written = true
            } catch (_: IOException) {
                // Its reader went away, as a command's does, so it fails.
            }
        }

        override fun getInputStream(): ParcelFileDescriptor = ParcelFileDescriptor.open(out, ParcelFileDescriptor.MODE_READ_ONLY).also { given += it }
        override fun getErrorStream(): ParcelFileDescriptor = ParcelFileDescriptor.open(errors, ParcelFileDescriptor.MODE_READ_ONLY).also { given += it }
        override fun waitFor(): Int {
            writer.join()
            return if (written) 0 else 1
        }
    }

    @Test
    fun shizukuReadsACommandsOutputToItsEndSoItEnds() {
        val command = ShizukuCommand(outBytes = PIPE_BYTES * 3, errorBytes = 0)
        val asked = mutableListOf<List<String>>()
        assertTrue(within { ShizukuShell { asked += it.toList(); command }.run(listOf("pm", "grant")) })
        assertEquals(listOf(listOf("pm", "grant")), asked)
        assertEquals(2, command.given.size)
        assertTrue(command.given.none { it.fileDescriptor.valid() })
    }

    @Test
    fun shizukuReadsACommandsErrorsToTheirEndSoItEnds() {
        val command = ShizukuCommand(outBytes = 0, errorBytes = PIPE_BYTES * 3)
        assertTrue(within { ShizukuShell { command }.run(listOf("pm", "grant")) })
        assertTrue(command.given.none { it.fileDescriptor.valid() })
    }

    @Test
    fun shizukuStartsACommandThroughTheServiceItWasHanded() {
        val command = ShizukuCommand(outBytes = PIPE_BYTES * 3, errorBytes = PIPE_BYTES * 3)
        val asked = mutableListOf<List<Any?>>()
        lateinit var binder: Binder
        // Shizuku's service, as it answers in this app's own process: only a command is asked of it here.
        val service = Proxy.newProxyInstance(IShizukuService::class.java.classLoader, arrayOf(IShizukuService::class.java)) { _, method, args ->
            when (method.name) {
                "newProcess" -> command.also { asked += (args[0] as Array<*>).toList() }
                "asBinder" -> binder
                else -> error("Shizuku was asked ${method.name}")
            }
        } as IShizukuService
        binder = object : Binder() {
            override fun queryLocalInterface(descriptor: String): IInterface = service
        }
        val app = ApplicationProvider.getApplicationContext<android.app.Application>().packageName
        // Handed over as Shizuku's provider hands it, and taken back after, as when Shizuku stops.
        Shizuku.onBinderReceived(binder, app)
        try {
            assertTrue(within { ShizukuShell().run(listOf("pm", "grant")) })
        } finally {
            Shizuku.onBinderReceived(null, app)
        }
        assertEquals(listOf(listOf("pm", "grant")), asked)
        assertTrue(command.given.none { it.fileDescriptor.valid() })
    }

    @Test
    fun shizukuSaysWhenACommandCantRun() {
        assertFalse(within { ShizukuShell { throw IllegalStateException("Shizuku isn't running") }.run(listOf("id")) })
    }

    private companion object {
        /** What a pipe holds on Linux and macOS. */
        const val PIPE_BYTES = 64 * 1024
        const val WAIT_S = 20L
    }
}
