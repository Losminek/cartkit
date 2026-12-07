package cz.cartkit.app

import android.content.res.Resources
import java.text.NumberFormat
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.DateTimeParseException
import java.time.format.FormatStyle
import java.util.Currency
import java.util.Locale

internal fun displayDate(iso: String, locale: Locale): String = try {
    LocalDate.parse(iso).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
} catch (_: DateTimeParseException) {
    // Preserve the stored value if an older record has an unrecognizable date.
    iso
}

internal fun displayCzk(amount: Number, locale: Locale): String =
    NumberFormat.getCurrencyInstance(locale).apply {
        val koruna = Currency.getInstance("CZK")
        currency = koruna
        minimumFractionDigits = koruna.defaultFractionDigits
        maximumFractionDigits = koruna.defaultFractionDigits
    }.format(amount)

internal fun Resources.displayUnit(unit: String?): String? = when (unit) {
    "ks" -> getString(R.string.unit_piece)
    "bal" -> getString(R.string.unit_pack)
    "dkg" -> getString(R.string.unit_dekagram)
    else -> unit
}
