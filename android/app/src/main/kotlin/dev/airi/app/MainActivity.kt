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
import android.widget.ScrollView
import android.widget.TextView
import dev.airi.core.AiriMode
import dev.airi.core.policy.OwnerActivePolicy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Placeholder control screen. PR B replaces this with the real setup wizard. */
class MainActivity : Activity() {

    private lateinit var status: TextView
    private val app get() = application as AiriApp

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = app.settings
        requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), 0)

        val pad = (16 * resources.displayMetrics.density).toInt()
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
        }

        root.addView(label("Mode"))
        root.addView(radio(
            listOf("User mode (my phone)", "Agent mode (agent's own phone)"),
            if (settings.mode == AiriMode.USER) 0 else 1,
        ) { settings.mode = if (it == 0) AiriMode.USER else AiriMode.AGENT })

        root.addView(label("When I'm using the phone, agent UI actions should…"))
        val policies = OwnerActivePolicy.entries
        root.addView(radio(
            listOf("Wait until I stop (hold)", "Ask me first", "Be refused"),
            policies.indexOf(settings.ownerActivePolicy),
        ) { settings.ownerActivePolicy = policies[it] })

        status = TextView(this)
        root.addView(button("Open accessibility settings") {
            startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
        })
        root.addView(button("Start server") { AiriService.start(this); refresh() })
        root.addView(button("Stop server") { AiriService.stop(this); refresh() })
        root.addView(button("Pause / resume agent") { settings.paused = !settings.paused; refresh() })
        root.addView(button("Refresh") { refresh() })
        root.addView(status)
        setContentView(ScrollView(this).apply { addView(root) })
    }

    override fun onResume() {
        super.onResume()
        refresh()
    }

    private fun refresh() {
        val settings = app.settings
        val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)
        status.text = buildString {
            appendLine("Accessibility: " + if (AiriAccessibilityService.isConnected) "on" else "off")
            appendLine("Agent: " + if (settings.paused) "PAUSED" else "active")
            appendLine("Endpoint: http://127.0.0.1:8765/mcp")
            appendLine("Token: ${settings.token.take(6)}… (full pairing UI comes in the setup wizard)")
            appendLine()
            appendLine("Recent agent activity:")
            app.tools.audit.recent(25).forEach {
                appendLine("${fmt.format(Date(it.timeMs))}  ${it.tool}  ${it.outcome}  ${it.durationMs}ms")
            }
        }
    }

    private fun label(text: String) = TextView(this).apply { this.text = text; setPadding(0, 24, 0, 4) }

    private fun radio(options: List<String>, selected: Int, onSelect: (Int) -> Unit) = RadioGroup(this).apply {
        options.forEachIndexed { i, o -> addView(RadioButton(context).apply { id = i + 1; text = o }) }
        check(selected + 1)
        setOnCheckedChangeListener { _, checked -> onSelect(checked - 1) }
    }

    private fun button(label: String, onClick: () -> Unit) = Button(this).apply {
        text = label
        setOnClickListener { onClick() }
    }
}
