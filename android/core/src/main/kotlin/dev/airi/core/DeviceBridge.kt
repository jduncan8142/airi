package dev.airi.core

/** Operating mode chosen during setup. See docs/ARCHITECTURE.md section 1. */
enum class AiriMode { USER, AGENT }

/**
 * Platform boundary. The Android app implements this; tests use a fake.
 * Grows as tool providers are added (screen, notifications, SMS, ...).
 */
interface DeviceBridge {
    val mode: AiriMode

    /** Snapshot for the `device_info` tool. Values must be JSON-primitive friendly. */
    suspend fun deviceInfo(): Map<String, Any?>
}
