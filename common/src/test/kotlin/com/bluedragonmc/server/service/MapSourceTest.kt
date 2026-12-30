package com.bluedragonmc.server.service

import org.junit.jupiter.api.Test
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MapSourceTest {

    @Test
    fun `parses map metadata`() {
        val source = Maps.MapSource(
            id = "map-id",
            url = "http://example.com/map",
            rawConfig = """
                world:
                  games:
                    - name: Creative
                    - name: WackyMaze
                  whitelist:
                    - 110429e8-197f-4446-8bec-5d66f17be4d5
                  quickJoin: false
                  official: true
            """.trimIndent(),
        )

        assertFalse(source.isQuickJoinable)
        assertTrue(source.isOfficial)
        assertNotNull(source.whitelist)
    }

    @Test
    fun `parses quick-joinable official map metadata`() {
        val source = Maps.MapSource(
            id = "map-id",
            url = "http://example.com/map",
            rawConfig = """
                world:
                  games:
                    - name: WackyMaze
                  quickJoin: true
                  official: true
            """.trimIndent(),
        )

        assertTrue(source.isQuickJoinable)
        assertTrue(source.isOfficial)
        assertNull(source.whitelist)
    }

    @Test
    fun `defaults missing metadata to false`() {
        val source = Maps.MapSource(
            id = "legacy-id",
            url = "http://example.com/legacy",
            rawConfig = "world:\n  games:\n    - name: WackyMaze\n",
        )

        assertFalse(source.isQuickJoinable)
        assertFalse(source.isOfficial)
    }
}
