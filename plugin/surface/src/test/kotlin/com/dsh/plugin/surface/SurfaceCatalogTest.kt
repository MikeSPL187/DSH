package com.dsh.plugin.surface

import com.dsh.core.model.SurfaceItem
import com.dsh.core.model.SurfaceKind
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class SurfaceCatalogTest {

    @Test
    fun testPlacementDecision() {
        val store = SurfaceCatalogStore()

        val pageItem = SurfaceItem(
            pluginId = "dsh-context",
            slot = "settings.general.item",
            kind = SurfaceKind.PAGE
        )
        val placementPage = store.resolvePlacement(pageItem)
        assertEquals(PlacementDestination.SETTING_SHEET, placementPage.destination)
        assertTrue(placementPage.isIsolatedSupported)

        val overlayItem = SurfaceItem(
            pluginId = "dsh-pet",
            slot = "shell.overlay",
            kind = SurfaceKind.OVERLAY
        )
        val placementOverlay = store.resolvePlacement(overlayItem)
        assertEquals(PlacementDestination.PLUGIN_OVERLAY, placementOverlay.destination)

        val dockItem = SurfaceItem(
            pluginId = "dsh-meme",
            slot = "conversation.composer.dock",
            kind = SurfaceKind.DOCK
        )
        val placementDock = store.resolvePlacement(dockItem)
        assertEquals(PlacementDestination.COMPOSER_DOCK, placementDock.destination)

        val toolViewItem = SurfaceItem(
            pluginId = "dsh-genui",
            slot = "tool.call.toolview",
            kind = SurfaceKind.PAGE
        )
        val placementTool = store.resolvePlacement(toolViewItem)
        assertEquals(PlacementDestination.TOOL_VIEW_SHEET, placementTool.destination)
    }

    @Test
    fun testUpdateCatalogFromJson() {
        val store = SurfaceCatalogStore()
        val json = """
            {
                "clientId": "test-client",
                "dshVersion": "4.0.0",
                "surfaces": [
                    {
                        "pluginId": "dsh-context",
                        "slot": "settings.page",
                        "order": 1,
                        "title": "Context settings",
                        "kind": "PAGE"
                    }
                ]
            }
        """.trimIndent()

        store.updateCatalogFromJson(json)
        val catalog = store.catalogFlow.value
        assertEquals("test-client", catalog.clientId)
        assertEquals(1, catalog.surfaces.size)
        assertEquals("dsh-context", catalog.surfaces[0].pluginId)
        assertEquals("Context settings", catalog.surfaces[0].title)
    }

    @Test
    fun testRejectsOverlyDeepAndBlankCatalogEntries() {
        val store = SurfaceCatalogStore()
        val deep = "[".repeat(300) + "]".repeat(300)
        store.updateCatalogFromJson(deep)
        assertEquals("local", store.catalogFlow.value.clientId)

        val withBlank = """
            {
                "clientId": "filtered-client",
                "dshVersion": "4.0.0",
                "surfaces": [
                    { "pluginId": "", "slot": "settings.page", "order": 0, "kind": "PAGE" },
                    { "pluginId": "valid-plugin", "slot": "", "order": 1, "kind": "PAGE" },
                    { "pluginId": "valid-plugin", "slot": "settings.page", "order": 2, "kind": "PAGE" }
                ]
            }
        """.trimIndent()
        store.updateCatalogFromJson(withBlank)
        assertEquals("filtered-client", store.catalogFlow.value.clientId)
        assertEquals(1, store.catalogFlow.value.surfaces.size)
        assertEquals("valid-plugin", store.catalogFlow.value.surfaces.single().pluginId)
    }

    @Test
    fun testSanitizeFiniteFloatRejectsNonFiniteValues() {
        assertEquals(42.5f, sanitizeFiniteFloat(42.5f, 10f), 0.001f)
        assertEquals(10f, sanitizeFiniteFloat(Float.NaN, 10f), 0.001f)
        assertEquals(10f, sanitizeFiniteFloat(Float.POSITIVE_INFINITY, 10f), 0.001f)
        assertEquals(10f, sanitizeFiniteFloat(Float.NEGATIVE_INFINITY, 10f), 0.001f)

        assertEquals(43, safeRoundOffset(42.6f, 0))
        assertEquals(100, safeRoundOffset(Float.NaN, 100))
        assertEquals(100, safeRoundOffset(Float.POSITIVE_INFINITY, 100))
    }
}
