package com.astrovm.crosstune

import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.io.OutputStream
import java.security.MessageDigest

/**
 * Fetches [url] into [file], and keeps it only when it's the very file it was tried with, by its
 * [sha256]: one cut short or changed is no use. Written to a part first, so [file] is whole or not there.
 */
internal fun OkHttpClient.fetchChecked(url: String, sha256: String, file: File): Boolean =
    fetchChecked(url, sha256, file, File::outputStream)

internal fun OkHttpClient.fetchChecked(url: String, sha256: String, file: File, openPart: (File) -> OutputStream): Boolean {
    file.parentFile?.mkdirs()
    val part = File(file.path + ".part")
    try {
        newCall(Request.Builder().url(url).build()).execute().use { response ->
            if (!response.isSuccessful) return false
            return saveAndHash(response, part, openPart) == sha256 && part.renameTo(file)
        }
    } catch (_: IOException) {
        return false
    } finally {
        part.delete()
    }
}

/** Closes both streams before the caller can move the checked file into place. */
private fun saveAndHash(response: Response, part: File, openPart: (File) -> OutputStream): String {
    val digest = MessageDigest.getInstance("SHA-256")
    openPart(part).use { out ->
        response.body.byteStream().use { input -> copyWithDigest(input, out, digest) }
    }
    return digest.digest().joinToString("") { "%02x".format(it) }
}

private fun copyWithDigest(input: InputStream, out: OutputStream, digest: MessageDigest) {
    val buffer = ByteArray(BUFFER)
    while (true) {
        val read = input.read(buffer)
        if (read < 0) return
        digest.update(buffer, 0, read)
        out.write(buffer, 0, read)
    }
}

private const val BUFFER = 64 * 1024
