package dev.airi.app

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlertDialog
import android.bluetooth.BluetoothManager
import android.content.Intent
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import dev.airi.core.trips.Home
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Automatic navigation: the car, home, the trip list and the planning run's token. */
class TripsActivity : UiActivity() {

    private val trips get() = app.trips
    private val config get() = app.trips.config

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render()
    }

    override fun onResume() {
        super.onResume()
        trips.reload() // a permission may have been granted meanwhile
        refreshSoon()
    }

    private fun refreshSoon() = window.decorView.postDelayed({ if (!isDestroyed) render() }, 500)

    private fun changed() {
        trips.reload()
        render()
        refreshSoon()
    }

    private fun render() {
        page {
            title("Automatic navigation")
            body(
                "When you drive off to a place you haven't been before, or from one, airi opens directions. " +
                    "Below 40% battery and not charging, it asks first.",
            )
            body("Status: ${trips.status}")
            if (config.lastEvent.isNotEmpty()) body("Last: ${config.lastEvent}")
            button(if (config.enabled) "Turn off" else "Turn on…") { if (config.enabled) { config.enabled = false; changed() } else askOn() }
            if (!trips.hasLocation()) {
                button("Allow location all the time") { startActivity(Intent(this@TripsActivity, DataAccessActivity::class.java)) }
            }

            title("Your car")
            body(config.car?.let { "${it.second}. When it connects, airi knows you're about to drive." }
                ?: "Not set. airi then waits until it sees you moving at driving speed, which can take a few minutes.")
            button("Choose the car's Bluetooth") { chooseCar() }
            if (config.car != null) button("Remove the car") { config.car = null; changed() }

            title("Home")
            body(config.home?.address ?: "Not set. With a home address, airi offers directions home when you leave a new place.")
            button("Set home address") { editHome() }
            if (config.home != null) {
                button("Remove home") { config.home = null; changed() }
                button("Test: open directions home now") { trips.testDirections(); refreshSoon() }
            }

            title("Upcoming trips")
            val fmt = SimpleDateFormat("EEE MMM d HH:mm", Locale.US)
            val now = System.currentTimeMillis()
            val list = config.trips.filter { it.startsMs > now - 7_200_000 }.sortedBy { it.startsMs }
            mono(list.joinToString("\n") { "${fmt.format(Date(it.startsMs))}  ${it.title}\n  ${it.address}" }.ifEmpty { "none yet" })
            if (list.isNotEmpty()) button("Clear trips") { config.trips = emptyList(); render() }

            title("Planning with Claude")
            body("A Claude scheduled task can read your calendar and send trips here. Its token can only see and change this trip list. See docs/NAVIGATION.md.")
            val token = config.planningToken
            if (token == null) {
                button("Create the planning token") { config.newPlanningToken(); render() }
            } else {
                button("Copy the planning token") { copy("Planning token", token) }
                button("Replace the planning token") { config.newPlanningToken(); render() }
                button("Delete the planning token") { config.deletePlanningToken(); render() }
            }

            title("Places you've been")
            body("${config.stops.size} remembered, encrypted on this phone. Claude can't see them. At first every place counts as new.")
            button("Forget them all") { trips.forgetStops(); refreshSoon() }
        }
    }

    private fun askOn() {
        AlertDialog.Builder(this)
            .setTitle("Turn on automatic navigation?")
            .setMessage(
                "airi will remember the places where you stop, encrypted on this phone.\n\n" +
                    "Destination addresses go to Google Maps, or to another maps app if you don't have it, and to this phone's address lookup, " +
                    "which Google provides on most phones. Their own privacy terms apply.",
            )
            .setPositiveButton("Turn on") { _, _ -> config.enabled = true; changed() }
            .setNegativeButton("Cancel", null)
            .show()
    }

    @SuppressLint("MissingPermission") // checked by hasBluetooth
    private fun chooseCar() {
        if (Build.VERSION.SDK_INT >= 31 && !trips.hasBluetooth()) {
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT), 1)
            return
        }
        val paired = getSystemService(BluetoothManager::class.java)?.adapter?.bondedDevices.orEmpty().sortedBy { it.name.orEmpty() }
        val dialog = AlertDialog.Builder(this).setTitle("Which one is your car?").setNegativeButton("Cancel", null)
        if (paired.isEmpty()) {
            dialog.setMessage("No paired devices found. Turn Bluetooth on and pair the car first.")
        } else {
            dialog.setItems(paired.map { it.name ?: it.address }.toTypedArray()) { _, i ->
                config.car = paired[i].address to (paired[i].name ?: "your car")
                changed()
            }
        }
        dialog.show()
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (trips.hasBluetooth()) chooseCar()
    }

    private fun editHome() {
        val field = EditText(this).apply {
            setText(config.home?.address.orEmpty())
            hint = "Street, town"
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_POSTAL_ADDRESS
        }
        AlertDialog.Builder(this)
            .setTitle("Home address")
            .setView(field)
            .setPositiveButton("Save") { _, _ ->
                config.home = field.text.toString().trim().ifEmpty { null }?.let { Home(it, null) }
                changed()
            }
            .setNegativeButton("Cancel", null)
            .show()
    }
}
