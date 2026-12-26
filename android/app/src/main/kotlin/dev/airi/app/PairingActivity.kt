package dev.airi.app

import android.os.Build
import android.os.Bundle
import android.widget.ImageView
import android.widget.LinearLayout
import dev.airi.core.PairingInfo

/** Shows how to connect an MCP client: QR code, Claude Code command, mcpServers JSON. */
class PairingActivity : UiActivity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        render(reveal = false)
    }

    private fun render(reveal: Boolean) {
        val s = app.settings
        val host = if (s.lanEnabled) lanAddresses().firstOrNull() ?: "127.0.0.1" else "127.0.0.1"
        val relay = s.relay
        val url = relay?.mcpUrl ?: "http://$host:${AiriService.PORT}/mcp"
        val info = PairingInfo(url, s.token, Build.MODEL)
        page {
            title("Connect an agent")
            if (relay != null) {
                body("Remote access is on: agents connect through your relay from anywhere.")
            } else if (!s.lanEnabled) {
                body(
                    "The server only listens on this phone (127.0.0.1). From a computer, connect over USB with:\n" +
                        "adb forward tcp:${AiriService.PORT} tcp:${AiriService.PORT}\n" +
                        "For access from anywhere, set up Remote access on the home screen.",
                )
            } else {
                body("LAN mode is on. Use only on a network you trust: LAN traffic is plain HTTP. Remote access through the relay is encrypted.")
            }
            if (!reveal) {
                body("The token grants full control of this phone under your policy. Reveal it only on a screen nobody else can see.")
                button("Reveal token and QR code") { render(reveal = true) }
                return@page
            }
            add(ImageView(context).apply {
                val size = (260 * dp).toInt()
                setImageBitmap(qrBitmap(info.qrPayload(), size))
                layoutParams = LinearLayout.LayoutParams(size, size)
            })
            body("Claude Code:")
            mono(info.claudeCodeCommand())
            button("Copy Claude Code command") { copy("Command", info.claudeCodeCommand()) }
            body("Other MCP clients (mcpServers JSON):")
            mono(info.mcpJson())
            button("Copy JSON") { copy("JSON", info.mcpJson()) }
            button("Copy token only") { copy("Token", info.token) }
            button("Rotate token (disconnects existing agents)") {
                s.rotateToken()
                AiriService.restart(this@PairingActivity)
                render(reveal = true)
            }
        }
    }
}
