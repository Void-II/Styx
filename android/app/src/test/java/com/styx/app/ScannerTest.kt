package com.styx.app

import com.styx.app.core.ConfigGen
import com.styx.app.core.ConnectPlan
import com.styx.app.core.MasqueTactics
import com.styx.app.core.Ports
import com.styx.app.core.Scanners
import com.styx.app.core.parseJsonObj
import com.styx.app.model.Method
import com.styx.app.model.ScanKind
import com.styx.app.model.ScanResult
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScannerTest {

    @Test
    fun parsePortsCidrsTestListSnis() {
        assertEquals(listOf(443, 8443, 2053), Scanners.parsePorts("443, 8443 2053, x, 99999"))
        assertEquals(listOf(443), Scanners.parsePorts("junk"))
        assertEquals(
            listOf("104.16.0.0" to 13, "1.2.3.4" to 32),
            Scanners.parseCidrs("104.16.0.0/13\n1.2.3.4\n999.1.1.1/24\n10.0.0.0/33"),
        )
        assertEquals(
            listOf("104.16.0.1", "1.2.3.4:8443"),
            Scanners.parseTestList("ips: 104.16.0.1, 1.2.3.4:8443 and 999.1.1.1 dup 104.16.0.1"),
        )
        assertEquals(
            listOf("example.com", "a-b.example.org"),
            Scanners.parseSnis("Example.com, a-b.example.org, nodot, bad_host!.com"),
        )
        assertTrue(Scanners.isIpv4("162.159.192.1"))
        assertFalse(Scanners.isIpv4("162.159.192.256"))
    }

    @Test
    fun parseTraceAndGroupByColo() {
        val trace = Scanners.parseTrace("fl=1\nip=1.2.3.4\ncolo=FRA\nloc=DE\n")
        assertEquals("FRA", trace["colo"])
        assertEquals("1.2.3.4", trace["ip"])
        val results = listOf(
            ScanResult(ScanKind.CLEAN_IP, "1.1.1.1", 300, colo = "FRA"),
            ScanResult(ScanKind.CLEAN_IP, "1.1.1.2", 120, colo = "FRA"),
            ScanResult(ScanKind.CLEAN_IP, "1.1.1.3", 80, colo = "AMS"),
            ScanResult(ScanKind.CLEAN_IP, "1.1.1.4", -1, colo = "LHR"),
        )
        assertEquals(listOf("AMS" to 80L, "FRA" to 120L), Scanners.groupByColo(results))
    }

    @Test
    fun sortPutsWorkingLowLossFastFirst() {
        val sorted = Scanners.sortResults(
            listOf(
                ScanResult(ScanKind.CLEAN_IP, "a", -1, lossPct = 100),
                ScanResult(ScanKind.CLEAN_IP, "b", 50, lossPct = 50),
                ScanResult(ScanKind.CLEAN_IP, "c", 200, lossPct = 0),
                ScanResult(ScanKind.CLEAN_IP, "d", 90, lossPct = 0),
            ),
        )
        assertEquals(listOf("d", "c", "b", "a"), sorted.map { it.value })
    }

    @Test
    fun masqueTacticLadderRemembersWinner() {
        assertEquals(listOf(false, true), MasqueTactics.ladder(""))
        assertEquals(listOf(false, true), MasqueTactics.ladder("h3"))
        assertEquals(listOf(true, false), MasqueTactics.ladder("h2"))
        assertEquals("h3", MasqueTactics.name(false))
        assertEquals("h2", MasqueTactics.name(true))
    }

    @Test
    fun psiphonOverMasqueChainsThroughAetherMasque() {
        val plan = ConnectPlan(
            Method.PSIPHON_MASQUE,
            warpEndpoint = "162.159.192.10",
            masqueSni = "www.cloudflare.com",
            masqueHttp2 = true,
        )
        assertTrue(Method.PSIPHON_MASQUE.needsWarp)
        assertTrue(Method.PSIPHON_MASQUE.needsPsiphon)
        assertFalse(Method.PSIPHON_MASQUE.needsWorker)
        assertTrue(ConfigGen.usesMasque(plan))
        val json = ConfigGen.xrayConfig(plan)
        assertTrue(json.contains(Ports.PSIPHON.toString()))
        parseJsonObj(json)
        val args = ConfigGen.aetherArgs(plan, "/data/aether", "/lib")
        assertTrue(args.contains("--masque"))
        assertTrue(args.contains("--h2"))
        assertTrue(args.contains("162.159.192.10"))
        assertTrue(args.any { it.contains("www.cloudflare.com") })
        val psi = ConfigGen.psiphonConfig(plan, "/data/psi")
        assertTrue(psi.contains("socks5://127.0.0.1:${Ports.AETHER}"))
        assertTrue(psi.contains("LimitTunnelProtocols"))
        parseJsonObj(psi)
    }

    @Test
    fun sixMethodsPresent() {
        assertEquals(6, Method.entries.size)
        assertEquals(Method.PSIPHON_MASQUE, Method.fromId("psiphon-masque"))
    }
}
