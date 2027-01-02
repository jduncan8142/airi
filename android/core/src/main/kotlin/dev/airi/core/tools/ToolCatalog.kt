package dev.airi.core.tools

import dev.airi.core.policy.ToolRisk

data class ToolDef(val name: String, val risk: ToolRisk, val group: String)

/**
 * Every tool airi can expose, with its risk class. The policy settings screen lists these;
 * a test checks that registration and catalog stay in sync.
 */
object ToolCatalog {
    val all: List<ToolDef> = listOf(
        ToolDef("device_info", ToolRisk.READ, "Device"),
        ToolDef("screen_read", ToolRisk.READ, "Screen"),
        ToolDef("screen_screenshot", ToolRisk.READ, "Screen"),
        ToolDef("ui_wait", ToolRisk.READ, "Screen"),
        ToolDef("ui_tap", ToolRisk.UI_ACTION, "Screen"),
        ToolDef("ui_type", ToolRisk.UI_ACTION, "Screen"),
        ToolDef("ui_swipe", ToolRisk.UI_ACTION, "Screen"),
        ToolDef("ui_scroll", ToolRisk.UI_ACTION, "Screen"),
        ToolDef("ui_key", ToolRisk.UI_ACTION, "Screen"),
        ToolDef("app_list", ToolRisk.READ, "Apps"),
        ToolDef("app_launch", ToolRisk.UI_ACTION, "Apps"),
        ToolDef("notifications_list", ToolRisk.READ, "Notifications"),
        ToolDef("notification_open", ToolRisk.UI_ACTION, "Notifications"),
        ToolDef("notification_reply", ToolRisk.SENSITIVE, "Notifications"),
        ToolDef("notification_action", ToolRisk.SENSITIVE, "Notifications"),
        ToolDef("notification_dismiss", ToolRisk.MODIFY, "Notifications"),
        ToolDef("sms_threads", ToolRisk.READ, "SMS"),
        ToolDef("sms_read", ToolRisk.READ, "SMS"),
        ToolDef("sms_send", ToolRisk.SENSITIVE, "SMS"),
        ToolDef("contacts_search", ToolRisk.READ, "Phone"),
        ToolDef("contact_recent", ToolRisk.READ, "Phone"),
        ToolDef("call_log", ToolRisk.READ, "Phone"),
        ToolDef("call_dial", ToolRisk.CRITICAL, "Phone"),
        ToolDef("location_get", ToolRisk.READ, "Location"),
        ToolDef("trips_list", ToolRisk.READ, "Trips"),
        ToolDef("trips_set", ToolRisk.MODIFY, "Trips"),
        ToolDef("files_list", ToolRisk.READ, "Files"),
        ToolDef("files_read", ToolRisk.READ, "Files"),
        ToolDef("files_search", ToolRisk.READ, "Files"),
        ToolDef("files_write", ToolRisk.SENSITIVE, "Files"),
    )

    private val byName = all.associateBy { it.name }

    fun risk(name: String): ToolRisk? = byName[name]?.risk
}
