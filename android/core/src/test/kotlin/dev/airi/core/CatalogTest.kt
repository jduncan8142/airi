package dev.airi.core

import dev.airi.core.tools.ToolCatalog
import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals

class CatalogTest {
    @Test
    fun everyCatalogToolIsRegisteredWithFullCapabilities() = runBlocking {
        // createAiriMcpServer throws if a registered tool is missing from the catalog.
        val server = createAiriMcpServer(testContext())
        assertEquals(ToolCatalog.all.map { it.name }.sorted(), server.tools.keys.sorted())
    }
}
