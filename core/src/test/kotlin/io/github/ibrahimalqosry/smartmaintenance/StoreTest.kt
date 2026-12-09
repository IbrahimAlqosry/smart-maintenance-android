package io.github.ibrahimalqosry.smartmaintenance

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class StoreTest {
    private fun ev(id: String, type: String, pad: Int = 0) =
        mapOf("eventId" to id, "type" to type, "message" to "x".repeat(pad))

    @Test
    fun `most important first, then oldest`() {
        val s = SmStore(JdbcSql())
        s.enqueue(ev("a", "info"))
        s.enqueue(ev("b", "error"))
        s.enqueue(ev("c", "crash"))
        s.enqueue(ev("d", "error"))
        assertEquals(listOf("c", "b", "d", "a"), s.batch().map { it.id })
        assertEquals(listOf("c", "b"), s.batch(maxEvents = 2).map { it.id })
        s.remove(listOf("c", "b"))
        assertEquals(2L, s.queueSize().first)
    }

    @Test
    fun `a full queue drops the least important first and counts it`() {
        val s = SmStore(JdbcSql(), limitBytes = 1200)
        s.enqueue(ev("crash1", "crash", 300))
        s.enqueue(ev("info1", "info", 300))
        s.enqueue(ev("err1", "error", 300))
        assertEquals(0L, s.droppedCount())
        s.enqueue(ev("err2", "error", 300))
        assertEquals(listOf("crash1", "err1", "err2"), s.batch().map { it.id })
        assertEquals(1L, s.droppedCount())
    }

    @Test
    fun `a burst is saved in one write and the size limit still holds`() {
        val s = SmStore(JdbcSql(), limitBytes = 1200)
        assertEquals(0, s.enqueueAll(listOf(ev("crash1", "crash", 300), ev("info1", "info", 300), ev("err1", "error", 300))))
        assertEquals(1, s.enqueueAll(listOf(ev("err2", "error", 300))))
        assertEquals(listOf("crash1", "err1", "err2"), s.batch().map { it.id })
        s.remove(listOf("err2"))
        assertEquals(0, s.enqueue(ev("err3", "error", 300))) // room again after sending: nothing more dropped
        assertEquals(1L, s.droppedCount())
        val many = SmStore(JdbcSql())
        many.enqueueAll((1..500).map { ev("e$it", "error", 100) })
        assertEquals(500L, many.queueSize().first)
    }

    @Test
    fun `the journal is written before running and never runs twice`() {
        val s = SmStore(JdbcSql())
        assertNull(s.journal("c1"))
        assertTrue(s.journalStart("c1", "GET_LOGS"))
        assertFalse(s.journalStart("c1", "GET_LOGS"))
        assertEquals("running", s.journal("c1")!!.state)
        s.journalDone("c1", "succeeded", null, "{\"ok\":1}")
        assertEquals(listOf("c1"), s.unsent().map { it.id })
        s.journalSent("c1")
        assertEquals(emptyList(), s.unsent())
    }

    @Test
    fun `logs come back oldest first, filtered by level`() {
        val s = SmStore(JdbcSql())
        s.log("info", "one")
        s.log("error", "two")
        s.log("info", "three")
        assertEquals(listOf("one", "two", "three"), s.logs().map { it["message"] })
        assertEquals(listOf("two"), s.logs(level = "error").map { it["message"] })
        assertEquals(listOf("three"), s.logs(limit = 1).map { it["message"] })
    }
}
