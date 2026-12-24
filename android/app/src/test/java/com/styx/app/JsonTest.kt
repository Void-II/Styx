package com.styx.app

import com.styx.app.core.WorkerScript
import com.styx.app.core.jarr
import com.styx.app.core.jobj
import com.styx.app.core.parseJsonObj
import com.styx.app.core.render
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class JsonTest {
    @Test
    fun roundTrip() {
        val o = jobj(
            "name" to "a\"b\\c\nd",
            "n" to 42,
            "f" to 1.5,
            "b" to true,
            "arr" to jarr(1, "x", null, jobj("k" to "v")),
        )
        val back = parseJsonObj(o.render())
        assertEquals("a\"b\\c\nd", back.str("name"))
        assertEquals(42L, back.num("n"))
        assertTrue(back.bool("b"))
        assertEquals(4, back.arr("arr").size)
    }

    @Test
    fun workerScriptBakesIdentity() {
        val js = WorkerScript.generatePlain("123e4567-e89b-12d3-a456-426614174000", "/ws/abc123")
        assertTrue(js.contains("123e4567-e89b-12d3-a456-426614174000"))
        assertTrue(js.contains("/ws/abc123"))
        assertTrue(js.contains("cloudflare:sockets"))
        // No admin surface in the slim worker.
        assertTrue(!js.contains("ADMIN_PASSWORD"))
        assertTrue(!js.contains("WORKER_KV"))
    }
}
