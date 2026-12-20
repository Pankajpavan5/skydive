package ai.freefall.android.proto

import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder

/**
 * One Freefall envelope: {type, id?, session?, ts?, data}.
 * Only type and data are required by the protocol schema.
 */
data class Envelope(
    val type: String,
    val data: JSONObject,
    val id: String? = null,
    val session: String? = null,
    val ts: Double? = null,
) {
    fun encode(): String {
        val o = JSONObject()
        o.put("type", type)
        id?.let { o.put("id", it) }
        session?.let { o.put("session", it) }
        ts?.let { o.put("ts", it) }
        o.put("data", data)
        return o.toString()
    }

    companion object {
        fun decode(text: String): Envelope {
            val o = JSONObject(text)
            return Envelope(
                type = o.getString("type"),
                data = o.optJSONObject("data") ?: JSONObject(),
                id = o.optString("id").takeIf { it.isNotEmpty() },
                session = if (o.isNull("session")) null else o.optString("session").takeIf { it.isNotEmpty() },
                ts = if (o.has("ts")) o.optDouble("ts").takeIf { !it.isNaN() } else null,
            )
        }
    }
}

/**
 * Binary media frame: `[1 byte kind][8 bytes float64 ts][4 bytes uint32 seq][payload]`,
 * header big-endian (the brain's `struct.pack(">BdI", ...)`).
 * kinds: 1 = screen JPEG (client to brain), 2 = audio PCM16 (client to brain),
 * 3 = voice PCM16 (brain to client).
 */
object MediaFrame {
    const val KIND_SCREEN_JPEG = 1
    const val KIND_AUDIO_IN = 2
    const val KIND_VOICE_OUT = 3
    const val HEADER = 13

    fun encode(kind: Int, ts: Double, seq: Int, payload: ByteArray): ByteArray {
        val out = ByteArrayOutputStream(HEADER + payload.size)
        out.write(kind)
        out.write(ByteBuffer.allocate(8).order(ByteOrder.BIG_ENDIAN).putDouble(ts).array())
        out.write(ByteBuffer.allocate(4).order(ByteOrder.BIG_ENDIAN).putInt(seq).array())
        out.write(payload)
        return out.toByteArray()
    }
}

/** Session clock: seconds since creation, the clock every `ts` and `at` uses. */
class SessionClock {
    private val t0 = System.nanoTime()
    fun now(): Double = (System.nanoTime() - t0) / 1e9
}
