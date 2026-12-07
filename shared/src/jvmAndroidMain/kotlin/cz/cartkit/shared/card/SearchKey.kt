package cz.cartkit.shared.card

import java.text.Normalizer

private val accents = Regex("\\p{M}+")

actual fun searchKey(text: String): String =
    Normalizer.normalize(text.lowercase(), Normalizer.Form.NFD).replace(accents, "")
