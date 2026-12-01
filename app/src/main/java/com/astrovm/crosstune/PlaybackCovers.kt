package com.astrovm.crosstune

import android.content.Context
import android.graphics.Bitmap
import android.media.session.MediaSession
import java.lang.ref.WeakReference
import java.io.ByteArrayOutputStream
import java.io.File
import java.util.UUID
import java.util.WeakHashMap
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Bitmap covers saved away from the screen, shared by the app's playback readers. */
internal class PlaybackCovers(private val directory: File) {
    /** [before] is the cover its session had under the same name, shown till this one is saved. */
    private class Entry(val generation: Int, val before: File? = null, var file: File? = null)
    private class SessionEntry(val name: List<String?>, bitmap: Bitmap, val entry: Entry) {
        val bitmap = WeakReference(bitmap)
        var said = false
        /** Which metadata its session had said when its picture was read last, as [SessionReads.said] numbers it. */
        var from: Long? = null
    }
    private val entries = WeakHashMap<Bitmap, Entry>()
    private val sessions = mutableMapOf<MediaSession.Token, SessionEntry>()

    /** Token wrappers from Binder queries are temporary. Keep aliases only while their sessions are active. */
    fun retainSessions(active: Set<MediaSession.Token>) = synchronized(entries) { sessions.keys.retainAll(active); Unit }

    /**
     * The session said what it plays again, so its cover is read and saved again. The one it had stays meanwhile
     * for the same name: a radio app says its station again every so often, VRadio each half minute, and a cover
     * that went and came back each time made the station look like another, which dropped the song heard in it.
     */
    fun forget(session: MediaSession.Token) = synchronized(entries) { sessions[session]?.said = true; Unit }
    private val work = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val writing = Mutex()
    private val changed = MutableStateFlow(0L)
    val updates = changed.asStateFlow()

    fun of(bitmap: Bitmap, session: MediaSession.Token? = null, name: List<String?> = emptyList()): String? = synchronized(entries) {
        if (bitmap.isRecycled) return null
        val generation = bitmap.generationId
        val last = session?.let { sessions[it] }
        known(last, bitmap, generation, name)?.let { entry ->
            val file = entry.file
            // The cover from before is only for the session that had it, not for another that shares the picture.
            if (file == null || file.isFile) return (file ?: entry.before?.takeIf { last?.entry === entry })?.toURI()?.toString()
        }
        val before = last?.takeIf { it.said && it.name == name }?.entry?.let { it.file ?: it.before }?.takeIf { it.isFile }
        val entry = Entry(generation, before)
        entries[bitmap] = entry
        if (session != null) sessions[session] = SessionEntry(name, bitmap, entry)
        saveLater(bitmap, entry)
        before?.toURI()?.toString()
    }

    /**
     * The cover [session] shows, with its [picture] taken out of its metadata only when it has to be: while the session
     * says the same metadata it did when it was read last, as [said] numbers it, it's the same picture. Each metadata
     * read is a new copy, picture and all, and taking the picture out makes it again, which took a second of every ten
     * Spotify played (Issue #1370). A [said] of null can't tell, so the picture is read.
     */
    fun of(said: Long?, session: MediaSession.Token?, name: List<String?>, picture: () -> Bitmap?): String? = synchronized(entries) {
        val kept = session?.let { sessions[it] }
        val last = kept?.takeIf { said != null && it.from == said && it.name == name }
        val file = last?.entry?.file
        if (last != null && (file == null || file.isFile)) return (file ?: last.entry.before)?.toURI()?.toString()
        // Other metadata than the picture was read from, as its session numbers it, even under the same name: the
        // picture is another, not the one kept till the session's callback says so, which may not have been there.
        if (said != null) kept?.said = true
        picture()?.let { bitmap -> of(bitmap, session, name).also { session?.let { sessions[it] }?.from = said } }
    }

    /**
     * Binder gives each metadata read a new bitmap object. Keep the session's result until
     * its metadata callback changes it. The same local bitmap can still change its pixels.
     */
    private fun known(last: SessionEntry?, bitmap: Bitmap, generation: Int, name: List<String?>): Entry? =
        last?.takeIf {
            !it.said && it.name == name && (it.bitmap.get() !== bitmap || it.entry.generation == generation)
        }?.entry ?: entries[bitmap]?.takeIf { it.generation == generation }

    private fun saveLater(bitmap: Bitmap, entry: Entry) {
        work.launch {
            val file = writing.withLock { save(bitmap) }
            synchronized(entries) {
                if (entries[bitmap] === entry) {
                    if (file == null) {
                        entries.remove(bitmap)
                        sessions.entries.removeAll { it.value.entry === entry }
                    } else entry.file = file
                }
            }
            // A failed save has no new cover to show. A later playback update can try it again.
            if (file != null) changed.update { it + 1 }
        }
    }

    private fun save(bitmap: Bitmap): File? {
        val bytes = runCatching {
            val output = ByteArrayOutputStream()
            if (bitmap.compress(Bitmap.CompressFormat.JPEG, 90, output)) output.toByteArray() else null
        }.getOrNull() ?: return null
        val file = File(directory, "playing-${UUID.nameUUIDFromBytes(bytes)}.jpg")
        if (file.isFile) return file
        // All playback readers use this writer, so a partial file cannot be shared between writes.
        val part = File(file.path + ".part")
        val saved = runCatching {
            directory.mkdirs()
            part.writeBytes(bytes)
            part.renameTo(file)
        }.getOrDefault(false)
        if (saved) return file
        part.delete()
        return null
    }

    companion object {
        private val shared = WeakHashMap<Context, PlaybackCovers>()

        fun shared(context: Context): PlaybackCovers = synchronized(shared) {
            val app = context.applicationContext
            shared.getOrPut(app) { PlaybackCovers(File(app.cacheDir, ARTWORK_DIR)) }
        }
    }
}
