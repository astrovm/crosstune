package com.astrovm.crosstune

import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll

/** Waits for the asks the loader has started so far, for tests that look at what they did. */
internal suspend fun ArtworkLoader.checksDone() {
    checks?.scope?.coroutineContext?.job?.children?.toList()?.joinAll()
}
