package ai.freefall.android.net

import java.io.BufferedInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.InputStream
import java.io.OutputStream
import java.net.InetSocketAddress
import java.net.Socket
import java.net.URI
import java.security.SecureRandom
import java.util.Base64
import kotlin.concurrent.thread

/**
 * Small RFC 6455 WebSocket client for ws:// URLs, enough for the Freefall
 * brain protocol: text and binary messages, ping/pong, close.
 *
 * No TLS yet: the brain runs on loopback (127.0.0.1) on this device.
 * Brain-to-client text frames are JSON envelopes; binary frames are media
 * (see [ai.freefall.android.proto.MediaFrame]).
 */
class WebSocket private constructor(private val socket: Socket) {
    private val output: OutputStream = socket.getOutputStream()
    private val writeLock = Any()

    @Volatile
    var isOpen = true
        private set

    var onText: ((String) -> Unit)? = null
    var onBinary: ((ByteArray) -> Unit)? = null
    var onClose: ((String) -> Unit)? = null

    companion object {
        /** Connect and complete the HTTP upgrade handshake. Throws on refusal. */
        fun connect(url: String, timeoutMs: Int = 5000): WebSocket {
            val uri = URI(url)
            require(uri.scheme == "ws") { "only ws:// is supported (got ${uri.scheme})" }
            val host = uri.host ?: throw IllegalArgumentException("no host in $url")
            val port = if (uri.port > 0) uri.port else 80
            val path = (uri.rawPath?.takeIf { it.isNotEmpty() } ?: "/") + (uri.rawQuery?.let { "?$it" } ?: "")

            val socket = Socket()
            socket.connect(InetSocketAddress(host, port), timeoutMs)
            val input = BufferedInputStream(socket.getInputStream())

            val key = ByteArray(16).also { SecureRandom().nextBytes(it) }
            val request = "GET $path HTTP/1.1\r\n" +
                "Host: $host:$port\r\n" +
                "Upgrade: websocket\r\n" +
                "Connection: Upgrade\r\n" +
                "Sec-WebSocket-Key: ${Base64.getEncoder().encodeToString(key)}\r\n" +
                "Sec-WebSocket-Version: 13\r\n\r\n"
            socket.getOutputStream().write(request.toByteArray())
            socket.getOutputStream().flush()

            val head = readHeader(input)
            val status = head.lineSequence().firstOrNull() ?: ""
            if (!status.contains(" 101")) {
                socket.close()
                throw IllegalStateException("brain refused the WebSocket: $status")
            }
            val ws = WebSocket(socket)
            ws.startReader(input)
            return ws
        }

        /** Read HTTP response headers up to the blank line. */
        private fun readHeader(input: InputStream): String {
            val out = StringBuilder()
            var matched = 0 // progress through \r\n\r\n
            while (true) {
                val b = input.read()
                if (b < 0) break
                out.append(b.toChar())
                matched = when {
                    b == '\r'.code && (matched == 0 || matched == 2) -> matched + 1
                    b == '\n'.code && (matched == 1 || matched == 3) -> matched + 1
                    else -> 0
                }
                if (matched == 4) break
            }
            return out.toString()
        }

        private fun readFully(input: InputStream, buf: ByteArray) {
            var off = 0
            while (off < buf.size) {
                val n = input.read(buf, off, buf.size - off)
                if (n < 0) throw EOFException("brain closed the connection")
                off += n
            }
        }
    }

    private fun startReader(input: InputStream) {
        thread(isDaemon = true, name = "freefall-ws-reader") {
            var messageOpcode = -1
            val message = ByteArrayOutputStream()
            try {
                while (isOpen) {
                    val b0 = input.read()
                    if (b0 < 0) break
                    val b1 = input.read()
                    if (b1 < 0) break
                    val fin = b0 and 0x80 != 0
                    val opcode = b0 and 0x0F
                    val masked = b1 and 0x80 != 0
                    var len = (b1 and 0x7F).toLong()
                    if (len == 126L) {
                        len = ((input.read() shl 8) or input.read()).toLong()
                    } else if (len == 127L) {
                        len = 0
                        repeat(8) { len = (len shl 8) or input.read().toLong() }
                    }
                    val mask = if (masked) ByteArray(4).also { readFully(input, it) } else null
                    val payload = ByteArray(len.toInt())
                    readFully(input, payload)
                    if (mask != null) {
                        for (i in payload.indices) payload[i] = (payload[i].toInt() xor mask[i % 4].toInt()).toByte()
                    }
                    when (opcode) {
                        0x8 -> { close("closed by brain"); return@thread }
                        0x9 -> sendFrame(0xA, payload) // ping -> pong
                        0xA -> {} // pong
                        0x0, 0x1, 0x2 -> {
                            if (messageOpcode == -1) messageOpcode = opcode
                            message.write(payload)
                            if (fin) {
                                val data = message.toByteArray()
                                message.reset()
                                val done = messageOpcode
                                messageOpcode = -1
                                if (done == 0x1) onText?.invoke(String(data, Charsets.UTF_8)) else onBinary?.invoke(data)
                            }
                        }
                    }
                }
            } catch (_: Exception) {
                // fall through to close
            } finally {
                close("connection lost")
            }
        }
    }

    fun sendText(text: String) = sendFrame(0x1, text.toByteArray(Charsets.UTF_8))

    fun sendBinary(data: ByteArray) = sendFrame(0x2, data)

    fun close(reason: String = "closed") {
        val wasOpen = isOpen
        isOpen = false
        if (!wasOpen) return // already reported by whoever closed it first
        try {
            sendFrame(0x8, reason.toByteArray(), evenWhenClosed = true)
        } catch (_: Exception) {
        }
        try {
            socket.close()
        } catch (_: Exception) {
        }
        onClose?.invoke(reason)
    }

    private fun sendFrame(opcode: Int, payload: ByteArray, evenWhenClosed: Boolean = false) {
        synchronized(writeLock) {
            if (!isOpen && !evenWhenClosed) return
            val out = ByteArrayOutputStream()
            out.write(0x80 or opcode)
            when {
                payload.size < 126 -> out.write(0x80 or payload.size)
                payload.size < 65536 -> {
                    out.write(0x80 or 126)
                    out.write(payload.size shr 8)
                    out.write(payload.size and 0xFF)
                }
                else -> {
                    out.write(0x80 or 127)
                    for (i in 7 downTo 0) out.write(((payload.size.toLong() shr (8 * i)) and 0xFF).toInt())
                }
            }
            val mask = ByteArray(4).also { SecureRandom().nextBytes(it) }
            out.write(mask)
            for (i in payload.indices) out.write((payload[i].toInt() xor mask[i % 4].toInt()))
            output.write(out.toByteArray())
            output.flush()
        }
    }
}
