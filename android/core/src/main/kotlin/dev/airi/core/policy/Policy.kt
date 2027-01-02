package dev.airi.core.policy

import dev.airi.core.AiriMode
import dev.airi.core.AiriToolException
import kotlinx.coroutines.delay

/** How dangerous a tool is; drives default decisions. */
enum class ToolRisk {
    /** Reads state only; never touches the screen. */
    READ,

    /** Drives the shared screen (taps, typing, launching apps). Subject to owner presence in user mode. */
    UI_ACTION,

    /** Changes local, low-impact state without touching the screen (e.g. dismiss a notification). */
    MODIFY,

    /** Sends data off-device or changes data (SMS send, file write, intents). */
    SENSITIVE,

    /** Always confirmed, in both modes (calls, payments). */
    CRITICAL,
}

enum class Decision { ALLOW, CONFIRM, DENY }

/** What to do with a UI action while the owner is using the phone (user mode only). */
enum class OwnerActivePolicy { HOLD, CONFIRM, DENY }

data class PolicyConfig(
    val mode: AiriMode,
    val overrides: Map<String, Decision> = emptyMap(),
    val ownerActivePolicy: OwnerActivePolicy = OwnerActivePolicy.HOLD,
    /** Owner counts as active if they interacted within this window. */
    val ownerIdleMs: Long = 8_000,
    val holdTimeoutMs: Long = 30_000,
    val confirmTimeoutMs: Long = 30_000,
    val pollMs: Long = 500,
)

/** Signals about the human owner, supplied by the platform. */
interface Presence {
    fun screenOn(): Boolean

    /** Epoch millis of the last interaction NOT caused by the agent; 0 if unknown. */
    fun lastOwnerInteractionMs(): Long
}

/** Asks the owner on-device. Returns true on approve, false on deny or timeout. */
fun interface Confirmer {
    suspend fun confirm(tool: String, summary: String, timeoutMs: Long): Boolean
}

class PolicyEngine(
    private val config: () -> PolicyConfig,
    private val presence: Presence,
    private val confirmer: Confirmer,
    private val paused: () -> Boolean = { false },
    private val now: () -> Long = System::currentTimeMillis,
) {
    /** Granting SMS access is the owner's consent to send; agents ask in their own session instead. */
    fun defaultDecision(mode: AiriMode, risk: ToolRisk, tool: String): Decision = when (risk) {
        ToolRisk.READ, ToolRisk.UI_ACTION, ToolRisk.MODIFY -> Decision.ALLOW
        ToolRisk.SENSITIVE -> if (mode == AiriMode.USER && tool != "sms_send") Decision.CONFIRM else Decision.ALLOW
        ToolRisk.CRITICAL -> Decision.CONFIRM
    }

    fun decisionFor(tool: String, risk: ToolRisk): Decision {
        val cfg = config()
        val base = cfg.overrides[tool] ?: defaultDecision(cfg.mode, risk, tool)
        // CRITICAL tools can be denied but never silently allowed.
        return if (risk == ToolRisk.CRITICAL && base == Decision.ALLOW) Decision.CONFIRM else base
    }

    fun ownerActive(): Boolean {
        val cfg = config()
        return presence.screenOn() && now() - presence.lastOwnerInteractionMs() < cfg.ownerIdleMs
    }

    /** Hidden from tools/list when this returns false. */
    fun isVisible(tool: String, risk: ToolRisk): Boolean = decisionFor(tool, risk) != Decision.DENY

    /**
     * Blocks until [tool] may run, or throws [AiriToolException] with code
     * PAUSED, DENIED, OWNER_ACTIVE or NOT_CONFIRMED.
     */
    suspend fun gate(tool: String, risk: ToolRisk, summary: String) {
        if (paused()) throw AiriToolException("PAUSED", "airi is paused by the device owner")
        val cfg = config()
        var decision = decisionFor(tool, risk)
        if (decision == Decision.DENY) throw AiriToolException("DENIED", "'$tool' is disabled by device policy")

        if (risk == ToolRisk.UI_ACTION && cfg.mode == AiriMode.USER && ownerActive()) {
            when (cfg.ownerActivePolicy) {
                OwnerActivePolicy.DENY -> throw AiriToolException(
                    "OWNER_ACTIVE",
                    "The owner is using the phone; UI actions are not allowed right now. Retry later.",
                )
                OwnerActivePolicy.CONFIRM -> decision = Decision.CONFIRM
                OwnerActivePolicy.HOLD -> {
                    val deadline = now() + cfg.holdTimeoutMs
                    while (ownerActive()) {
                        if (now() >= deadline) {
                            throw AiriToolException(
                                "OWNER_ACTIVE",
                                "The owner kept using the phone for ${cfg.holdTimeoutMs / 1000}s. Retry later.",
                            )
                        }
                        delay(cfg.pollMs)
                        if (paused()) throw AiriToolException("PAUSED", "airi is paused by the device owner")
                    }
                }
            }
        }

        if (decision == Decision.CONFIRM && !confirmer.confirm(tool, summary, cfg.confirmTimeoutMs)) {
            throw AiriToolException("NOT_CONFIRMED", "The owner did not approve '$tool'")
        }
    }
}
