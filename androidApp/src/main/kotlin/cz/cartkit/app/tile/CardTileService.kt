package cz.cartkit.app.tile

import android.service.quicksettings.Tile
import android.os.Build
import android.service.quicksettings.TileService
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import androidx.core.service.quicksettings.TileServiceCompat
import cz.cartkit.app.nav.CardLaunch

class CardTileService : TileService() {
    override fun onStartListening() {
        super.onStartListening()
        qsTile?.let { tile ->
            tile.state = Tile.STATE_INACTIVE
            tile.updateTile()
        }
    }

    override fun onClick() {
        super.onClick()
        // On 34+ SystemUI dismisses keyguard when launching the PendingIntent.
        // Asking it to dismiss twice can lose the launch during the PIN transition.
        if (Build.VERSION.SDK_INT < 34 && isLocked) unlockAndRun(::showCard) else showCard()
    }

    private fun showCard() {
        val intent = CardLaunch().intent(this)
        // isMutable = false: PendingIntentCompat adds FLAG_IMMUTABLE itself.
        val launch = PendingIntentActivityWrapper(this, 0, intent, 0, false)
        TileServiceCompat.startActivityAndCollapse(this, launch)
    }
}
