package dev.airi.core

import dev.airi.core.policy.Decision
import dev.airi.core.policy.OwnerActivePolicy
import dev.airi.core.policy.PolicyConfig
import dev.airi.core.policy.PolicyEngine
import dev.airi.core.policy.ToolRisk
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class PolicyTest {
    private val presence = FakePresence()
    private var confirmAnswer = true
    private val confirmed = mutableListOf<String>()
    private var paused = false

    private fun TestScope.engine(cfg: PolicyConfig) = PolicyEngine(
        config = { cfg },
        presence = presence,
        confirmer = { tool, _, _ -> confirmed += tool; confirmAnswer },
        paused = { paused },
        now = { testScheduler.currentTime },
    )

    private suspend fun expectCode(code: String, block: suspend () -> Unit) {
        val e = assertFailsWith<AiriToolException> { block() }
        assertEquals(code, e.code)
    }

    @Test
    fun defaults() = runTest {
        val user = engine(PolicyConfig(AiriMode.USER))
        assertEquals(Decision.ALLOW, user.decisionFor("screen_read", ToolRisk.READ))
        assertEquals(Decision.ALLOW, user.decisionFor("sms_send", ToolRisk.SENSITIVE)) // SMS access is the consent
        assertEquals(Decision.CONFIRM, user.decisionFor("files_write", ToolRisk.SENSITIVE))
        val strict = engine(PolicyConfig(AiriMode.USER, overrides = mapOf("sms_send" to Decision.CONFIRM)))
        assertEquals(Decision.CONFIRM, strict.decisionFor("sms_send", ToolRisk.SENSITIVE))
        val agent = engine(PolicyConfig(AiriMode.AGENT))
        assertEquals(Decision.ALLOW, agent.decisionFor("sms_send", ToolRisk.SENSITIVE))
        assertEquals(Decision.CONFIRM, agent.decisionFor("call_dial", ToolRisk.CRITICAL))
    }

    @Test
    fun criticalCannotBeForcedToAllow() = runTest {
        val e = engine(PolicyConfig(AiriMode.AGENT, overrides = mapOf("call_dial" to Decision.ALLOW)))
        assertEquals(Decision.CONFIRM, e.decisionFor("call_dial", ToolRisk.CRITICAL))
    }

    @Test
    fun confirmDeclined() = runTest {
        confirmAnswer = false
        expectCode("NOT_CONFIRMED") { engine(PolicyConfig(AiriMode.USER)).gate("files_write", ToolRisk.SENSITIVE, "x") }
        assertEquals(listOf("files_write"), confirmed)
    }

    @Test
    fun pausedBlocksEverything() = runTest {
        paused = true
        expectCode("PAUSED") { engine(PolicyConfig(AiriMode.AGENT)).gate("screen_read", ToolRisk.READ, "x") }
    }

    @Test
    fun holdWaitsForOwnerToGoIdle() = runTest {
        presence.on = true
        presence.last = 0 // owner touched at t=0; idle after 8s
        val e = engine(PolicyConfig(AiriMode.USER))
        var done = false
        launch { e.gate("ui_tap", ToolRisk.UI_ACTION, "tap"); done = true }
        advanceTimeBy(5_000)
        assertEquals(false, done)
        advanceTimeBy(4_000)
        assertTrue(done)
    }

    @Test
    fun holdTimesOutIfOwnerKeepsUsingPhone() = runTest {
        presence.on = true
        val e = PolicyEngine(
            config = { PolicyConfig(AiriMode.USER, holdTimeoutMs = 3_000) },
            presence = object : dev.airi.core.policy.Presence {
                override fun screenOn() = true
                override fun lastOwnerInteractionMs() = testScheduler.currentTime // always just touched
            },
            confirmer = { _, _, _ -> true },
            now = { testScheduler.currentTime },
        )
        expectCode("OWNER_ACTIVE") { e.gate("ui_tap", ToolRisk.UI_ACTION, "tap") }
    }

    @Test
    fun ownerActiveDenyAndConfirm() = runTest {
        presence.on = true
        presence.last = testScheduler.currentTime
        expectCode("OWNER_ACTIVE") {
            engine(PolicyConfig(AiriMode.USER, ownerActivePolicy = OwnerActivePolicy.DENY))
                .gate("ui_tap", ToolRisk.UI_ACTION, "tap")
        }
        engine(PolicyConfig(AiriMode.USER, ownerActivePolicy = OwnerActivePolicy.CONFIRM))
            .gate("ui_tap", ToolRisk.UI_ACTION, "tap")
        assertEquals(listOf("ui_tap"), confirmed)
        // Read tools ignore presence.
        engine(PolicyConfig(AiriMode.USER, ownerActivePolicy = OwnerActivePolicy.DENY))
            .gate("screen_read", ToolRisk.READ, "read")
    }

    @Test
    fun agentModeIgnoresPresence() = runTest {
        presence.on = true
        presence.last = testScheduler.currentTime
        engine(PolicyConfig(AiriMode.AGENT, ownerActivePolicy = OwnerActivePolicy.DENY))
            .gate("ui_tap", ToolRisk.UI_ACTION, "tap")
    }
}
