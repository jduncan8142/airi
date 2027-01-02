package dev.airi.app

import android.app.Activity
import android.content.ClipData
import android.content.ClipboardManager
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Typeface
import android.view.View
import android.view.WindowInsets
import android.widget.Button
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.google.zxing.BarcodeFormat
import com.google.zxing.EncodeHintType
import com.google.zxing.qrcode.QRCodeWriter
import java.net.Inet4Address
import java.net.NetworkInterface

/** Tiny programmatic-UI helpers so screens stay dependency-free. */
open class UiActivity : Activity() {
    protected val app get() = application as AiriApp
    protected val dp get() = resources.displayMetrics.density

    protected fun page(build: LinearLayout.() -> Unit) {
        val pad = (16 * dp).toInt()
        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(pad, pad, pad, pad)
            build()
        }
        window.setDecorFitsSystemWindows(false) // Android 15 and later force this, so do the same everywhere
        setContentView(FrameLayout(this).apply {
            addView(ScrollView(context).apply { addView(col) })
            // Keep the whole page clear of the status bar, navigation buttons, camera cutout and keyboard.
            setOnApplyWindowInsetsListener { v, insets ->
                val i = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(i.left, i.top, i.right, i.bottom)
                WindowInsets.CONSUMED
            }
        })
    }

    protected fun LinearLayout.title(text: String) = add(TextView(context).apply {
        this.text = text
        textSize = 22f
        setTextColor(TEXT)
        setTypeface(typeface, Typeface.BOLD)
        setPadding(0, 0, 0, (8 * dp).toInt())
    })

    protected fun LinearLayout.body(text: String) = add(TextView(context).apply {
        this.text = text
        setTextColor(TEXT)
        setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
    })

    protected fun LinearLayout.mono(text: String) = add(TextView(context).apply {
        this.text = text
        typeface = Typeface.MONOSPACE
        textSize = 12f
        setTextColor(TEXT)
        setTextIsSelectable(true)
        setBackgroundColor(0x11000000)
        val p = (8 * dp).toInt()
        setPadding(p, p, p, p)
    })

    protected fun LinearLayout.button(label: String, onClick: () -> Unit) = add(Button(context).apply {
        text = label
        setOnClickListener { onClick() }
    })

    protected fun LinearLayout.radio(options: List<String>, selected: Int, onSelect: (Int) -> Unit) =
        add(RadioGroup(context).apply {
            options.forEachIndexed { i, o -> addView(RadioButton(context).apply { id = i + 1; text = o }) }
            check(selected + 1)
            setOnCheckedChangeListener { _, checked -> onSelect(checked - 1) }
        })

    protected fun <T : View> LinearLayout.add(v: T): T = v.also { addView(it) }

    protected fun copy(label: String, text: String) {
        getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(label, text))
        Toast.makeText(this, "$label copied", Toast.LENGTH_SHORT).show()
    }
}

/** Near-black: the theme's default grey is hard to read outdoors. */
private const val TEXT = 0xDE000000.toInt()

fun qrBitmap(payload: String, size: Int): Bitmap {
    val m = QRCodeWriter().encode(payload, BarcodeFormat.QR_CODE, size, size, mapOf(EncodeHintType.MARGIN to 1))
    val px = IntArray(size * size) { i -> if (m[i % size, i / size]) Color.BLACK else Color.WHITE }
    return Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888)
}

/** Site-local IPv4 addresses of this device (wifi / ethernet / hotspot). */
fun lanAddresses(): List<String> = runCatching {
    NetworkInterface.getNetworkInterfaces().toList()
        .filter { it.isUp && !it.isLoopback }
        .flatMap { it.inetAddresses.toList() }
        .filterIsInstance<Inet4Address>()
        .filter { it.isSiteLocalAddress }
        .mapNotNull { it.hostAddress }
}.getOrDefault(emptyList())
