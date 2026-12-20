package cz.cartkit.app.cards

import androidx.activity.ComponentActivity
import androidx.activity.compose.LocalActivity
import androidx.compose.runtime.Composable
import androidx.compose.runtime.produceState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.res.stringResource
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import cz.cartkit.app.R
import cz.cartkit.app.displayDate
import kotlinx.coroutines.delay
import java.time.Duration
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeParseException
import java.time.temporal.ChronoUnit

internal data class CardDay(val today: LocalDate, val zone: ZoneId)

@Composable
internal fun currentCardDay(): CardDay {
    val activity = LocalActivity.current as ComponentActivity
    return produceState(ZonedDateTime.now().let { CardDay(it.toLocalDate(), it.zone) }, activity) {
        activity.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                val now = ZonedDateTime.now()
                value = CardDay(now.toLocalDate(), now.zone)
                val midnight = now.toLocalDate().plusDays(1).atStartOfDay(now.zone)
                delay(Duration.between(now, midnight).toMillis().coerceAtLeast(1L))
            }
        }
    }.value
}

internal fun daysUntil(validUntil: String?, today: LocalDate): Long? = try {
    validUntil?.let { ChronoUnit.DAYS.between(today, LocalDate.parse(it)) }
} catch (_: DateTimeParseException) {
    null
}

internal sealed interface Expiry {
    data object Expired : Expiry
    data object Today : Expiry
    data class Soon(val days: Int) : Expiry
}

internal fun expiry(days: Long?): Expiry? = when {
    days == null || days > 30 -> null
    days < 0 -> Expiry.Expired
    days == 0L -> Expiry.Today
    else -> Expiry.Soon(days.toInt())
}

@Composable
internal fun validityWarning(days: Long?): String? = when (val warning = expiry(days)) {
    null -> null
    Expiry.Expired -> stringResource(R.string.card_expired)
    Expiry.Today -> stringResource(R.string.validity_ends_today)
    is Expiry.Soon -> pluralStringResource(R.plurals.card_expires_in, warning.days, warning.days)
}

internal sealed interface PreviousUse {
    data object Today : PreviousUse
    data object Yesterday : PreviousUse
    data class Days(val days: Int) : PreviousUse
    data class Date(val date: LocalDate) : PreviousUse
}

internal fun previousUse(time: Long?, day: CardDay): PreviousUse? {
    val date = time?.let { Instant.ofEpochMilli(it).atZone(day.zone).toLocalDate() } ?: return null
    return when (val days = ChronoUnit.DAYS.between(date, day.today)) {
        0L -> PreviousUse.Today
        1L -> PreviousUse.Yesterday
        in 2L..29L -> PreviousUse.Days(days.toInt())
        else -> PreviousUse.Date(date)
    }
}

@Composable
internal fun PreviousUse.label(): String = when (this) {
    PreviousUse.Today -> stringResource(R.string.card_used_today)
    PreviousUse.Yesterday -> stringResource(R.string.card_used_yesterday)
    is PreviousUse.Days -> pluralStringResource(R.plurals.card_used_days, days, days)
    is PreviousUse.Date -> stringResource(R.string.card_last_used, displayDate(date.toString(), LocalConfiguration.current.locales[0]))
}
