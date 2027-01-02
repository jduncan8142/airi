package dev.airi.app

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.os.SystemClock
import android.graphics.Rect
import android.os.Bundle
import android.view.Display
import android.view.WindowManager
import android.view.accessibility.AccessibilityNodeInfo
import android.view.accessibility.AccessibilityNodeInfo.AccessibilityAction
import android.view.accessibility.AccessibilityWindowInfo
import dev.airi.core.AiriToolException
import dev.airi.core.GlobalKey
import dev.airi.core.ScreenController
import dev.airi.core.Screenshot
import dev.airi.core.ScrollDirection
import dev.airi.core.TapTarget
import dev.airi.core.screen.Bounds
import dev.airi.core.screen.ScreenSnapshot
import dev.airi.core.screen.UiNode
import dev.airi.core.screen.UiWindow
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.util.concurrent.Executors
import java.util.concurrent.atomic.AtomicLong
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException
import kotlin.math.max

/** [ScreenController] backed by [AiriAccessibilityService]. Process-wide singleton. */
object AndroidScreenController : ScreenController {

    private val epochCounter = AtomicLong(0)

    /** ref -> live node for the latest epoch only. */
    @Volatile
    private var refs: Map<Int, AccessibilityNodeInfo> = emptyMap()
    private val shotExecutor = Executors.newSingleThreadExecutor()

    private fun svc(): AiriAccessibilityService = AiriAccessibilityService.instance
        ?: throw AiriToolException("NO_ACCESSIBILITY", "The airi accessibility service is not enabled")

    // ---------------------------------------------------------------- observation

    override suspend fun snapshot(maxNodes: Int): ScreenSnapshot = withContext(Dispatchers.Default) {
        val svc = svc()
        val newRefs = HashMap<Int, AccessibilityNodeInfo>()
        var next = 1
        var truncated = false

        val windows = svc.windows
            .filter { it.type != AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY }
            .sortedWith(compareByDescending<AccessibilityWindowInfo> { it.type == AccessibilityWindowInfo.TYPE_APPLICATION }.thenByDescending { it.layer })

        val uiWindows = windows.mapNotNull { w ->
            val root = w.root ?: return@mapNotNull null
            val nodes = ArrayList<UiNode>()
            fun visit(n: AccessibilityNodeInfo, depth: Int) {
                if (!n.isVisibleToUser) return
                val include = isInteresting(n)
                var childDepth = depth
                if (include) {
                    if (next > maxNodes) {
                        truncated = true
                        return
                    }
                    val ref = next++
                    newRefs[ref] = n
                    nodes += n.toUiNode(ref, depth)
                    childDepth = depth + 1
                }
                for (i in 0 until n.childCount) n.getChild(i)?.let { visit(it, childDepth) }
            }
            visit(root, 0)
            UiWindow(
                type = windowType(w.type),
                packageName = root.packageName?.toString(),
                title = w.title?.toString(),
                active = w.isActive,
                nodes = nodes,
            )
        }

        val metrics = svc.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds
        val active = svc.rootInActiveWindow?.packageName?.toString()
        refs = newRefs
        ScreenSnapshot(
            epoch = epochCounter.incrementAndGet(),
            packageName = active,
            // The class name only updates on some window events (launchers and the lock screen
            // often send generic view classes), so drop it once another package has focus.
            activity = svc.currentActivity?.takeIf { svc.currentActivityPackage == active },
            width = metrics.width(),
            height = metrics.height(),
            windows = uiWindows,
            truncated = truncated,
        )
    }

    private fun isInteresting(n: AccessibilityNodeInfo): Boolean =
        n.isClickable || n.isLongClickable || n.isEditable || n.isScrollable || n.isCheckable ||
            !n.text.isNullOrBlank() || !n.contentDescription.isNullOrBlank()

    private fun AccessibilityNodeInfo.toUiNode(ref: Int, depth: Int): UiNode {
        val r = Rect().also { getBoundsInScreen(it) }
        val hint = hintText?.toString()
        val txt = if (isShowingHintText) null else text?.toString()
        return UiNode(
            ref = ref,
            depth = depth,
            className = className?.toString() ?: "View",
            text = if (isPassword) null else txt,
            description = contentDescription?.toString(),
            hint = hint,
            viewId = viewIdResourceName,
            bounds = Bounds(r.left, r.top, r.right, r.bottom),
            clickable = isClickable,
            longClickable = isLongClickable,
            editable = isEditable,
            scrollable = isScrollable,
            checkable = isCheckable,
            checked = isChecked,
            focused = isFocused,
            selected = isSelected,
            enabled = isEnabled,
            password = isPassword,
        )
    }

