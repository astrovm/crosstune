package com.astrovm.crosstune

import android.content.pm.PackageManager.PERMISSION_DENIED
import android.content.pm.PackageManager.PERMISSION_GRANTED
import android.os.Binder
import android.os.IBinder
import android.os.ParcelFileDescriptor
import android.os.RemoteException
import java.io.File
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import moe.shizuku.server.IRemoteProcess
import moe.shizuku.server.IShizukuService
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import rikka.shizuku.Shizuku

@RunWith(RobolectricTestRunner::class)
@Config(instrumentedPackages = ["rikka.shizuku"], shadows = [ShizukuShellTest.Server::class])
class ShizukuShellTest {
    @get:Rule val temp = TemporaryFolder()
    private val shell = ShizukuShell()

    @Before
    fun resetServer() {
        Server.suppliedBinder = null
        Server.running = true
        Server.old = false
        Server.permission = PERMISSION_DENIED
        Server.dontAskAgain = false
        Server.requests.clear()
        Server.received.clear()
        Server.dead.clear()
        Server.answers.clear()
    }

    @Test
    fun theBinderStartsAndStopsWithoutKeepingAClosedWatcher() {
        assertFalse(shell.root)
        assertTrue(shell.ready())
        var changes = 0
        val leave = shell.watch { changes++ }
        try {
            assertEquals(1, changes)
            Server.running = false
            Server.dead.forEach { it.onBinderDead() }
            assertEquals(2, changes)
            assertFalse(shell.ready())
            Server.running = true
            Server.old = true
            Server.received.forEach { it.onBinderReceived() }
            assertEquals(3, changes)
            assertFalse(shell.ready())
        } finally {
            leave()
        }
        assertTrue(Server.received.isEmpty())
        assertTrue(Server.dead.isEmpty())
    }

    @Test
    fun permissionUsesOnlyItsOwnReplyAndRemovesTheListenerOnCancellation() = runBlocking {
        withTimeout(1_000) {
            Server.permission = PERMISSION_GRANTED
            assertTrue(shell.allowed())
            Server.permission = PERMISSION_DENIED
            Server.dontAskAgain = true
            assertFalse(shell.allowed())
            assertTrue(Server.requests.isEmpty())
            Server.dontAskAgain = false

            val accepted = async(start = CoroutineStart.UNDISPATCHED) { shell.allowed() }
            val request = Server.requests.single()
            Server.answer(request + 1, PERMISSION_DENIED)
            assertFalse(accepted.isCompleted)
            Server.answer(request, PERMISSION_GRANTED)
            assertTrue(accepted.await())
            assertTrue(Server.answers.isEmpty())

            val denied = async(start = CoroutineStart.UNDISPATCHED) { shell.allowed() }
            Server.answer(Server.requests.last(), PERMISSION_DENIED)
            assertFalse(denied.await())
            val cancelled = async(start = CoroutineStart.UNDISPATCHED) { shell.allowed() }
            assertEquals(1, Server.answers.size)
            cancelled.cancelAndJoin()
            assertTrue(Server.answers.isEmpty())
        }
    }

    @Test
    fun theRemoteCommandClosesBothPipesBeforeReadingItsExitStatus() = runBlocking {
        withTimeout(5_000) {
            val command = listOf("check", "argument with spaces")
            var status = 0
            var fail = false
            val calls = mutableListOf<List<String>>()
            fun stream(name: String) = ParcelFileDescriptor.open(
                File(temp.root, name).apply { writeText(name) }, ParcelFileDescriptor.MODE_READ_ONLY
            )
            val service = object : IShizukuService.Default() {
                override fun newProcess(argv: Array<String>, env: Array<String>?, dir: String?): IRemoteProcess {
                    calls += argv.toList()
                    assertNull(env)
                    assertNull(dir)
                    if (fail) throw RemoteException("Service stopped")
                    val stdout = stream("output")
                    val stderr = stream("error")
                    return object : IRemoteProcess.Default() {
                        override fun getInputStream() = stdout
                        override fun getErrorStream() = stderr
                        override fun waitFor(): Int {
                            assertFalse(stdout.fileDescriptor.valid())
                            assertFalse(stderr.fileDescriptor.valid())
                            return status
                        }
                    }
                }
            }
            Server.suppliedBinder = Binder().apply { attachInterface(service, IShizukuService::class.java.name) }
            assertTrue(shell.run(command))
            status = 1
            assertFalse(shell.run(command))
            fail = true
            assertFalse(shell.run(command))
            assertEquals(List(3) { command }, calls)
        }
    }

    @Implements(value = Shizuku::class, isInAndroidSdk = false)
    class Server {
        companion object {
            var suppliedBinder: IBinder? = null
            var running = true
            var old = false
            var permission = PERMISSION_DENIED
            var dontAskAgain = false
            val requests = mutableListOf<Int>()
            val received = mutableSetOf<Shizuku.OnBinderReceivedListener>()
            val dead = mutableSetOf<Shizuku.OnBinderDeadListener>()
            val answers = mutableSetOf<Shizuku.OnRequestPermissionResultListener>()

            fun answer(request: Int, permission: Int) = answers.toList().forEach { it.onRequestPermissionResult(request, permission) }

            @JvmStatic @Implementation fun getBinder() = suppliedBinder
            @JvmStatic @Implementation fun pingBinder() = running
            @JvmStatic @Implementation fun isPreV11() = old
            @JvmStatic @Implementation fun checkSelfPermission() = permission
            @JvmStatic @Implementation fun shouldShowRequestPermissionRationale() = dontAskAgain
            @JvmStatic @Implementation fun requestPermission(request: Int) { requests += request }
            @JvmStatic @Implementation fun addRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) { answers += listener }
            @JvmStatic @Implementation fun removeRequestPermissionResultListener(listener: Shizuku.OnRequestPermissionResultListener) = answers.remove(listener)
            @JvmStatic @Implementation fun addBinderReceivedListenerSticky(listener: Shizuku.OnBinderReceivedListener) {
                received += listener
                if (running) listener.onBinderReceived()
            }
            @JvmStatic @Implementation fun removeBinderReceivedListener(listener: Shizuku.OnBinderReceivedListener) = received.remove(listener)
            @JvmStatic @Implementation fun addBinderDeadListener(listener: Shizuku.OnBinderDeadListener) { dead += listener }
            @JvmStatic @Implementation fun removeBinderDeadListener(listener: Shizuku.OnBinderDeadListener) = dead.remove(listener)
        }
    }
}
