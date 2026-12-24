package com.styx.app

import com.styx.app.core.ConfigGen
import com.styx.app.core.ConnectPlan
import com.styx.app.core.Ports
import com.styx.app.core.Usage
import com.styx.app.core.parseJsonObj
import com.styx.app.model.Deployment
import com.styx.app.model.Method
import com.styx.app.model.Upstream
import com.styx.app.model.UpstreamType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant

class ConfigGenTest {

    private val deployment = Deployment(
        id = "d1", name = "styx-test", host = "styx-test.acct.workers.dev",
        uuid = "123e4567-e89b-12d3-a456-426614174000", path = "/ws/abc123",
        accountId = "acct1", scriptName = "styx-test",
    )

    @Test
    fun vlessConfigUsesCleanIpAndHostSni() {
        val json = ConfigGen.xrayConfig(
            ConnectPlan(Method.VLESS, deployment = deployment, cleanIp = "104.16.0.1", fragment = true),
        )
        assertTrue(json.contains("104.16.0.1"))
        assertTrue(json.contains("styx-test.acct.workers.dev"))
        assertTrue(json.contains("/ws/abc123"))
        assertTrue(json.contains("fragment"))
        parseJsonObj(json) // valid JSON
    }

    @Test
    fun psiphonOverVlessChainsThroughChainIn() {
        val plan = ConnectPlan(Method.PSIPHON_VLESS, deployment = deployment, cleanIp = "104.16.0.2")
        val json = ConfigGen.xrayConfig(plan)
        assertTrue(json.contains("chain-in"))
        assertTrue(json.contains(Ports.PSIPHON.toString()))
        val psi = ConfigGen.psiphonConfig(plan, "/data/psi")
        assertTrue(psi.contains("socks5://127.0.0.1:${Ports.XRAY_SOCKS_IN}"))
        parseJsonObj(psi)
    }

    @Test
    fun warpConfigPointsAtAetherAndArgsCarryEndpoint() {
        val plan = ConnectPlan(Method.WARP_WG, warpEndpoint = "162.159.193.1:2408")
        val json = ConfigGen.xrayConfig(plan)
        assertTrue(json.contains(Ports.AETHER.toString()))
        val args = ConfigGen.aetherArgs(plan, "/data/aether", "/lib")
        assertTrue(args.contains("--wg"))
        assertTrue(args.contains("162.159.193.1:2408"))
    }

    @Test
    fun masqueArgsCarrySniAndH2() {
        val plan = ConnectPlan(Method.WARP_MASQUE, masqueSni = "www.cloudflare.com", masqueHttp2 = true)
        val args = ConfigGen.aetherArgs(plan, "/data/aether", "/lib")
        assertTrue(args.contains("--masque"))
        assertTrue(args.any { it.contains("www.cloudflare.com") })
        assertTrue(args.contains("--h2"))
    }

    @Test
    fun upstreamChainingUsesDialerProxy() {
        val upstream = Upstream("u1", "up", UpstreamType.SOCKS5, "1.2.3.4", 1080, "user", "pass")
        val json = ConfigGen.xrayConfig(
            ConnectPlan(Method.VLESS, deployment = deployment, upstream = upstream),
        )
        assertTrue(json.contains("dialerProxy"))
        assertTrue(json.contains("1.2.3.4"))
    }

    @Test
    fun proxyLinkParsing() {
        val socks = ConfigGen.parseProxyLink("socks5://user:pass@1.2.3.4:1080#name")
        assertNotNull(socks)
        assertEquals("1.2.3.4", socks!!.host)
        assertEquals(1080, socks.port)
        val vless = ConfigGen.parseProxyLink(
            "vless://123e4567-e89b-12d3-a456-426614174000@example.com:443" +
                "?type=ws&security=tls&path=%2Fws&host=cdn.example.com#v",
        )
        assertNotNull(vless)
        assertEquals(UpstreamType.VLESS, vless!!.type)
        // REALITY upstreams are rejected rather than misconfigured.
        assertNull(
            ConfigGen.parseProxyLink(
                "vless://123e4567-e89b-12d3-a456-426614174000@example.com:443" +
                    "?type=tcp&security=reality#v",
            ),
        )
    }

    @Test
    fun usageParseAggregatesByDay() {
        val today = Instant.parse("2026-12-24T00:00:00Z")
        val body = """
            {"data":{"viewer":{"accounts":[{"workersInvocationsAdaptive":[
              {"sum":{"requests":1000,"errors":5},"quantiles":{"cpuTimeP50":2.5},
               "dimensions":{"date":"2026-12-24"}},
              {"sum":{"requests":500,"errors":1},"quantiles":{"cpuTimeP50":1.0},
               "dimensions":{"date":"2026-12-23"}}
            ]}]}}}
        """.trimIndent()
        val usage = Usage.parse(body, "styx-test", today)
        assertEquals(1000L, usage.requestsToday)
        assertEquals(5L, usage.errorsToday)
        assertEquals(7, usage.last7Days.size)
        assertEquals(1000L, usage.last7Days.last())
        assertEquals(500L, usage.last7Days[5])
        assertEquals(1, usage.percent)
    }

    @Test
    fun usageParseDetectsMissingAnalyticsPermission() {
        val body = """{"errors":[{"message":"not authorized to access analytics"}]}"""
        val usage = Usage.parse(body, "styx-test", Instant.parse("2026-12-24T00:00:00Z"))
        assertTrue(usage.permissionMissing)
    }
}
