package cz.cartkit.app.flyers

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import cz.cartkit.shared.chain.ChainCatalog
import cz.cartkit.shared.flyer.FlyerWebLinks

internal fun recipeWebUrl(active: FlyerWebLinks, chain: String) =
    if (ChainCatalog.entries.any { it.id == chain }) active.webUrl(chain).takeIf { it.isNotBlank() } else null

internal fun launchFlyerWeb(url: String?, tab: (String) -> Unit, browser: (String) -> Unit): Boolean {
    if (url == null) return false
    return try {
        tab(url)
        true
    } catch (_: ActivityNotFoundException) {
        try {
            browser(url)
            true
        } catch (_: ActivityNotFoundException) { false }
    }
}

internal fun Context.openFlyerWeb(url: String?) = launchFlyerWeb(url,
    { CustomTabsIntent.Builder().build().launchUrl(this, it.toUri()) },
    { startActivity(Intent(Intent.ACTION_VIEW, it.toUri())) })

internal fun Context.openKupi(url: String): Boolean = try {
    startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    true
} catch (_: ActivityNotFoundException) {
    false
}
