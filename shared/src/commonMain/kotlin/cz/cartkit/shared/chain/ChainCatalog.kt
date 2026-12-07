package cz.cartkit.shared.chain

data class Chain(val id: String, val name: String, val color: Long, val dynamicWarning: Boolean = false)

object ChainCatalog {
    val entries = listOf(
        Chain("lidl", "Lidl", 0xFF0050AA, true),
        Chain("kaufland", "Kaufland", 0xFFE10915, true),
        Chain("penny", "Penny", 0xFFCD151B),
        Chain("albert", "Albert", 0xFF00853E),
        Chain("billa", "Billa", 0xFFFFCF00),
        Chain("tesco", "Tesco", 0xFF00539F),
        Chain("globus", "Globus", 0xFFEC7920),
        Chain("dm", "dm", 0xFF264B8E),
        Chain("rossmann", "Rossmann", 0xFFC8102E),
        Chain("teta", "Teta", 0xFF76287C),
    )
}
