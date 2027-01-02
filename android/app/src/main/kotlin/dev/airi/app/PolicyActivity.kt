package dev.airi.app

import android.os.Bundle
import android.widget.ArrayAdapter
import android.widget.LinearLayout
import android.widget.Spinner
import android.widget.TextView
import android.widget.AdapterView
import android.view.View
import dev.airi.core.policy.Decision
import dev.airi.core.tools.ToolCatalog

/** Per-tool allow / confirm / deny overrides on top of the mode defaults. */
class PolicyActivity : UiActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val s = app.settings
        val engine = app.tools.policy
        val choices = listOf("Default") + Decision.entries.map { it.name.lowercase().replaceFirstChar(Char::uppercase) }
        page {
            title("Tool permissions")
            body("Default follows the ${s.mode.name.lowercase()} mode. Denied tools are hidden from agents entirely.")
            for ((group, defs) in ToolCatalog.all.groupBy { it.group }) {
                body(group)
                for (def in defs) {
                    val row = LinearLayout(context).apply { orientation = LinearLayout.HORIZONTAL }
                    val default = engine.defaultDecision(s.mode, def.risk, def.name).name.lowercase()
                    row.addView(
                        TextView(context).apply { text = "${def.name}\n(${def.risk.name.lowercase()}, default $default)" },
                        LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f),
                    )
                    val spinner = Spinner(context).apply {
                        adapter = ArrayAdapter(context, android.R.layout.simple_spinner_dropdown_item, choices)
                        setSelection(s.overrides[def.name]?.let { it.ordinal + 1 } ?: 0)
                        onItemSelectedListener = object : AdapterView.OnItemSelectedListener {
                            override fun onItemSelected(p: AdapterView<*>?, v: View?, pos: Int, id: Long) {
                                val o = s.overrides.toMutableMap()
                                if (pos == 0) o.remove(def.name) else o[def.name] = Decision.entries[pos - 1]
                                s.overrides = o
                            }

                            override fun onNothingSelected(p: AdapterView<*>?) = Unit
                        }
                    }
                    row.addView(spinner)
                    add(row)
                }
            }
            body("Critical tools (calls, payments) always ask, even if set to Allow.")
        }
    }
}
