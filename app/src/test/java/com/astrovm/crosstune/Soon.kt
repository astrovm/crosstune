package com.astrovm.crosstune

import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException

/**
 * What [work] gives, on a thread of its own, failing the test if it's still working after [seconds]: a loop that never ends, like a
 * size made bigger where it should be made smaller, fails at once rather than holding up the whole run.
 */
internal fun <T> soon(seconds: Long = 10, work: () -> T): T {
    val task = FutureTask(work)
    Thread(task, "soon").apply { isDaemon = true }.start()
    return try {
        task.get(seconds, TimeUnit.SECONDS)
    } catch (late: TimeoutException) {
        throw AssertionError("still working after $seconds s", late)
    } catch (failed: ExecutionException) {
        throw failed.cause ?: failed
    }
}
