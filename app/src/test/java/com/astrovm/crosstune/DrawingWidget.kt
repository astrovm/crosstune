package com.astrovm.crosstune

import android.content.Context
import android.content.res.ColorStateList
import android.widget.RemoteViews
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.unit.DpSize
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.GlanceId
import androidx.glance.GlanceTheme
import androidx.glance.LocalContext
import androidx.glance.layout.Column
import androidx.glance.text.Text
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.runComposition
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import java.util.concurrent.Executors
import kotlin.time.Duration.Companion.seconds

/**
 * A widget drawing as on a home screen: Glance keeps running the same content through updates, rather than
 * start it over, and each drawing comes out in turn from [next]. As on a phone, where Glance draws on the main
 * thread, the drawing has one thread of its own, so a test can tell what runs on it.
 */
@OptIn(ExperimentalGlanceApi::class)
internal class DrawingWidget(scope: CoroutineScope, widget: GlanceAppWidget, context: Context, size: DpSize) {
    private val drawn = Channel<RemoteViews>(Channel.UNLIMITED)
    private val thread = Executors.newSingleThreadExecutor { Thread(it, THREAD) }
    private val session: Job = scope.launch(thread.asCoroutineDispatcher()) { widget.runComposition(context, sizes = listOf(size)).collect { drawn.send(it) } }

    /** Everything the next drawing holds: its words and its colors. */
    suspend fun nextDrawn(): List<Any> = widgetValues(withTimeout(20.seconds) { drawn.receive() })

    /** Every word the next drawing holds. */
    suspend fun next(): List<String> = nextDrawn().filterIsInstance<String>()

    /** The words of the first drawing from now on that [shows] what's expected, such as a song added since. */
    suspend fun until(shows: (List<String>) -> Boolean): List<String> {
        var words = next()
        while (!shows(words)) words = next()
        return words
    }

    /**
     * Stops drawing, as Glance ends a widget's drawing, and waits till the session has. Glance runs the widget's own
     * content apart from it, so that ends a moment later: [Shows.ended] tells when.
     */
    suspend fun stop() {
        session.cancelAndJoin()
        thread.shutdown()
    }

    companion object {
        const val THREAD = "Glance's drawing"

        /** Whether this runs on a drawing's own thread, as it would on the main thread on a phone. Debug builds of coroutines add their name to it. */
        val onItsThread get() = Thread.currentThread().name.startsWith(THREAD)
    }
}

/**
 * Everything a drawn widget holds, its list's rows too, which RemoteViews.apply leaves out: each word, and each
 * number, colors among them. From Android 12 on Glance keeps the rows in the views themselves, as RemoteCollectionItems.
 */
internal fun widgetValues(views: Any, seen: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())): List<Any> = when {
    !seen.add(views) -> emptyList()
    views is CharSequence -> listOf(views.toString())
    views is Int -> listOf(views)
    views is ColorStateList -> listOf(views.defaultColor)
    views is Collection<*> -> views.filterNotNull().flatMap { widgetValues(it, seen) }
    views is Array<*> -> views.filterNotNull().flatMap { widgetValues(it, seen) }
    !views.javaClass.name.startsWith("android.widget.RemoteViews") -> emptyList()
    else -> generateSequence<Class<*>>(views.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
        .filter { !Modifier.isStatic(it.modifiers) && (!it.type.isPrimitive || it.type == Int::class.javaPrimitiveType) }
        .flatMap { field -> field.isAccessible = true; field.get(views)?.let { widgetValues(it, seen) }.orEmpty() }
        .toList()
}

/**
 * A widget for tests that draws what it reads with [read], what [words] says as it's drawn, and the color it wears.
 * It's read again for Recent when it [followsRecent], as the Recent widget is.
 */
internal class Shows(val read: suspend () -> String, val followsRecent: Boolean = true, val words: () -> String = { "" }) : GlanceAppWidget() {
    /** Done once its content has ended, after its drawing stopped. */
    val ended = CompletableDeferred<Unit>()

    override suspend fun provideGlance(context: Context, id: GlanceId) {
        try {
            provideRedrawn(context, followsRecent, { read() }) { loaded ->
                Column {
                    Text(loaded)
                    Text(words())
                    Text("${GlanceTheme.colors.primary.getColor(LocalContext.current).toArgb()}")
                }
            }
        } finally {
            ended.complete(Unit)
        }
    }
}
