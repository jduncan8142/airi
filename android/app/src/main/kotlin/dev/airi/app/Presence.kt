package dev.airi.app

import android.content.Context
import android.os.PowerManager
import dev.airi.core.policy.Presence as CorePresence

/** Owner-presence signals fed by the accessibility service and unlock broadcasts. */
object Presence {
    @Volatile
    private var lastOwnerMs = 0L

    fun markOwner() {
        lastOwnerMs = System.currentTimeMillis()
    }

    fun forContext(context: Context): CorePresence {
        val power = context.getSystemService(PowerManager::class.java)
        return object : CorePresence {
            override fun screenOn() = power.isInteractive
            override fun lastOwnerInteractionMs() = lastOwnerMs
        }
    }
}