    private fun windowType(t: Int) = when (t) {
        AccessibilityWindowInfo.TYPE_APPLICATION -> "application"
        AccessibilityWindowInfo.TYPE_INPUT_METHOD -> "keyboard"
        AccessibilityWindowInfo.TYPE_SYSTEM -> "system"
        AccessibilityWindowInfo.TYPE_SPLIT_SCREEN_DIVIDER -> "divider"
        else -> "other"
    }

    /** Last full frame from frameThumb, reused by an immediately following screenshot. */
    private var lastFrame: Bitmap? = null
    private var lastFrameAt = 0L
    private val frameLock = Any()

    private fun takeCachedFrame(maxAgeMs: Long): Bitmap? = synchronized(frameLock) {
        val f = lastFrame
        lastFrame = null
        if (f != null && SystemClock.elapsedRealtime() - lastFrameAt <= maxAgeMs) f else { f?.recycle(); null }
    }

    override suspend fun settledScreenshot(maxEdge: Int, quality: Int): Screenshot {
        // The stability check has just captured a settled frame: reuse it rather than hit
        // Android's ~333 ms screenshot interval limit with another capture.
        val cached = takeCachedFrame(FRAME_REUSE_MS) ?: return screenshot(maxEdge, quality, null)
        return encode(cached, maxEdge, quality, null)
    }

    override suspend fun screenshot(maxEdge: Int, quality: Int, annotate: ScreenSnapshot?): Screenshot =
        encode(capture(retry = true), maxEdge, quality, annotate)

    private suspend fun encode(bmp: Bitmap, maxEdge: Int, quality: Int, annotate: ScreenSnapshot?): Screenshot {
        return withContext(Dispatchers.Default) {
            val screenW = bmp.width
            val screenH = bmp.height
            val scale = minOf(1f, maxEdge.toFloat() / max(bmp.width, bmp.height))
            val out = if (scale < 1f) {
                Bitmap.createScaledBitmap(bmp, (bmp.width * scale).toInt(), (bmp.height * scale).toInt(), true)
                    .also { bmp.recycle() }
            } else {
                bmp
            }
            if (annotate != null) drawRefs(out, annotate, scale)
            val w = out.width
            val h = out.height
            val jpeg = ByteArrayOutputStream().use { os ->
                out.compress(Bitmap.CompressFormat.JPEG, quality, os)
                out.recycle()
                os.toByteArray()
            }
            Screenshot(jpeg, w, h, screenW, screenH)
        }
    }

    override suspend fun frameThumb(): IntArray {
        val bmp = capture(retry = true)
        return withContext(Dispatchers.Default) {
            // 24x48 grayscale is enough to see balls or tiles moving, and cheap to compare.
            val small = Bitmap.createScaledBitmap(bmp, 24, 48, true)
            synchronized(frameLock) {
                lastFrame?.recycle()
                lastFrame = bmp
                lastFrameAt = SystemClock.elapsedRealtime()
            }
            val px = IntArray(24 * 48)
            small.getPixels(px, 0, 24, 0, 0, 24, 48)
            small.recycle()
            IntArray(px.size) { i ->
                val c = px[i]
                (((c shr 16) and 0xFF) * 299 + ((c shr 8) and 0xFF) * 587 + (c and 0xFF) * 114) / 1000
            }
        }
    }

    private suspend fun captureOnce(): Bitmap {
        val svc = svc()
        return suspendCancellableCoroutine { cont ->
                svc.takeScreenshot(
                    Display.DEFAULT_DISPLAY,
                    shotExecutor,
                    object : AccessibilityService.TakeScreenshotCallback {
                        override fun onSuccess(result: AccessibilityService.ScreenshotResult) {
                            val hw = result.hardwareBuffer
                            val wrapped = Bitmap.wrapHardwareBuffer(hw, result.colorSpace)
                            val copy = wrapped?.copy(Bitmap.Config.ARGB_8888, true)
                            wrapped?.recycle()
                            hw.close()
                            if (copy != null) {
                                cont.resume(copy)
                            } else {
                                cont.resumeWithException(AiriToolException("SCREENSHOT_FAILED", "Could not decode screenshot"))
                            }
                        }

                        override fun onFailure(errorCode: Int) {
                            cont.resumeWithException(ScreenshotError(errorCode))
                        }
                    },
                )
            }
    }

