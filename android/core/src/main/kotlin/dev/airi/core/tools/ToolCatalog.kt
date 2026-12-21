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
    )

    private val byName = all.associateBy { it.name }

    fun risk(name: String): ToolRisk? = byName[name]?.risk
}
