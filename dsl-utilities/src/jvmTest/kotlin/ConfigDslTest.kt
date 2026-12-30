package top.ltfan.dslutilities.test

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

class ConfigDslTest {
    @Test
    fun `initial values are applied and lists are empty`() {
        val (port, host, tags) = buildConfig()

        assertEquals(8080, port)
        assertNull(host)
        assertEquals(emptyList(), tags)
    }

    @Test
    fun `settings are stored`() {
        val (port, host, tags) =
            buildConfig {
                port = 443
                host = "localhost"
                tags.add("kotlin")
                tags = mutableListOf("dsl")
            }

        assertEquals(443, port)
        assertEquals("localhost", host)
        assertEquals(listOf("dsl"), tags)
    }

    @Test
    fun `builder starts from initial values`() {
        val builder = ConfigBuilder()
        assertEquals(8080, builder.port)
        builder.port = 443

        assertEquals(443, builder.build().port)
    }
}