    private suspend fun capture(retry: Boolean): Bitmap {
        var attempt = 0
        while (true) {
            try {
                return captureOnce()
            } catch (e: ScreenshotError) {
                val tooSoon = e.errorCode == AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT
                // Android allows one screenshot per ~333 ms; wait just past that, a few times.
                if (retry && tooSoon && attempt++ < 3) {
                    delay(SHOT_RETRY_MS)
                    continue
                }
                val why = when (e.errorCode) {
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_SECURE_WINDOW -> "the screen is protected (FLAG_SECURE)"
                    AccessibilityService.ERROR_TAKE_SCREENSHOT_INTERVAL_TIME_SHORT -> "screenshots requested too quickly"
                    else -> "error code ${e.errorCode}"
                }
                throw AiriToolException("SCREENSHOT_FAILED", "Screenshot failed: $why")
            }
        }
    }

    private class ScreenshotError(val errorCode: Int) : Exception("screenshot error $errorCode")

    private const val SHOT_RETRY_MS = 350L
    private const val FRAME_REUSE_MS = 600L

    private fun drawRefs(bmp: Bitmap, snap: ScreenSnapshot, scale: Float) {
        val canvas = Canvas(bmp)
        val box = Paint().apply { style = Paint.Style.STROKE; strokeWidth = 2f; color = Color.MAGENTA }
        val bg = Paint().apply { color = 0xDD6A1B9A.toInt() }
        val fg = Paint().apply { color = Color.WHITE; textSize = max(14f, 22f * scale); isAntiAlias = true }
        for (n in snap.nodes) {
            if (!(n.clickable || n.editable || n.scrollable || n.checkable || n.longClickable)) continue
            val l = n.bounds.left * scale
            val t = n.bounds.top * scale
            canvas.drawRect(l, t, n.bounds.right * scale, n.bounds.bottom * scale, box)
            val label = "${n.ref}"
            val w = fg.measureText(label) + 8
            canvas.drawRect(l, t, l + w, t + fg.textSize + 6, bg)
            canvas.drawText(label, l + 4, t + fg.textSize, fg)
        }
    }

    // ---------------------------------------------------------------- actions

    private fun node(ref: Int): AccessibilityNodeInfo {
        val n = refs[ref] ?: throw AiriToolException("BAD_REF", "Unknown ref #$ref")
        if (!n.refresh() || !n.isVisibleToUser) {
            throw AiriToolException("STALE_REF", "Element #$ref is no longer on screen; call screen_read again")
        }
        return n
    }

    private fun AccessibilityNodeInfo.center(): Pair<Int, Int> {
        val r = Rect().also { getBoundsInScreen(it) }
        return r.centerX() to r.centerY()
    }

    override suspend fun tap(target: TapTarget, longPress: Boolean) {
        val duration = if (longPress) 650L else 60L
        svc().markAgentAction(duration)
        when (target) {
            is TapTarget.Point -> gesture(target.x, target.y, target.x, target.y, duration)
            is TapTarget.Ref -> {
                val n = node(target.ref)
                val action = if (longPress) AccessibilityNodeInfo.ACTION_LONG_CLICK else AccessibilityNodeInfo.ACTION_CLICK
                val canAct = if (longPress) n.isLongClickable else n.isClickable
                if (!(canAct && n.performAction(action))) {
                    val (x, y) = n.center()
                    gesture(x, y, x, y, duration)
                }
            }
        }
    }

