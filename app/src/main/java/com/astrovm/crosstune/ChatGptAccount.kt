package com.astrovm.crosstune

import android.content.SharedPreferences
import androidx.compose.runtime.MutableState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/** Manages ChatGPT account sign-in, sign-out, model selection, and welcome banner state. */
internal class ChatGptAccount(
    screen: MutableState<UiState>,
    private val scope: CoroutineScope,
    private val preferences: SharedPreferences,
    private val chatGpt: ChatGpt?,
    private val openUrl: suspend (String) -> Unit,
    private val onModelPicked: () -> Unit,
    private val onSignOut: () -> Unit
) {
    private var uiState by screen
    private var chatGptJob: Job? = null

    fun start() {
        val account = chatGpt ?: return
        account.picked = preferences.getString(KEY_CHATGPT_MODEL, null)
        scope.launch {
            // Read before the state is, which may change while the account's read.
            val email = account.email() ?: return@launch
            update { copy(email = email) }
            loadModels(account)
        }
    }

    private fun update(change: ChatGptState.() -> ChatGptState) {
        uiState = uiState.copy(chatGpt = uiState.chatGpt.change())
    }

    /** Opens the browser to sign in with ChatGPT, and waits for it to come back; [done] once it's over. */
    fun signIn(done: () -> Unit) {
        val account = chatGpt ?: return
        chatGptJob?.cancel()
        update { copy(signingIn = true, problem = null) }
        scope.launchKept({ chatGptJob = it }) {
            try {
                val result = account.signIn(open = openUrl)
                val signedIn = result == ChatGptSignInResult.SIGNED_IN
                val email = if (signedIn) account.email() else null
                // Said once, the first time the plan's used.
                val welcome = signedIn && !preferences.getBoolean(KEY_CHATGPT_WELCOMED, false)
                uiState = uiState.copy(chatGpt = ChatGptState(email = email, problem = result.takeUnless { signedIn }, welcome = welcome))
                if (signedIn) loadModels(account)
            } finally {
                // Unless another sign-in took over, which still needs Crosstune kept running.
                if (chatGptJob === coroutineContext[Job]) done()
            }
        }
    }

    /** Stops waiting for the browser, which won't be listened to anymore. */
    fun cancelSignIn() {
        chatGptJob?.cancel()
        update { copy(signingIn = false) }
    }

    fun dismissWelcome() {
        preferences.edit { putBoolean(KEY_CHATGPT_WELCOMED, true) }
        update { copy(welcome = false) }
    }

    /** The models [account] offers to pick from in Settings, and the one asked. */
    private suspend fun loadModels(account: ChatGpt) {
        val models = account.models() ?: return
        val model = account.model()
        update { copy(models = models, model = model) }
    }

    /** Asks [slug] from now on: the words are translated again, and lines, the song and its artist explained again, by it. */
    fun pickModel(slug: String) {
        val account = chatGpt ?: return
        preferences.edit { putString(KEY_CHATGPT_MODEL, slug) }
        account.picked = slug
        update { copy(model = slug) }
        onModelPicked()
    }

    fun signOut() {
        val account = chatGpt ?: return
        chatGptJob?.cancel()
        onSignOut()
        uiState = uiState.copy(chatGpt = ChatGptState())
        scope.launch { account.signOut() }
    }

    private companion object {
        const val KEY_CHATGPT_MODEL = "chatgpt_model"
        const val KEY_CHATGPT_WELCOMED = "chatgpt_welcomed"
    }
}
