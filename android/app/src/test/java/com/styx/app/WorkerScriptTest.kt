package com.styx.app

import com.styx.app.core.WorkerScript
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class WorkerScriptTest {
    private val uuid = "123e4567-e89b-12d3-a456-426614174000"
    private val path = "/ws/abc123secret"

    @Test
    fun plainBakesIdentity() {
        val js = WorkerScript.generatePlain(uuid, path)
        assertTrue(js.contains(uuid))
        assertTrue(js.contains(path))
        assertTrue(js.contains("cloudflare:sockets"))
        assertFalse(js.contains("ADMIN_PASSWORD"))
        assertFalse(js.contains("WORKER_KV"))
    }

    @Test
    fun obfuscatedHidesIdentityAndProtocol() {
        for (seed in 1L..25L) {
            val js = WorkerScript.generate(uuid, path, seed)
            val lower = js.lowercase()
            assertFalse("uuid leaked seed=$seed", lower.contains(uuid))
            assertFalse("path leaked seed=$seed", lower.contains(path))
            assertFalse("protocol leaked seed=$seed", lower.contains("vless"))
            assertFalse(lower.contains("admin_password"))
            assertFalse(lower.contains("worker_kv"))
            // Still a deployable module: static sockets import + default export.
            assertTrue(js.contains("cloudflare:sockets"))
            assertTrue(js.contains("export default"))
        }
    }

    @Test
    fun obfuscatedDiffersAcrossSeedsAndIsDeterministicPerSeed() {
        val a = WorkerScript.generate(uuid, path, 42L)
        val b = WorkerScript.generate(uuid, path, 43L)
        val a2 = WorkerScript.generate(uuid, path, 42L)
        assertNotEquals(a, b)
        assertEquals(a, a2)
    }
}
