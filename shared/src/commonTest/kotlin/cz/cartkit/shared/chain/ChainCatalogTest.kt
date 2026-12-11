package cz.cartkit.shared.chain

import cz.cartkit.shared.card.searchKey
import kotlin.test.*

class ChainCatalogTest {
    @Test fun stableIdsAndUnambiguousAliases() {
        val chains = ChainCatalog.entries
        val ids = chains.map { it.id }.toSet()
        assertEquals(40, ids.size)
        assertEquals(ids.size, chains.size)
        assertTrue(ids.containsAll(listOf("lidl","kaufland","penny","albert","billa","tesco","globus","dm","rossmann","teta")))
        assertFalse("hornbach" in ids)
        assertEquals(setOf("lidl", "kaufland"), chains.filter { it.dynamicWarning }.map { it.id }.toSet())
        for (chain in chains) for (name in chain.aliases + chain.name) assertEquals(chain, exactChain(name))
    }

    @Test fun accentsAmpersandsAndWholeWordPrefixes() {
        fun ids(query: String) = searchChains(query).map { it.id }
        for (name in listOf("H&M", "hm", "H and M")) assertEquals(listOf("hm"), ids(name))
        assertEquals(listOf("bata"), ids("bAta"))
        assertEquals(listOf("decathlon"), ids("Deca"))
        assertContains(ids("vycho"), "jip")
        assertContains(ids("pohadk"), "dracik")
        assertTrue(ids("&").size in 1 until 40)
        assertTrue(ids("athlon").isEmpty())
        assertNull(exactChain("Deca"))
        assertEquals("coop", exactChain("Tip")?.id)
        assertNull(exactChain("Tip Top"))
        val all = searchChains(" ").map { searchKey(it.name) }
        assertEquals(40, all.size)
        assertEquals(all.sorted(), all)
        assertEquals(ids("klub").sortedBy { id -> searchKey(ChainCatalog.entries.single { it.id == id }.name) }, ids("klub"))
    }
}
