package dev.airi.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.provider.Settings
import android.widget.Button
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import dev.airi.core.AiriMode

/** Placeholder setup screen. Step 2 replaces this with the real setup wizard. */
class MainActivity : Activity() {

    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = AiriSettings(this)
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        val modes = RadioGroup(this).apply {
            addView(RadioButton(context).apply { id = 1; text = "User mode (my phone)" })
            addView(RadioButton(context).apply { id = 2; text = "Agent mode (agent's own phone)" })
            check(if (settings.mode == AiriMode.USER) 1 else 2)
            setOnCheckedChangeListener { _, checked ->
                settings.mode = if (checked == 1) AiriMode.USER else AiriMode.AGENT
            }
        }
        status = TextView(this)

        root.addView(modes)
        root.addView(button("Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("Start server") { AiriService.start(this); refresh() })
        root.addView(button("Stop server") { AiriService.stop(this); refresh() })
        root.addView(status)
        setContentView(root)
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val settings = AiriSettings(this)
        status.text = buildString {
            appendLine("Accessibility: " + if (AiriAccessibilityService.isConnected) "on" else "off")
            appendLine("Endpoint: http://127.0.0.1:8765/mcp")
            appendLine("Token: ${settings.token.take(6)}… (shown in full once pairing UI exists)")
        }
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }
}
