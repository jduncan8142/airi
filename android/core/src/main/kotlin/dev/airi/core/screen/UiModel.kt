package dev.airi.core.screen

data class Bounds(val left: Int, val top: Int, val right: Int, val bottom: Int) {
    val centerX: Int get() = (left + right) / 2
    val centerY: Int get() = (top + bottom) / 2
    val width: Int get() = right - left
    val height: Int get() = bottom - top
    val isEmpty: Boolean get() = width <= 0 || height <= 0
}

/** One pruned, agent-facing UI element. [ref] is only valid for the snapshot's epoch. */
data class UiNode(
    val ref: Int,
    val depth: Int,
    val className: String,
    val text: String? = null,
    val description: String? = null,
    val hint: String? = null,
    val viewId: String? = null,
    val bounds: Bounds,
    val clickable: Boolean = false,
    val longClickable: Boolean = false,
    val editable: Boolean = false,
    val scrollable: Boolean = false,
    val checkable: Boolean = false,
    val checked: Boolean = false,
    val focused: Boolean = false,
    val selected: Boolean = false,
    val enabled: Boolean = true,
    val password: Boolean = false,
)

data class UiWindow(
    val type: String, // application, input_method, system, accessibility_overlay, split_divider
    val packageName: String?,
    val title: String?,
    val active: Boolean,
    val nodes: List<UiNode>,
)

data class ScreenSnapshot(
    val epoch: Long,
    val packageName: String?,
    val activity: String?,
    val width: Int,
    val height: Int,
    val windows: List<UiWindow>,
    val truncated: Boolean = false,
) {
    val nodes: List<UiNode> get() = windows.flatMap { it.nodes }

    fun node(ref: Int): UiNode? = nodes.firstOrNull { it.ref == ref }
}

/** Short Android class name: android.widget.EditText -> EditText. */
fun shortClass(className: String): String = className.substringAfterLast('.')

private fun String.clip(max: Int): String =
    replace('\n', ' ').let { if (it.length > max) it.take(max - 1) + "…" else it }

/**
 * Compact, token-cheap text rendering of a snapshot. Format:
 * ```
 * [app] com.example  [activity] MainActivity  [epoch] 7  [screen] 1080x2400
 * [window] application com.example (active)
 *   #3 EditText "Search" hint="Type here" focused editable @540,200
 * ```
 */
fun ScreenSnapshot.toCompactText(maxText: Int = 120, includeCoords: Boolean = true): String = buildString {
    append("[app] ").append(packageName ?: "?")
    activity?.let { append("  [activity] ").append(shortClass(it)) }
    append("  [epoch] ").append(epoch)
    append("  [screen] ").append(width).append('x').append(height)
    appendLine()
    for (w in windows) {
        append("[window] ").append(w.type)
        w.packageName?.let { append(' ').append(it) }
        w.title?.takeIf { it.isNotBlank() }?.let { append(" \"").append(it.clip(40)).append('"') }
        if (w.active) append(" (active)")
        appendLine()
        for (n in w.nodes) {
            repeat(n.depth + 1) { append("  ") }
            append('#').append(n.ref).append(' ').append(shortClass(n.className))
            val label = when {
                n.password -> "•••"
                !n.text.isNullOrBlank() -> n.text
                else -> null
            }
            label?.let { append(" \"").append(it.clip(maxText)).append('"') }
            n.description?.takeIf { it.isNotBlank() && it != n.text }?.let {
                append(" desc=\"").append(it.clip(maxText)).append('"')
            }
            n.hint?.takeIf { it.isNotBlank() && it != n.text }?.let {
                append(" hint=\"").append(it.clip(60)).append('"')
            }
            n.viewId?.let { append(" id=").append(it.substringAfter(":id/")) }
            if (n.focused) append(" focused")
            if (n.selected) append(" selected")
            if (n.checkable) append(if (n.checked) " checked" else " unchecked")
            if (n.clickable) append(" clickable")
            if (n.longClickable) append(" long-clickable")
            if (n.editable) append(" editable")
            if (n.scrollable) append(" scrollable")
            if (!n.enabled) append(" disabled")
            if (includeCoords) append(" @").append(n.bounds.centerX).append(',').append(n.bounds.centerY)
            appendLine()
        }
    }
    if (truncated) appendLine("[truncated] more elements exist; use filter or scroll")
}

/** Keep only nodes (and their window) whose text, description, hint or id contains [query]. */
fun ScreenSnapshot.filtered(query: String): ScreenSnapshot {
    val q = query.lowercase()
    fun UiNode.matches() = listOfNotNull(text.takeUnless { password }, description, hint, viewId)
        .any { it.lowercase().contains(q) }
    return copy(
        windows = windows.map { w -> w.copy(nodes = w.nodes.filter { it.matches() }.map { it.copy(depth = 0) }) }
            .filter { it.nodes.isNotEmpty() },
    )
}
