package dev.airi.app

import android.app.AlertDialog
import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.widget.CheckBox
import android.widget.EditText
import android.widget.LinearLayout
import dev.airi.app.data.AndroidLocationController
import dev.airi.app.triggers.GooglePlaces
import dev.airi.core.policy.Decision
import dev.airi.core.tools.ToolCatalog
import dev.airi.core.tools.resolveRecipient
import dev.airi.core.triggers.ClaudeTask
import dev.airi.core.triggers.FireResult
import dev.airi.core.triggers.Place
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

/** Location triggers: places, the Claude task they start, and what that run may use. */
class TriggersActivity : UiActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val triggers get() = app.triggers
    private val config get() = app.triggers.config
    private var editing = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        if (!editing) {
            triggers.reload() // a permission may have been granted meanwhile
            refreshSoon()
        }
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    @Deprecated("Deprecated in Java")
    override fun onBackPressed() {
        if (editing) render() else @Suppress("DEPRECATION") super.onBackPressed()
    }

    private fun refreshSoon() = window.decorView.postDelayed({ if (!editing && !isDestroyed) render() }, 500)

    private fun changed() {
        triggers.reload()
        render()
        refreshSoon()
    }

    private fun render() {
        editing = false
        page {
            title("Location triggers")
            body("When you arrive at or leave a place, airi starts your Claude task. Claude gets the place's name, arrived or left, and the time. It is never sent the coordinates.")
            body("Status: ${triggers.status}")
            button(if (config.enabled) "Turn triggers off" else "Turn triggers on") { config.enabled = !config.enabled; changed() }
            if (!triggers.hasPermission()) {
                button("Allow location all the time") { startActivity(Intent(this@TriggersActivity, DataAccessActivity::class.java)) }
            }

            title("Places")
            val places = config.places
            if (places.isEmpty()) body("None yet.")
            for (p in places) {
                val on = listOfNotNull("arrive".takeIf { p.onArrive }, "leave".takeIf { p.onLeave }).joinToString(" and ")
                button("${p.name}: $on, ${p.radiusM} m") { editPlace(p) }
            }
            button("Add a place") { editPlace(null) }

            title("Claude task")
            val task = config.task
            if (task == null) {
                body("Create a scheduled task at claude.ai/code/routines, add an API trigger, and paste its URL and token here. See docs/TRIGGERS.md.")
                button("Set the task") { editTask() }
            } else {
                body("Set: ${task.url.substringAfter("/routines/").substringBefore('/')}")
                button("Send a test") { test() }
                button("Remove the task") { config.task = null; changed() }
            }

            title("What a triggered run may use")
            val token = config.limitedToken
            body(
                "Triggered runs get their own token. It opens only the tools you pick, and only for an hour after a trigger or test. " +
                    "Your Tool permissions still apply, so anything set to ask still asks you.",
            )
            body("Tools: ${config.limitedTools.sorted().joinToString().ifEmpty { "none" }}")
            button("Choose tools") { chooseTools() }
            val people = config.people
            body("People it may text or look up: ${people.entries.joinToString { "${it.value} (${it.key})" }.ifEmpty { "nobody" }}")
            button("Add a person") { addPerson() }
            for ((number, label) in people) button("Remove $label") { config.people = config.people - number; render() }
            if (token == null) {
                button("Create the limited token") { config.newLimitedToken(); render() }
            } else {
                button("Copy the limited token") { copy("Limited token", token) }
                button("Replace the limited token") { config.newLimitedToken(); render() }
                button("Delete the limited token") { config.deleteLimitedToken(); render() }
            }

            title("How places are detected")
            if (config.useGoogle) {
                body("Google Play services is on. Google's location service on this phone watches your places.")
                button("Stop using Google Play services") { config.useGoogle = false; changed() }
            } else {
                body(
                    "Android's own location service. airi does not use Google Play services. On phones that include Google's services, " +
                        "Android itself may still get positions from Google; the phone's Location settings control that.",
                )
                if (GooglePlaces.available(this@TriggersActivity)) {
                    button("Use Google Play services instead…") { askGoogle() }
                } else {
                    body("Google Play services isn't available on this phone. Triggers work without it.")
                }
            }

            title("Recent triggers")
            val fmt = SimpleDateFormat("MMM d HH:mm", Locale.US)
            mono(config.events.take(20).joinToString("\n") { "${fmt.format(Date(it.timeMs))}  ${it.place}  ${it.what}  ${it.outcome}" }.ifEmpty { "none yet" })
        }
    }

    private fun askGoogle() {
        AlertDialog.Builder(this)
            .setTitle("Use Google Play services?")
            .setMessage(
                "This is optional. It may use less battery.\n\n" +
                    "airi will give the coordinates and radius of your places to Google Play services on this phone, which then watches them. " +
                    "Google's own privacy terms apply to that service.\n\n" +
                    "You can switch back at any time.",
            )
            .setPositiveButton("Use Google") { _, _ -> config.useGoogle = true; changed() }
            .setNegativeButton("Keep it off", null)
            .show()
    }

    private fun LinearLayout.field(label: String, value: String, type: Int): EditText {
        body(label)
        return add(EditText(context).apply { setText(value); inputType = type; isSingleLine = true })
    }

    private fun LinearLayout.check(label: String, on: Boolean) = add(CheckBox(context).apply { text = label; isChecked = on })

    private fun editPlace(old: Place?) {
        editing = true
        val decimal = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or InputType.TYPE_NUMBER_FLAG_SIGNED
        page {
            title(if (old == null) "Add a place" else "Edit place")
            val name = field("Name (this is what Claude sees)", old?.name.orEmpty(), InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
            val lat = field("Latitude", old?.latitude?.toString().orEmpty(), decimal)
            val lon = field("Longitude", old?.longitude?.toString().orEmpty(), decimal)
            val here = body("")
            button("Use where I am now") {
                here.text = "Finding you…"
                scope.launch {
                    here.text = try {
                        val fix = withContext(Dispatchers.IO) { AndroidLocationController(applicationContext).get(true, 30_000, false) }
                        lat.setText(fix.latitude.toString())
                        lon.setText(fix.longitude.toString())
                        "Found, accurate to ${fix.accuracyM?.toInt() ?: "?"} m" + if (fix.lastKnownFallback) " (an older position; check it)" else ""
                    } catch (e: Exception) {
                        "⚠️ ${e.message}"
                    }
                }
            }
            val radius = field("Radius in metres (${Place.MIN_RADIUS_M} or more; 200 works well)", (old?.radiusM ?: 200).toString(), InputType.TYPE_CLASS_NUMBER)
            val arrive = check("When I arrive", old?.onArrive ?: true)
            val leave = check("When I leave", old?.onLeave ?: false)
            val cooldown = field("Wait at least this many minutes before repeating", (old?.cooldownMin ?: 30).toString(), InputType.TYPE_CLASS_NUMBER)
            val error = body("")
            button("Save") {
                try {
                    val p = Place(
                        old?.id ?: UUID.randomUUID().toString(),
                        name.text.toString().trim(),
                        requireNotNull(lat.text.toString().toDoubleOrNull()) { "Enter a latitude" },
                        requireNotNull(lon.text.toString().toDoubleOrNull()) { "Enter a longitude" },
                        requireNotNull(radius.text.toString().toIntOrNull()) { "Enter a radius" },
                        arrive.isChecked, leave.isChecked,
                        requireNotNull(cooldown.text.toString().toIntOrNull()) { "Enter a cooldown" },
                    )
                    val moved = old != null && (old.latitude != p.latitude || old.longitude != p.longitude || old.radiusM != p.radiusM)
                    if (moved) config.sides = config.sides - p.id
                    config.places = if (old == null) config.places + p else config.places.map { if (it.id == p.id) p else it }
                    changed()
                } catch (e: IllegalArgumentException) {
                    error.text = "⚠️ ${e.message}"
                }
            }
            if (old != null) {
                button("Delete") {
                    config.places = config.places.filter { it.id != old.id }
                    config.sides = config.sides - old.id
                    changed()
                }
            }
            button("Cancel") { render() }
        }
    }

    private fun editTask() {
        editing = true
        page {
            title("Claude task")
            val url = field("Fire URL", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI)
            val token = field("Token", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD)
            val error = body("")
            button("Save") {
                try {
                    config.task = ClaudeTask(url.text.toString(), token.text.toString())
                    changed()
                } catch (e: IllegalArgumentException) {
                    error.text = "⚠️ ${e.message}"
                }
            }
            button("Cancel") { render() }
        }
    }

    private fun addPerson() {
        editing = true
        page {
            title("Add a person")
            body("Triggered runs can text this person without asking you. Each text shows a notification on this phone.")
            val who = field("Contact name or phone number", "", InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_CAP_WORDS)
            val error = body("")
            button("Add") {
                val name = who.text.toString().trim()
                scope.launch {
                    try {
                        val number = withContext(Dispatchers.IO) { resolveRecipient(name, app.tools.bridge.contacts) }
                        config.people = config.people + (number to name)
                        render()
                    } catch (e: Exception) {
                        error.text = "⚠️ ${e.message}"
                    }
                }
            }
            button("Cancel") { render() }
        }
    }

    private fun chooseTools() {
        editing = true
        page {
            title("Tools for triggered runs")
            body("Pick as few as your task needs. Screen actions also show Claude what is on the screen, and they and notification replies can reach people who aren't on your list. A run can read messages that other people wrote, so think twice before combining reading with sending.")
            val chosen = config.limitedTools
            val boxes = mutableMapOf<String, CheckBox>()
            for ((group, defs) in ToolCatalog.all.groupBy { it.group }) {
                body(group)
                for (d in defs) {
                    val note = when (app.tools.policy.decisionFor(d.name, d.risk)) {
                        Decision.CONFIRM -> " (asks you)"
                        Decision.DENY -> " (denied in Tool permissions)"
                        Decision.ALLOW -> ""
                    }
                    boxes[d.name] = check(d.name + note, d.name in chosen)
                }
            }
            button("Save") { config.limitedTools = boxes.filterValues { it.isChecked }.keys.toSet(); render() }
            button("Cancel") { render() }
        }
    }

    private fun test() {
        scope.launch {
            val r = withContext(Dispatchers.IO) { triggers.test() }
            if (isDestroyed) return@launch
            AlertDialog.Builder(this@TriggersActivity)
                .setTitle(if (r is FireResult.Started) "Claude started" else "That didn't work")
                .setMessage(
                    when (r) {
                        is FireResult.Started -> r.sessionUrl ?: "The run has started."
                        is FireResult.Failed -> if (config.enabled) r.reason else "Turn triggers on first."
                    },
                )
                .setPositiveButton("OK", null)
                .show()
            if (!editing) render()
        }
    }
}
