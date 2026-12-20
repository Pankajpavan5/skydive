package ai.freefall.android.session

import ai.freefall.android.ax.FreefallAccessibilityService
import ai.freefall.android.net.WebSocket
import ai.freefall.android.proto.Envelope
import ai.freefall.android.proto.MediaFrame
import ai.freefall.android.proto.SessionClock
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong

/**
 * One Freefall session with a brain: the v1 protocol over a WebSocket,
 * accessibility screenshots as the frame source, dry-run command handling
 * and AX lookups. No input is posted yet (dry-run only).
 */
class Session(
    private val url: String,
    private val screenW: Int,
    private val screenH: Int,
    private val onLog: (String) -> Unit,
    private val onState: (Boolean) -> Unit,
) {
    companion object {
        /** Long edge of a frame, as the brain's other clients cap it. */
        const val MAX_EDGE = 1280
        const val JPEG_QUALITY = 70
        const val FRAME_INTERVAL_MS = 1000L
    }

    private var ws: WebSocket? = null
    private val clock = SessionClock()
    private val eventIds = AtomicLong(0)
    private val frameSeq = AtomicInteger(0)
    private val seenCommands = HashSet<String>()
    private val main = Handler(Looper.getMainLooper())
    @Volatile
    private var frameW = 0
    @Volatile
    private var frameH = 0
    @Volatile
    private var running = false

    private val frameLoop = object : Runnable {
        override fun run() {
            if (!running) return
            captureOnce()
            main.postDelayed(this, FRAME_INTERVAL_MS)
        }
    }

    /** Connect and start the session. Blocks for the connect only; call off the main thread. */
    fun start() {
        val socket = WebSocket.connect(url)
        ws = socket
        socket.onText = { text ->
            try {
                handle(Envelope.decode(text))
            } catch (e: Exception) {
                onLog("bad event: ${e.message}")
            }
        }
        socket.onBinary = { /* voice out (PCM16): not played yet */ }
        socket.onClose = { why ->
            running = false
            onLog("disconnected: $why")
            onState(false)
        }
        running = true
        onState(true)
        send(
            "session.create",
            JSONObject()
                .put("client", "Skydive-Android/0.1")
                .put("mode", "dry-run")
                .put("modes", JSONArray().put("dry-run"))
                .put("input_backend", "android-accessibility")
                .put("capabilities", JSONArray().put("ax.query"))
                .put("displays", JSONArray().put(display())),
        )
        send(
            "client.state",
            JSONObject()
                .put("held", JSONArray())
                .put("pointer", JSONObject().put("x", screenW / 2).put("y", screenH / 2)),
        )
        main.post(frameLoop)
    }

    fun stop() {
        running = false
        main.removeCallbacks(frameLoop)
        ws?.close("user disconnected")
        ws = null
        onState(false)
    }

    fun sendTask(text: String) {
        send("input.text.append", JSONObject().put("text", text))
    }

    // ------------------------------------------------------------- frames

    private fun captureOnce() {
        val service = FreefallAccessibilityService.instance() ?: return
        service.screenshot { bitmap ->
            if (bitmap == null || !running) return@screenshot
            val frame = downscale(bitmap)
            val jpeg = ByteArrayOutputStream().also { frame.compress(Bitmap.CompressFormat.JPEG, JPEG_QUALITY, it) }.toByteArray()
            val seq = frameSeq.incrementAndGet()
            val t = clock.now()
            frameW = frame.width
            frameH = frame.height
            ws?.sendBinary(MediaFrame.encode(MediaFrame.KIND_SCREEN_JPEG, t, seq, jpeg))
            send(
                "media.frame.meta",
                JSONObject()
                    .put("seq", seq)
                    .put("width", frame.width)
                    .put("height", frame.height)
                    .put("display", 1)
                    .put("scale", 1.0)
                    .put("captured", t),
            )
        }
    }

    private fun downscale(src: Bitmap): Bitmap {
        val long = maxOf(src.width, src.height)
        if (long <= MAX_EDGE) return src
        val k = MAX_EDGE.toFloat() / long
        return Bitmap.createScaledBitmap(src, (src.width * k).toInt().coerceAtLeast(1), (src.height * k).toInt().coerceAtLeast(1), true)
    }

    private fun display(): JSONObject = JSONObject()
        .put("id", 1)
        .put("width_pt", screenW)
        .put("height_pt", screenH)
        .put("scale", 1.0)
        .put("origin", JSONArray().put(0).put(0))

    // ------------------------------------------------------------- events

    private fun handle(env: Envelope) {
        val d = env.data
        when (env.type) {
            "session.created" ->
                onLog("connected: brain ${d.optString("brain")} · model ${d.optString("provider", "?")} · decider ${d.optString("decider", "?")}")
            "computer.commands" -> runCommands(d.optJSONArray("cmds") ?: JSONArray())
            "ax.query" -> answerAx(d.optString("query_id"))
            "confirm.request" ->
                // No confirmation UI in this build: deny, never approve silently.
                replyConfirm(d.optString("confirm_id"), false)
            "say" -> onLog("say: ${d.optString("text")}")
            "task.updated" -> onLog("task ${d.optString("state")}: ${d.optString("title")}")
            "computer.label.updated" -> onLog("label: ${d.optString("label")}" + d.optString("detail").let { if (it.isEmpty()) "" else " ($it)" })
            "error" -> onLog("error ${d.optString("code")}: ${d.optString("message")}")
            "clock.report" -> {}
            else -> onLog("event: ${env.type}")
        }
    }

    private fun runCommands(cmds: JSONArray) {
        val results = JSONArray()
        for (i in 0 until cmds.length()) {
            val cmd = cmds.getJSONObject(i)
            val id = cmd.getString("cmd_id")
            val line = cmd.getString("line")
            if (!seenCommands.add(id)) continue // a resent envelope never runs twice
            val planned = JSONArray().put(line)
            results.put(
                JSONObject()
                    .put("cmd_id", id)
                    .put("ok", true)
                    .put("at", clock.now())
                    .put("observed", JSONObject().put("via", "dry-run").put("planned", planned)),
            )
        }
        if (results.length() > 0) send("computer.command.results", JSONObject().put("results", results))
    }

    private fun answerAx(queryId: String) {
        val service = FreefallAccessibilityService.instance()
        val w = if (frameW > 0) frameW else screenW
        val h = if (frameH > 0) frameH else screenH
        val elements = service?.elements(w, h) ?: JSONArray()
        send(
            "ax.result",
            JSONObject()
                .put("query_id", queryId)
                .put("app", service?.activePackage() ?: JSONObject.NULL)
                .put("elements", elements)
                .put("frame", JSONArray().put(w).put(h)),
        )
    }

    private fun replyConfirm(confirmId: String, approved: Boolean) {
        send("confirm.reply", JSONObject().put("confirm_id", confirmId).put("approved", approved))
    }

    // ------------------------------------------------------------- wire

    private fun send(type: String, data: JSONObject) {
        eventIds.incrementAndGet()
        val env = Envelope(type = type, data = data, id = "a_${eventIds.get()}", ts = clock.now())
        ws?.sendText(env.encode())
    }
}
