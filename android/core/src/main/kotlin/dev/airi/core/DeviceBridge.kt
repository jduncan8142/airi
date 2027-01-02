package dev.airi.core

import dev.airi.core.data.ContactsController
import dev.airi.core.data.FileController
import dev.airi.core.data.LocationController
import dev.airi.core.data.NotificationController
import dev.airi.core.data.PhoneController
import dev.airi.core.data.SmsController
import dev.airi.core.screen.ScreenSnapshot
import dev.airi.core.trips.TripController

/** Operating mode chosen during setup. See docs/ARCHITECTURE.md section 1. */
enum class AiriMode { USER, AGENT }

/**
 * Platform boundary. The Android app implements this; tests use a fake.
 * Grows as tool providers are added (notifications, SMS, ...).
 */
interface DeviceBridge {
    val mode: AiriMode

    /** Snapshot for the `device_info` tool. Values must be JSON-primitive friendly. */
    suspend fun deviceInfo(): Map<String, Any?>

    /** Null when the accessibility service is not enabled; screen/ui tools are hidden then. */
    val screen: ScreenController?

    val apps: AppController

    // Data providers: null when the needed permission is missing, which hides their tools.
    val notifications: NotificationController? get() = null
    val sms: SmsController? get() = null
    val contacts: ContactsController? get() = null
    val phone: PhoneController? get() = null
    val location: LocationController? get() = null
    val files: FileController? get() = null

    /** Null unless the owner turned automatic navigation on. */
    val trips: TripController? get() = null

    /** Whether the phone is on any call, including internet calls. Null when unknown. */
    val inCall: Boolean? get() = null

    /** Shows the owner a notification about something a triggered run did. */
    fun notifyOwner(title: String, text: String) = Unit
}

/** Thrown by controllers; surfaced to the agent as `isError` results with [code]. */
open class AiriToolException(val code: String, message: String) : Exception(message)

enum class GlobalKey { BACK, HOME, RECENTS, NOTIFICATIONS, QUICK_SETTINGS, LOCK_SCREEN, SCREENSHOT }

enum class ScrollDirection { UP, DOWN, LEFT, RIGHT }

sealed interface TapTarget {
    data class Ref(val ref: Int) : TapTarget
    data class Point(val x: Int, val y: Int) : TapTarget
}

/** A captured JPEG plus its size and the full screen size, for coordinate mapping. */
class Screenshot(val jpeg: ByteArray, val width: Int, val height: Int, val screenWidth: Int, val screenHeight: Int)

interface ScreenController {
    /**
     * Captures the current UI. Implementations assign fresh refs and a new, strictly
     * increasing epoch, and remember the ref -> live node mapping for that epoch only.
     */
    suspend fun snapshot(maxNodes: Int = 400): ScreenSnapshot

    /** JPEG, longest edge scaled to [maxEdge]. Draws ref boxes when [annotate] is given. */
    suspend fun screenshot(maxEdge: Int, quality: Int, annotate: ScreenSnapshot?): Screenshot

    /**
     * A tiny grayscale thumbnail of the current frame (row-major, values 0-255), used to detect
     * when animations have stopped. Null when the implementation can't capture frames.
     */
    suspend fun frameThumb(): IntArray? = null

    /**
     * Screenshot right after a stability check. Implementations may reuse the frame captured by
     * the last [frameThumb] call, if it is recent, instead of capturing again.
     */
    suspend fun settledScreenshot(maxEdge: Int, quality: Int): Screenshot = screenshot(maxEdge, quality, null)

    /** Refs passed to these methods have already been checked against the latest epoch. */
    suspend fun tap(target: TapTarget, longPress: Boolean)
    suspend fun type(text: String, ref: Int?, clear: Boolean, submit: Boolean)
    suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long)
    suspend fun scroll(direction: ScrollDirection, ref: Int?)
    suspend fun key(key: GlobalKey)
}

data class AppInfo(val packageName: String, val label: String)

interface AppController {
    suspend fun listLaunchable(): List<AppInfo>
    suspend fun launch(packageName: String)
}
