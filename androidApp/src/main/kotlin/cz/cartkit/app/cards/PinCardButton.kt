package cz.cartkit.app.cards

import android.widget.Toast
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import cz.cartkit.app.R
import cz.cartkit.app.nav.canPinCard
import cz.cartkit.app.nav.requestPin
import cz.cartkit.shared.card.StoreCard

@Composable
internal fun PinCardMenuItem(row: StoreCard, dismiss: () -> Unit) {
    val context = LocalContext.current
    if (remember(context) { canPinCard(context) }) {
        DropdownMenuItem(text = { Text(stringResource(R.string.m6_pin), style = MaterialTheme.typography.bodyMedium) }, onClick = {
            dismiss()
            if (!requestPin(context, row)) Toast.makeText(context, R.string.m6_pin_failed, Toast.LENGTH_SHORT).show()
        })
    }
}
