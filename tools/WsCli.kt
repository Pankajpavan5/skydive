import ai.freefall.android.net.WebSocket
import java.io.BufferedReader
import java.io.InputStreamReader

/**
 * Command-line harness for the Freefall WebSocket client, so the exact same
 * implementation the Android app uses can run outside a phone (in OpenCode,
 * on CI, against a local brain):
 *
 *   ./tools/run-ws-cli.sh ws://127.0.0.1:8790
 *
 * Then type one of:
 *   text <message>   send a text frame
 *   bin <hex>        send a binary frame (e.g. bin 00ff10)
 *   close            close the connection
 *   <anything else>  sent as text
 */
fun main(args: Array<String>) {
    val url = args.firstOrNull() ?: "ws://127.0.0.1:8765/v1/session"
    println("connecting to $url")
    val ws = WebSocket.connect(url)
    ws.onText = { println("text: $it") }
    ws.onBinary = { data ->
        val hex = data.take(32).joinToString("") { b -> (b.toInt() and 0xFF).toString(16).padStart(2, '0') }
        println("binary: ${data.size} bytes $hex${if (data.size > 32) "..." else ""}")
    }
    ws.onClose = {
        println("closed: $it")
        System.out.flush()
        System.exit(0)
    }
    println("connected. commands: text <message> | bin <hex> | close")
    val reader = BufferedReader(InputStreamReader(System.`in`))
    while (true) {
        val line = reader.readLine() ?: break
        when {
            line == "close" -> {
                ws.close("cli")
                break
            }
            line.startsWith("text ") -> { println("sent text"); ws.sendText(line.removePrefix("text ")) }
            line.startsWith("bin ") -> { val b = hexToBytes(line.removePrefix("bin ").trim()); println("sent binary ${b.size}"); ws.sendBinary(b) }
            line.isNotEmpty() -> ws.sendText(line)
        }
    }
}

fun hexToBytes(hex: String): ByteArray {
    require(hex.length % 2 == 0) { "hex needs an even number of digits" }
    return ByteArray(hex.length / 2) { i -> ((Character.digit(hex[2 * i], 16) shl 4) or Character.digit(hex[2 * i + 1], 16)).toByte() }
}
