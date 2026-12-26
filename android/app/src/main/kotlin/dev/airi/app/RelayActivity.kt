package dev.airi.app

import android.content.ClipboardManager
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.widget.EditText
import dev.airi.core.relay.TunnelState
import dev.airi.core.relay.registerWithRelay
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Pair with a self-hosted airi-server so agents can reach this phone over the internet. */
class RelayActivity : UiActivity() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var error: String? = null
    private var busy = false

    override fun onResume() {
        super.onResume()
        render()
    }

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    private fun render() {
        val s = app.settings
        val reg = s.relay
        page {
            title("Remote access")
            if (reg == null) {
                body(
                    "Agents can reach this phone from anywhere through your own airi-server relay. The phone connects out " +
                        "to the relay, so this works on wifi or cellular with no VPN app or port forwarding.",
                )
                body("On the relay host, run: airi-server enroll. Then paste the airi://enroll?… line it prints:")
                val input = add(EditText(context).apply {
                    hint = "airi://enroll?relay=https://…&code=…"
                    inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
                })
                button("Paste from clipboard") {
                    getSystemService(ClipboardManager::class.java).primaryClip?.getItemAt(0)?.coerceToText(context)?.let {
                        input.setText(it)
                    }
                }
                button(if (busy) "Connecting…" else "Connect") { if (!busy) connect(input.text.toString()) }
                error?.let { body("⚠️ $it") }
            } else {
                val state = when (val t = AiriService.tunnelState) {
                    TunnelState.Online -> "✅ Online"
                    TunnelState.Connecting -> "Connecting…"
                    is TunnelState.Offline -> "Offline (${t.reason}), retrying in ${t.retryInSec}s"
                    TunnelState.Unauthorized -> "⚠️ The relay rejected this phone. It may have been revoked; disconnect and pair again."
                    TunnelState.Stopped -> if (AiriService.running) "Starting…" else "Server is stopped"
                }
                body("Relay: ${reg.relayUrl}\nStatus: $state")
                if (!reg.relayUrl.startsWith("https://")) body("⚠️ This relay doesn't use HTTPS. Use it only for testing.")
                body("Public MCP URL:")
                mono(reg.mcpUrl)
                body("Agents still need this phone's token (Connect an agent screen); the relay only forwards traffic.")
                button("Refresh") { render() }
                button("Disconnect from relay") {
                    s.relay = null
                    KeystoreSigner.reset()
                    AiriService.restart(this@RelayActivity)
                    render()
                }
            }
        }
    }

    private fun connect(uri: String) {
        busy = true
        error = null
        render()
        scope.launch {
            try {
                val reg = withContext(Dispatchers.IO) { registerWithRelay(uri, Build.MODEL, KeystoreSigner) }
                app.settings.relay = reg
                if (AiriService.running) AiriService.restart(this@RelayActivity) else AiriService.start(this@RelayActivity)
            } catch (e: Exception) {
                error = e.message ?: e::class.simpleName
            } finally {
                busy = false
                render()
            }
        }
    }
}
