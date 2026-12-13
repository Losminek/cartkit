package cz.cartkit.shared.chain

import cz.cartkit.shared.card.searchKey

const val DEFAULT_CUSTOM_STORE_COLOR = 0xff317567L

enum class ChainCategory { GROCERY, WHOLESALE, DRUGSTORE, PHARMACY, SPORT, FASHION, HOME, ELECTRONICS, FUEL, KIDS, OTHER }

data class Chain(val id: String, val name: String, val color: Long, val category: ChainCategory,
                 val aliases: List<String> = emptyList(), val dynamicWarning: Boolean = false)

object ChainCatalog {
    val entries = listOf(
        Chain("lidl", "Lidl", 0xFF0050AA, ChainCategory.GROCERY, listOf("Lidl Plus"), dynamicWarning = true),
        Chain("kaufland", "Kaufland", 0xFFE10915, ChainCategory.GROCERY, listOf("Kaufland Card", "K Card"), dynamicWarning = true),
        Chain("penny", "PENNY", 0xFFCD151B, ChainCategory.GROCERY, listOf("Penny Market", "Moje Penny")),
        Chain("albert", "Albert", 0xFF00853E, ChainCategory.GROCERY, listOf("Můj Albert", "Albert Hypermarket")),
        Chain("billa", "BILLA", 0xFFFFCF00, ChainCategory.GROCERY, listOf("BILLA Bonus", "BILLA klub")),
        Chain("tesco", "Tesco", 0xFF00539F, ChainCategory.GROCERY, listOf("Clubcard", "Tesco Clubcard", "iTesco")),
        Chain("globus", "Globus", 0xFFEC7920, ChainCategory.GROCERY, listOf("Globus karta")),
        Chain("coop", "COOP", 0xFFE07020, ChainCategory.GROCERY, listOf("Jednota", "COOP Dobrá karta", "Tuty", "Terno", "Trefa", "Tip")),
        Chain("makro", "MAKRO", 0xFF002870, ChainCategory.WHOLESALE, listOf("MAKRO Cash & Carry", "Metro")),
        Chain("jip", "JIP východočeská", 0xFF546E7A, ChainCategory.WHOLESALE, listOf("JIP", "JIP Cash & Carry", "JIP velkoobchod")),
        Chain("dm", "dm", 0xFF264B8E, ChainCategory.DRUGSTORE, listOf("dm drogerie markt", "dm drogerie", "active beauty")),
        Chain("rossmann", "ROSSMANN", 0xFFC8102E, ChainCategory.DRUGSTORE, listOf("Rossmann Club")),
        Chain("teta", "TETA drogerie", 0xFF76287C, ChainCategory.DRUGSTORE, listOf("Teta", "Teta klub")),
        Chain("douglas", "Douglas", 0xFFC0E8E0, ChainCategory.DRUGSTORE, listOf("Parfumerie Douglas", "Karta Douglas", "Douglas Beauty Card")),
        Chain("notino", "Notino", 0xFF000000, ChainCategory.DRUGSTORE, listOf("Notino Club")),
        Chain("marionnaud", "Marionnaud", 0xFF781868, ChainCategory.DRUGSTORE, listOf("Marionnaud Paris")),
        Chain("fann", "FAnn parfumerie", 0xFF000000, ChainCategory.DRUGSTORE, listOf("FAnn", "FAnn Bonus klub")),
        Chain("drmax", "Dr.Max", 0xFF2866A0, ChainCategory.PHARMACY, listOf("Dr. Max", "Dr Max", "Karta výhod Dr.Max", "Lékárna Dr.Max")),
        Chain("benu", "BENU Lékárna", 0xFF38A830, ChainCategory.PHARMACY, listOf("BENU", "BENU PLUS")),
        Chain("decathlon", "Decathlon", 0xFF3643BA, ChainCategory.SPORT, listOf("Decathlon karta", "Decathlon Club")),
        Chain("sportisimo", "Sportisimo", 0xFF546E7A, ChainCategory.SPORT, listOf("Klub Sportisimo")),
        Chain("hm", "H&M", 0xFFE50010, ChainCategory.FASHION, listOf("HM", "H and M", "H&M Member", "Hennes & Mauritz")),
        Chain("ccc", "CCC", 0xFF222222, ChainCategory.FASHION, listOf("MODIVOclub", "Modivo")),
        Chain("deichmann", "DEICHMANN", 0xFF008850, ChainCategory.FASHION, listOf("Deichmann Plus", "D+")),
        Chain("bata", "Baťa", 0xFFE00000, ChainCategory.FASHION, listOf("Baťa klub", "Bata Club")),
        Chain("ikea", "IKEA", 0xFF0058A3, ChainCategory.HOME, listOf("IKEA Family")),
        Chain("obi", "OBI", 0xFFF06000, ChainCategory.HOME, listOf("heyOBI")),
        Chain("bauhaus", "BAUHAUS", 0xFFCC0000, ChainCategory.HOME),
        Chain("mountfield", "Mountfield", 0xFFD00818, ChainCategory.HOME),
        Chain("xxxlutz", "XXXLutz", 0xFFE3000F, ChainCategory.HOME, listOf("XXXL", "Lutz", "XXXL hit karta")),
        Chain("datart", "DATART", 0xFF001040, ChainCategory.ELECTRONICS),
        Chain("shell", "Shell", 0xFFFFD500, ChainCategory.FUEL, listOf("Shell ClubSmart", "ClubSmart")),
        Chain("omv", "OMV", 0xFF18F858, ChainCategory.FUEL, listOf("MyStation", "OMV MyStation")),
        Chain("orlen", "ORLEN", 0xFFE00810, ChainCategory.FUEL, listOf("Orlen Benzina", "Benzina", "ORLEN aplikace")),
        Chain("mol", "MOL", 0xFF546E7A, ChainCategory.FUEL, listOf("MOL Move", "Slovnaft")),
        Chain("dracik", "Dráčik", 0xFFD0E8D0, ChainCategory.KIDS, listOf("Pohádková karta")),
        Chain("tchibo", "Tchibo", 0xFFC0A068, ChainCategory.OTHER, listOf("TchiboCard")),
        Chain("superzoo", "Super zoo", 0xFFF8E800, ChainCategory.OTHER, listOf("Superzoo", "Super zoo family")),
        Chain("luxor", "Luxor", 0xFF000000, ChainCategory.OTHER, listOf("Knihkupectví Luxor", "Knižní klub Luxor", "Můj Luxor")),
        Chain("dobrovsky", "Knihy Dobrovský", 0xFF000000, ChainCategory.OTHER, listOf("Dobrovský", "Klub Knihy Dobrovský")),
    )
}

