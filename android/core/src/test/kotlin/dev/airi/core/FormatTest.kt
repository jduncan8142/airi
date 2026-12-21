package dev.airi.core

import dev.airi.core.screen.filtered
import dev.airi.core.screen.toCompactText
import dev.airi.core.tools.resolveApp
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse

class FormatTest {
    @Test
    fun compactText() = runBlocking {
        val text = FakeScreen().snapshot().toCompactText()
        assertContains(text, "[app] com.example.chat  [activity] MainActivity  [epoch] 1  [screen] 1080x2400")
        assertContains(text, "#1 EditText hint=\"Message\" focused editable @450,2250")
        assertFalse(text.contains("hunter2"))
    }

    @Test
    fun filterMatchesHintButNotPasswords() = runBlocking {
        val snap = FakeScreen().snapshot()
        assertEquals(listOf(1), snap.filtered("message").nodes.map { it.ref })
        assertEquals(emptyList(), snap.filtered("hunter").nodes.map { it.ref })
    }

    @Test
    fun resolveAppTiers() = runBlocking {
        val apps = FakeApps().listLaunchable()
        assertEquals("com.android.chrome", resolveApp(apps, "com.android.chrome").packageName)
        assertEquals("com.google.android.gm", resolveApp(apps, "gmail").packageName)
        assertEquals("com.google.android.apps.maps", resolveApp(apps, "Ma").packageName)
        val e = assertFailsWith<AiriToolException> { resolveApp(apps, "google") }
        assertEquals("AMBIGUOUS", e.code)
        assertEquals("NOT_FOUND", assertFailsWith<AiriToolException> { resolveApp(apps, "zzz") }.code)
    }
}
