package cz.cartkit.shared.flyer

import kotlin.test.Test
import kotlin.test.assertEquals

class ChainHostsTest {
    @Test fun exactAllowlistAndChainIsolation() {
        val schwarz = setOf("endpoints.leaflets.schwarz", "imgproxy.leaflets.schwarz")
        val expected = mapOf(
            "lidl" to schwarz,
            "kaufland" to schwarz,
            "penny" to setOf("www.penny.cz", "files.rewe.co.at"),
            "billa" to setOf("www.billa.cz", "view.publitas.com"),
            "globus" to setOf("www.globus.cz", "action-offers.globus.cz", "gapi.globus.cz"),
            "rossmann" to setOf("www.rossmann.cz", "publikace.rossmann.cz", "view.publitas.com"),
            "teta" to setOf("be.tetadrogerie.cz", "letak.tetadrogerie.cz", "liveecpaperdmp.blob.core.windows.net")
        )
        assertEquals(expected, chainHosts)
        val domains = expected.values.flatten().toSet() + setOf("www.kaufland.cz", "www.kupi.cz")
        for (chain in expected.keys + setOf("albert", "tesco", "dm")) {
            val policy = UrlPolicy(chain)
            for (domain in domains) {
                val url = "https://$domain/test"
                if (domain in expected[chain].orEmpty()) assertEquals(url, policy.safeUrl(url))
                else errorKind(FailureKind.VALIDATION) { policy.safeUrl(url) }
            }
        }
    }
}
