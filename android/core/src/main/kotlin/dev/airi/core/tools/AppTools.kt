package dev.airi.core.tools

import dev.airi.core.AiriToolException
import dev.airi.core.AppInfo
import dev.airi.core.policy.ToolRisk
import io.modelcontextprotocol.kotlin.sdk.server.Server
import kotlinx.coroutines.delay

/** Resolves a package name or a human app name to one app, or explains the ambiguity. */
fun resolveApp(apps: List<AppInfo>, query: String): AppInfo {
    val q = query.trim().lowercase()
    apps.firstOrNull { it.packageName.lowercase() == q }?.let { return it }
    val tiers = listOf<(AppInfo) -> Boolean>(
        { it.label.lowercase() == q },
        { it.label.lowercase().startsWith(q) },
        { it.label.lowercase().contains(q) || it.packageName.lowercase().contains(q) },
    )
    for (tier in tiers) {
        val hits = apps.filter(tier)
        if (hits.size == 1) return hits.single()
        if (hits.size > 1) {
            throw AiriToolException(
                "AMBIGUOUS",
                "'$query' matches: " + hits.take(10).joinToString { "${it.label} (${it.packageName})" },
            )
        }
    }
    throw AiriToolException("NOT_FOUND", "No launchable app matches '$query'")
}

fun Server.registerAppTools(ctx: ToolContext) {
    val apps = ctx.bridge.apps

    airiTool(
        ctx, "app_list", "List apps",
        "Lists launchable apps as 'label (package)' lines.",
        ToolRisk.READ,
        schema { string("filter", "Only apps whose label or package contains this") },
    ) { args ->
        val f = args.string("filter")?.lowercase()
        val list = apps.listLaunchable()
            .filter { f == null || it.label.lowercase().contains(f) || it.packageName.lowercase().contains(f) }
            .sortedBy { it.label.lowercase() }
        text(list.joinToString("\n") { "${it.label} (${it.packageName})" }.ifEmpty { "no apps match" })
    }

    airiTool(
        ctx, "app_launch", "Launch app",
        "Opens an app by package name or by its name (fuzzy). Returns a screen observation when the " +
            "accessibility service is on.",
        ToolRisk.UI_ACTION,
        schema {
            string("app", "Package name (com.android.chrome) or app name (Chrome)", req = true)
            boolean("observe", "Return a screen observation after launch (default true)")
        },
        summary = { a -> "launch ${a.string("app")}" },
    ) { args ->
        val app = resolveApp(apps.listLaunchable(), args.requireString("app"))
        apps.launch(app.packageName)
        val screen = ctx.bridge.screen
        if (screen == null || args.bool("observe") == false) return@airiTool text("launched ${app.label} (${app.packageName})")
        delay(maxOf(ctx.settleMs, 800))
        text("launched ${app.label} (${app.packageName})\n" + ctx.observe(screen).second)
    }
}
