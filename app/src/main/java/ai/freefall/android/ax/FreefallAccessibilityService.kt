package ai.freefall.android.ax

import android.accessibilityservice.AccessibilityService
import android.graphics.Bitmap
import android.graphics.Rect
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject

/**
 * Freefall's accessibility service: the only zero-PC way to read the screen
 * and act in apps on Android.
 *
 * - reads the active window's UI tree into the brain's AX element shape
 * - takes screenshots without the MediaProjection consent dialog
 *   (rate-limited by Android, about one per second)
 * - performs node actions (click, focus, set text) and gestures
 *
 * Password fields and everything under them are never read.
 */
class FreefallAccessibilityService : AccessibilityService() {
    companion object {
        @Volatile
        private var current: FreefallAccessibilityService? = null

        fun instance(): FreefallAccessibilityService? = current

        fun isEnabled(): Boolean = current != null

        private val ACTIONABLE = setOf("button", "text field", "checkbox", "radio button", "switch", "slider", "spinner")
    }

    override fun onServiceConnected() {
        current = this
        super.onServiceConnected()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {}

    override fun onInterrupt() {}

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }

    /** The active window's package name, or null. */
    fun activePackage(): String? {
        val root = rootInActiveWindow ?: return null
        return root.packageName?.toString()
    }

    /**
     * The active window's elements as protocol AXElement rows, in the pixels
     * of a `frameW` x `frameH` frame. Actionable and enabled first, at most
     * `max` rows. Never a password field or anything under one.
     */
    fun elements(frameW: Int, frameH: Int, max: Int = 150): JSONArray {
        val dm = resources.displayMetrics
        val screenW = dm.widthPixels.coerceAtLeast(1)
        val screenH = dm.heightPixels.coerceAtLeast(1)
        val root = rootInActiveWindow ?: return JSONArray()
        val rows = ArrayList<JSONObject>()
        val stack = ArrayDeque<AccessibilityNodeInfo>()
        stack.addLast(root)
        var seen = 0
        while (stack.isNotEmpty() && seen < 2000) {
            val node = stack.removeLast()
            seen += 1
            if (node.isPassword) continue // neither it nor its subtree is read
            val rect = Rect()
            node.getBoundsInScreen(rect)
            if (rect.width() > 1 && rect.height() > 1) {
                val role = role(node)
                val name = name(node)
                val value = if (node.isEditable) node.text?.toString() else null
                if (role.isNotEmpty()) {
                    val row = JSONObject()
                        .put("role", role)
                        .put("x", rect.left * frameW / screenW)
                        .put("y", rect.top * frameH / screenH)
                        .put("w", rect.width() * frameW / screenW)
                        .put("h", rect.height() * frameH / screenH)
                        .put("enabled", node.isEnabled)
                    if (!name.isNullOrEmpty()) row.put("title", name)
                    if (!value.isNullOrEmpty() && value != name) row.put("value", value)
                    rows.add(row)
                }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                stack.addLast(child)
            }
        }
        val actionable = rows.filter { ACTIONABLE.contains(it.getString("role")) }
        val rest = rows.filterNot { ACTIONABLE.contains(it.getString("role")) }
        val out = JSONArray()
        for (row in (actionable + rest).take(max)) out.put(row)
        return out
    }

    /** Take one screenshot; `done(null)` when Android refuses. Runs on the main thread. */
    fun screenshot(done: (Bitmap?) -> Unit) {
        takeScreenshot(
            android.view.Display.DEFAULT_DISPLAY,
            mainExecutor,
            object : TakeScreenshotCallback {
                override fun onSuccess(result: ScreenshotResult) {
                    val buffer = result.hardwareBuffer
                    val bitmap = try {
                        Bitmap.wrapHardwareBuffer(buffer, result.colorSpace)?.copy(Bitmap.Config.ARGB_8888, false)
                    } finally {
                        buffer.close()
                    }
                    done(bitmap)
                }

                override fun onFailure(errorCode: Int) {
                    done(null)
                }
            },
        )
    }

    private fun role(node: AccessibilityNodeInfo): String {
        val cls = node.className?.toString()?.substringAfterLast('.') ?: return ""
        return when (cls) {
            "Button" -> "button"
            "EditText", "AutoCompleteTextView" -> "text field"
            "TextView" -> "text"
            "ImageView", "ImageButton" -> "image"
            "CheckBox" -> "checkbox"
            "RadioButton" -> "radio button"
            "Switch", "ToggleButton" -> "switch"
            "SeekBar" -> "slider"
            "Spinner" -> "spinner"
            "RecyclerView", "ListView", "GridView" -> "list"
            "ScrollView", "NestedScrollView", "HorizontalScrollView" -> "scroll area"
            "WebView" -> "web area"
            "ViewGroup", "FrameLayout", "LinearLayout", "RelativeLayout", "ConstraintLayout" -> "group"
            else -> cls.lowercase()
        }
    }

    private fun name(node: AccessibilityNodeInfo): String? {
        val candidates = listOf(
            node.contentDescription?.toString(),
            node.hintText?.toString(),
            node.text?.toString(),
            node.viewIdResourceName?.substringAfterLast('/'),
        )
        return candidates.firstOrNull { !it.isNullOrBlank() }
    }
}