private val whitespace = Regex("""\s+""")
private val ampersand = Regex("""\s*&\s*|\s+and\s+""")
private fun normalizedText(text: String) = searchKey(text).trim().replace(whitespace, " ")
internal fun normalizedChainName(text: String) = normalizedText(text).replace(ampersand, "")
internal val chainsByName by lazy { ChainCatalog.entries.associateBy { normalizedChainName(it.name) } }

private fun searchKeys(text: String): Set<String> {
    val key = normalizedText(text)
    if (key.isEmpty()) return emptySet()
    return setOf(key.replace(ampersand, " and ").trim(), key.replace(ampersand, "")).filterTo(mutableSetOf()) { it.isNotEmpty() }
}

private val names by lazy {
    ChainCatalog.entries.associateWith { chain -> (listOf(chain.name) + chain.aliases).flatMap(::searchKeys).toSet() }
}

fun exactChain(name: String): Chain? {
    val query = searchKeys(name)
    return names.entries.firstOrNull { (_, keys) -> keys.any(query::contains) }?.key
}

fun searchChains(query: String): List<Chain> {
    val terms = searchKeys(query)
    return names.mapNotNull { (chain, keys) ->
        val rank = when {
            query.isBlank() -> 0
            keys.any(terms::contains) -> 0
            keys.any { name -> terms.any { term -> name.startsWith(term) || " $term" in name } } -> 1
            else -> return@mapNotNull null
        }
        chain to rank
    }.sortedWith(compareBy({ it.second }, { searchKey(it.first.name) })).map { it.first }
}
