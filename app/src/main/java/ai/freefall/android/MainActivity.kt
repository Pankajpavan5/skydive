package ai.freefall.android

import android.app.Activity
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.provider.Settings
import android.text.InputType
import android.text.method.ScrollingMovementMethod
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import ai.freefall.android.ax.FreefallAccessibilityService
import ai.freefall.android.session.Session

/**
 * Freefall's Android command box: connect to a brain, ask for something,
 * watch the event log. The accessibility service provides the screen frames
 * and the element tree; without it nothing can be seen.
 */
class MainActivity : Activity() {
    private lateinit var brainUrl: EditText
    private lateinit var taskField: EditText
    private lateinit var logView: TextView
    private lateinit var connectButton: Button
    private lateinit var axStatus: TextView
    private var session: Session? = null
    private val lines = ArrayDeque<String>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pad = dp(14)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        brainUrl = EditText(this).apply {
            setText(DEFAULT_BRAIN)
            hint = "ws://127.0.0.1:8765/v1/session"
            inputType = InputType.TYPE_TEXT_VARIATION_URI
            setSingleLine()
        }
        root.addView(brainUrl, matchWidth())

        connectButton = Button(this).apply {
            text = "Connect"
            setOnClickListener { toggleConnection() }
        }
        root.addView(connectButton, matchWidth())

        axStatus = TextView(this).apply {
            textSize = 12f
            setPadding(0, dp(8), 0, 0)
        }
        root.addView(axStatus, matchWidth())

        root.addView(Button(this).apply {
            text = "Accessibility settings"
            setOnClickListener { startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)) }
        }, matchWidth())

        taskField = EditText(this).apply {
            hint = "Ask Freefall... (e.g. show me a dry run)"
            isEnabled = false
            setSingleLine()
        }
        root.addView(taskField, matchWidth().apply { topMargin = dp(8) })

        root.addView(Button(this).apply {
            text = "Send"
            setOnClickListener {
                val text = taskField.text.toString().trim()
                val s = session
                if (text.isEmpty()) return@setOnClickListener
                if (s == null) {
                    log("not connected")
                    return@setOnClickListener
                }
                s.sendTask(text)
                taskField.setText("")
            }
        }, matchWidth())

        logView = TextView(this).apply {
            textSize = 10f
            typeface = Typeface.MONOSPACE
            setTextColor(Color.DKGRAY)
            movementMethod = ScrollingMovementMethod()
            setPadding(dp(4), dp(8), dp(4), dp(8))
        }
        root.addView(
            logView,
            LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f).apply { topMargin = dp(8) },
        )

        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        val on = FreefallAccessibilityService.isEnabled()
        axStatus.text = if (on) "Accessibility: on" else "Accessibility: off - needed to read the screen"
        axStatus.setTextColor(if (on) Color.rgb(31, 169, 113) else Color.rgb(227, 54, 90))
    }

    private fun dp(v: Int): Int = (v * resources.displayMetrics.density).toInt()

    private fun matchWidth(): LinearLayout.LayoutParams =
        LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)

    private fun log(line: String) {
        runOnUiThread {
            lines.addLast(line)
            while (lines.size > 300) lines.removeFirst()
            logView.text = lines.joinToString("\n")
        }
    }

    private fun setConnected(on: Boolean) {
        runOnUiThread {
            connectButton.text = if (on) "Disconnect" else "Connect"
            taskField.isEnabled = on
        }
    }

    private fun toggleConnection() {
        val current = session
        if (current != null) {
            current.stop()
            session = null
            return
        }
        val url = brainUrl.text.toString().trim()
        val dm = resources.displayMetrics
        val s = Session(url, dm.widthPixels, dm.heightPixels, ::log, ::setConnected)
        session = s
        log("connecting to $url")
        Thread({
            try {
                s.start()
            } catch (e: Exception) {
                log("connect failed: ${e.message}")
                session = null
                runOnUiThread { setConnected(false) }
            }
        }, "freefall-connect").start()
    }

    companion object {
        const val DEFAULT_BRAIN = "ws://127.0.0.1:8765/v1/session"
    }
}