    override suspend fun type(text: String, ref: Int?, clear: Boolean, submit: Boolean) {
        val svc = svc()
        svc.markAgentAction(500)
        val n = if (ref != null) node(ref) else svc.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
            ?: throw AiriToolException("NO_FOCUS", "No input field is focused; pass a ref")
        if (!n.isEditable) throw AiriToolException("NOT_EDITABLE", "Element is not an editable field")
        if (!n.isFocused) {
            n.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
            n.performAction(AccessibilityNodeInfo.ACTION_CLICK)
        }
        val existing = if (n.isShowingHintText) "" else n.text?.toString().orEmpty()
        val value = if (clear) text else existing + text
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, value)
        }
        if (!n.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) {
            // Fallback for fields that ignore SET_TEXT: paste from the clipboard.
            withContext(Dispatchers.Main) {
                svc.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("airi", text))
            }
            if (clear) {
                n.performAction(
                    AccessibilityNodeInfo.ACTION_SET_SELECTION,
                    Bundle().apply {
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_START_INT, 0)
                        putInt(AccessibilityNodeInfo.ACTION_ARGUMENT_SELECTION_END_INT, existing.length)
                    },
                )
            }
            if (!n.performAction(AccessibilityNodeInfo.ACTION_PASTE)) {
                throw AiriToolException("TYPE_FAILED", "The field rejected text input")
            }
        }
        if (submit) {
            delay(100)
            n.refresh()
            if (!n.performAction(AccessibilityAction.ACTION_IME_ENTER.id)) {
                throw AiriToolException("SUBMIT_FAILED", "Text entered, but the field has no enter/IME action")
            }
        }
    }

    override suspend fun swipe(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        svc().markAgentAction(durationMs)
        gesture(x1, y1, x2, y2, durationMs)
    }

    override suspend fun scroll(direction: ScrollDirection, ref: Int?) {
        val svc = svc()
        svc.markAgentAction(600)
        val n = if (ref != null) node(ref) else findMainScrollable(svc)
        if (n != null) {
            val specific = when (direction) {
                ScrollDirection.UP -> AccessibilityAction.ACTION_SCROLL_UP
                ScrollDirection.DOWN -> AccessibilityAction.ACTION_SCROLL_DOWN
                ScrollDirection.LEFT -> AccessibilityAction.ACTION_SCROLL_LEFT
                ScrollDirection.RIGHT -> AccessibilityAction.ACTION_SCROLL_RIGHT
            }
            val generic = when (direction) {
                ScrollDirection.DOWN, ScrollDirection.RIGHT -> AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                else -> AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            }
            val supported = n.actionList.any { it.id == specific.id }
            if ((supported && n.performAction(specific.id)) || n.performAction(generic)) return
        }
        // Gesture fallback inside the target (or the whole screen).
        val r = Rect()
        if (n != null) n.getBoundsInScreen(r) else r.set(svc.getSystemService(WindowManager::class.java).currentWindowMetrics.bounds)
        val (cx, cy) = r.centerX() to r.centerY()
        val dy = (r.height() * 0.3).toInt()
        val dx = (r.width() * 0.3).toInt()
        when (direction) {
            ScrollDirection.DOWN -> gesture(cx, cy + dy, cx, cy - dy, 350)
            ScrollDirection.UP -> gesture(cx, cy - dy, cx, cy + dy, 350)
            ScrollDirection.RIGHT -> gesture(cx + dx, cy, cx - dx, cy, 350)
            ScrollDirection.LEFT -> gesture(cx - dx, cy, cx + dx, cy, 350)
        }
    }

    private fun findMainScrollable(svc: AccessibilityService): AccessibilityNodeInfo? {
        val root = svc.rootInActiveWindow ?: return null
        var best: AccessibilityNodeInfo? = null
        var bestArea = 0
        val queue = ArrayDeque<AccessibilityNodeInfo>().apply { add(root) }
        val r = Rect()
        while (queue.isNotEmpty()) {
            val n = queue.removeFirst()
            if (n.isScrollable && n.isVisibleToUser) {
                n.getBoundsInScreen(r)
                val area = r.width() * r.height()
                if (area > bestArea) { best = n; bestArea = area }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let(queue::add)
        }
        return best
    }

    override suspend fun key(key: GlobalKey) {
        val svc = svc()
        svc.markAgentAction(300)
        val action = when (key) {
            GlobalKey.BACK -> AccessibilityService.GLOBAL_ACTION_BACK
            GlobalKey.HOME -> AccessibilityService.GLOBAL_ACTION_HOME
            GlobalKey.RECENTS -> AccessibilityService.GLOBAL_ACTION_RECENTS
            GlobalKey.NOTIFICATIONS -> AccessibilityService.GLOBAL_ACTION_NOTIFICATIONS
            GlobalKey.QUICK_SETTINGS -> AccessibilityService.GLOBAL_ACTION_QUICK_SETTINGS
            GlobalKey.LOCK_SCREEN -> AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN
            GlobalKey.SCREENSHOT -> AccessibilityService.GLOBAL_ACTION_TAKE_SCREENSHOT
        }
        if (!svc.performGlobalAction(action)) throw AiriToolException("KEY_FAILED", "System refused ${key.name.lowercase()}")
    }

    private suspend fun gesture(x1: Int, y1: Int, x2: Int, y2: Int, durationMs: Long) {
        val svc = svc()
        val path = Path().apply {
            moveTo(x1.toFloat().coerceAtLeast(0f), y1.toFloat().coerceAtLeast(0f))
            lineTo(x2.toFloat().coerceAtLeast(0f), y2.toFloat().coerceAtLeast(0f))
        }
        val g = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0, durationMs))
            .build()
        suspendCancellableCoroutine { cont ->
            val ok = svc.dispatchGesture(
                g,
                object : AccessibilityService.GestureResultCallback() {
                    override fun onCompleted(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resume(Unit)
                    }

                    override fun onCancelled(gestureDescription: GestureDescription?) {
                        if (cont.isActive) cont.resumeWithException(AiriToolException("GESTURE_CANCELLED", "Gesture was interrupted"))
                    }
                },
                null,
            )
            if (!ok && cont.isActive) cont.resumeWithException(AiriToolException("GESTURE_FAILED", "System refused the gesture"))
        }
    }
}
