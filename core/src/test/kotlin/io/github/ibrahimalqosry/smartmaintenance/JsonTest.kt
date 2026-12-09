package io.github.ibrahimalqosry.smartmaintenance

import kotlin.test.Test
import kotlin.test.assertEquals

class JsonTest {
    @Test
    fun `writes what JSON stringify writes`() {
        // Expected strings come from node: JSON.stringify(...)
        assertEquals("""["a/b","q\"t","back\\slash","nl\n tab\t","\u0001","ünï","\u2028",null,5,true]""".replace("\\u2028", "\u2028"),
            Json.stringify(listOf("a/b", "q\"t", "back\\slash", "nl\n tab\t", "\u0001", "ünï", "\u2028", null, 5, true)))
        assertEquals("""{"x":1,"y":[1.5,"z"],"e":{}}""", Json.stringify(linkedMapOf("x" to 1, "y" to listOf(1.5, "z"), "e" to emptyMap<String, Any>())))
        assertEquals("\"\\ud800\"", Json.stringify("\ud800"))
        assertEquals("\"😀\"", Json.stringify("😀"))
    }

    @Test
    fun `reads back what it writes`() {
        val v = linkedMapOf("a" to listOf(1L, 2.5, "x\"y", null, true), "b" to linkedMapOf("c" to "\u00e9\n"))
        assertEquals(v, Json.parse(Json.stringify(v)))
        assertEquals(mapOf("s" to "é/\u0001"), Json.parse("""{ "s" : "\u00e9\/\u0001" }"""))
        assertEquals(-12L, Json.parse("-12"))
        assertEquals(1e3, Json.parse("1e3"))
    }
}
