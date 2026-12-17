package com.astrovm.crosstune

import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred

/** Fetches the speech model automatically or on demand, and manages its download offer. */
internal class SingingModelFetcher(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val singing: SingingHearing?,
    private val onModelReady: () -> Unit
) {
    private var uiState by screen

    /** Whether the speech model, offered to be fetched by hand, was turned down; it isn't offered again till Crosstune opens again. */
    private var modelClosed = false

    /** A new song can find the model missing while an earlier download finishes. */
    private class ModelFetch(var offerNeeded: Boolean = false)

    private var modelFetch: ModelFetch? = null
    private var autoModelFetch: ModelFetch? = null
    private var singingModelJob: Deferred<Boolean>? = null
    private var singingModelAutoJob: Deferred<Boolean>? = null

    fun clearOffers() {
        modelFetch?.offerNeeded = false
        autoModelFetch?.offerNeeded = false
    }

    /**
     * Fetches the speech model in a job a song change or leaving sight doesn't stop, while the
     * network allows it; once it lands, the song playing now is heard with it. If it couldn't be
     * fetched and [offer] asked for it, the manual download offer shows. The fetch running, whether
     * the model came, which is the one by hand while that runs.
     */
    fun fetchIfAllowed(hearing: SingingHearing, offer: Boolean): Deferred<Boolean> {
        singingModelJob?.takeIf { it.isActive }?.let {
            if (offer) modelFetch?.offerNeeded = true
            return it
        }
        singingModelAutoJob?.takeIf { it.isActive }?.let {
            if (offer) autoModelFetch?.offerNeeded = true
            return it
        }
        val fetch = ModelFetch(offerNeeded = offer)
        autoModelFetch = fetch
        return scope.asyncKept({ singingModelAutoJob = it }) {
            val fetched = hearing.fetchModelIfAllowed()
            if (fetched) {
                uiState = uiState.copy(singingModel = null)
                onModelReady()
            } else if (fetch.offerNeeded && !modelClosed && singingModelJob?.isActive != true) {
                uiState = uiState.copy(singingModel = ModelOffer.MISSING)
            }
            fetched
        }
    }

    /** Whether the speech model came by [fetching], waited for; taken over by hand, by the download by hand. */
    suspend fun fetched(fetching: Deferred<Boolean>): Boolean {
        fetching.join()
        if (!fetching.isCancelled) return fetching.await()
        return singingModelJob?.takeIf { it !== fetching && !it.isCancelled }?.let { fetched(it) } == true
    }

    /** Fetches the speech model offered, on any network, then hears the singing again with it. */
    fun fetch() {
        val hearing = singing ?: return
        if (modelFetch != null) return
        val automatic = singingModelAutoJob
        singingModelAutoJob = null
        autoModelFetch = null
        val fetch = ModelFetch()
        modelFetch = fetch
        uiState = uiState.copy(singingModel = ModelOffer.FETCHING)
        scope.asyncKept({ singingModelJob = it }) {
            // Finish the 32 MB download the user asked for. Leaving lyrics or changing songs hides the offer while it runs;
            // closing the offer with Not now cancels it.
            val fetched = try { hearing.fetchModel() } finally { modelFetch = null }
            if (fetched) {
                uiState = uiState.copy(singingModel = null)
                onModelReady()
            } else if (uiState.singingModel == ModelOffer.FETCHING) {
                uiState = uiState.copy(singingModel = ModelOffer.FAILED)
            } else if (fetch.offerNeeded) {
                // The old offer is gone. A song that missed the model meanwhile gets its own offer, not the old error.
                uiState = uiState.copy(singingModel = ModelOffer.MISSING)
            }
            fetched
        }
        // Stopped once the one by hand is kept, so what waited on it waits on that one instead.
        automatic?.cancel()
    }

    /** The speech model isn't wanted for now. */
    fun close() {
        modelClosed = true
        singingModelJob?.cancel(ModelDownloadDismissed())
        singingModelJob = null
        modelFetch = null
        uiState = uiState.copy(singingModel = null)
    }
}
