package cz.cartkit.app.ui.components

import android.app.DatePickerDialog
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle

/** Picks a calendar day without a time. [label] gets the localized day, or null when none is set. */
@Composable
internal fun DayButton(value: LocalDate?, label: @Composable (String?) -> String, modifier: Modifier = Modifier, change: (LocalDate) -> Unit) {
    val context = LocalContext.current
    var open by rememberSaveable { mutableStateOf(false) }
    val formatter = DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(LocalConfiguration.current.locales[0])
    OutlinedButton(onClick = { open = true }, modifier = modifier) { Text(label(value?.format(formatter))) }
    if (open) DisposableEffect(value) {
        val day = value ?: LocalDate.now()
        val picker = DatePickerDialog(context, { _, y, m, d ->
            change(LocalDate.of(y, m + 1, d))
            open = false
        }, day.year, day.monthValue - 1, day.dayOfMonth)
        picker.setOnCancelListener { open = false }
        picker.show()
        onDispose { picker.dismiss() }
    }
}
