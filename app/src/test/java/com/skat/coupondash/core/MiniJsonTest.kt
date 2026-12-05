package com.skat.coupondash.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MiniJsonTest {

    @Test
    fun parsesNestedDocumentWithEscapes() {
        val json = MiniJson.parse(
            """
            {"a": "line\nbreak \"q\" \u4e2d", "n": [1, -2.5, true, false, null], "o": {"k": 3}}
            """.trimIndent()
        )
        assertEquals("line\nbreak \"q\" 中", json.str("a"))
        assertEquals(5, json.arr("n").size)
        assertEquals(3, json.obj("o")?.int("k"))
        assertEquals(-2.5, (json.arr("n")[1] as Json.Num).value, 0.0001)
    }

    @Test
    fun rejectsTrailingGarbage() {
        val e = runCatching { MiniJson.parse("{\"a\":1} x") }.exceptionOrNull()
        assertTrue(e is JsonParseException)
    }

    @Test
    fun rejectsUnterminatedString() {
        val e = runCatching { MiniJson.parse("{\"a\":\"x}") }.exceptionOrNull()
        assertNotNull(e)
    }

    @Test
    fun intAndLongRefuseFractional() {
        val json = MiniJson.parse("{\"f\": 1.5, \"i\": 7}")
        assertNull(json.int("f"))
        assertEquals(7, json.int("i"))
        assertEquals(7L, json.long("i"))
    }

    @Test
    fun missingKeysAreEmptyNotNull() {
        val json = MiniJson.parse("{}")
        assertTrue(json.strList("windows").isEmpty())
        assertNull(json.str("nope"))
        assertNull(json.obj("nope"))
    }
}
