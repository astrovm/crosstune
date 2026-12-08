package com.astrovm.crosstune

import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CopyOnWriteArrayList
import kotlin.concurrent.thread

/**
 * A real server on this machine, for what a fake client can't say: the bytes a server really writes, as they come
 * off a socket, e.g. a header with a letter no request may carry. [answer] gets the request's number, from 1, and its
 * headers by lowercase name, and says the whole answer, head and body.
 */
internal class LocalServer(private val answer: (Int, Map<String, String>) -> ByteArray) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getLoopbackAddress())

    /** The headers of each request, by lowercase name, in the order they came. */
    val requests = CopyOnWriteArrayList<Map<String, String>>()

    /** Where it listens, as an address a request names without a lookup. */
    val origin: String get() = "http://127.0.0.1:${socket.localPort}"

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                try {
                    socket.accept().use(::serve)
                } catch (_: IOException) {
                    // Closed, or a client that left.
                }
            }
        }
    }

    private fun serve(connection: Socket) {
        val reader = connection.getInputStream().bufferedReader(Charsets.ISO_8859_1)
        val head = generateSequence { reader.readLine() }.takeWhile { it.isNotEmpty() }.toList()
        val headers = head.drop(1).mapNotNull { line -> line.split(":", limit = 2).takeIf { it.size == 2 }?.let { it[0].trim().lowercase() to it[1].trim() } }.toMap()
        requests += headers
        connection.getOutputStream().apply { write(answer(requests.size, headers)); flush() }
    }

    override fun close() = socket.close()

    companion object {
        /** An answer of [body], with the lines of [headers] as they're written, in UTF-8, and nothing kept open after it. */
        fun reply(body: ByteArray, vararg headers: String, status: String = "200 OK"): ByteArray =
            ("HTTP/1.1 $status\r\n" + headers.joinToString("") { "$it\r\n" } + "Content-Length: ${body.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.UTF_8) + body
    }
}
