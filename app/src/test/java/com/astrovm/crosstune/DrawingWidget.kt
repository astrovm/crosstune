package com.astrovm.crosstune

import android.content.Context
import android.widget.RemoteViews
import androidx.compose.ui.unit.DpSize
import androidx.glance.ExperimentalGlanceApi
import androidx.glance.appwidget.GlanceAppWidget
import androidx.glance.appwidget.runComposition
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeout
import java.lang.reflect.Modifier
import java.util.Collections
import java.util.IdentityHashMap
import kotlin.time.Duration.Companion.seconds

/**
 * A widget drawing as on a home screen: Glance keeps running the same content through updates, rather than
 * start it over, and each drawing comes out in turn from [next].
 */
@OptIn(ExperimentalGlanceApi::class)
internal class DrawingWidget(scope: CoroutineScope, widget: GlanceAppWidget, context: Context, size: DpSize) {
    private val drawn = Channel<RemoteViews>(Channel.UNLIMITED)
    private val session: Job = scope.launch(Dispatchers.Default) { widget.runComposition(context, sizes = listOf(size)).collect { drawn.send(it) } }

    /** Every word the next drawing holds. */
    suspend fun next(): List<String> = widgetWords(withTimeout(20.seconds) { drawn.receive() })

    fun stop() = session.cancel()
}

/**
 * Every word a drawn widget holds, its list's rows too, which RemoteViews.apply leaves out. From Android 12 on
 * Glance keeps the rows in the views themselves, as RemoteCollectionItems.
 */
internal fun widgetWords(views: Any, seen: MutableSet<Any> = Collections.newSetFromMap(IdentityHashMap())): List<String> = when {
    !seen.add(views) -> emptyList()
    views is CharSequence -> listOf(views.toString())
    views is Collection<*> -> views.filterNotNull().flatMap { widgetWords(it, seen) }
    views is Array<*> -> views.filterNotNull().flatMap { widgetWords(it, seen) }
    !views.javaClass.name.startsWith("android.widget.RemoteViews") -> emptyList()
    else -> generateSequence<Class<*>>(views.javaClass) { it.superclass }.flatMap { it.declaredFields.asSequence() }
        .filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive }
        .flatMap { field -> field.isAccessible = true; field.get(views)?.let { widgetWords(it, seen) }.orEmpty() }
        .toList()
}
