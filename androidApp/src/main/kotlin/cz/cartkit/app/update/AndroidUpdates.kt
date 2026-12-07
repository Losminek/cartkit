package cz.cartkit.app.update

import android.app.Application
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import androidx.activity.ComponentActivity
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import cz.cartkit.app.BuildConfig
import cz.cartkit.app.recipes.Recipes
import cz.cartkit.shared.flyer.OkFlyerHttpPort
import cz.cartkit.shared.update.*
import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.withContext

internal val updateUrls = UpdateUrls(BuildConfig.CARTKIT_WEB_BASE, BuildConfig.CARTKIT_REPO_URL)

private class Preferences(app: Application) : UpdateStore {
    private val prefs by lazy { app.getSharedPreferences("update", Context.MODE_PRIVATE) }

    override fun load(parseBody: (ByteArray) -> UpdateInfo?): UpdateState {
        val cached = prefs.getString("body", null)?.takeIf { it.length <= 4 * ((UPDATE_MAX_BYTES + 2) / 3) }
        val info = cached?.let {
            try { parseBody(Base64.decode(it, Base64.NO_WRAP)) }
            catch (_: IllegalArgumentException) { null }
        }
        return UpdateState(
            enabled = prefs.getBoolean("enabled", true),
            lastAttempt = prefs.getLong("attempt", -1).takeUnless { it == -1L },
            lastSuccess = prefs.getLong("success", -1).takeUnless { it == -1L },
            failed = prefs.getBoolean("failed", false),
            info = info,
            dismissed = prefs.getInt("dismissed", -1).takeIf { it >= 0 },
        )
    }

    override fun enable(value: Boolean) = prefs.edit().putBoolean("enabled", value).apply()
    override fun hide(code: Int) = prefs.edit().putInt("dismissed", code).apply()

    override fun completed(time: Long, result: CheckResult) {
        val edit = prefs.edit().putLong("attempt", time).putBoolean("failed", result is CheckResult.Failed)
        if (result is CheckResult.Accepted) {
            edit.putLong("success", time).putString("source", result.source?.name?.lowercase())
                .putString("body", Base64.encodeToString(result.body.encodeToByteArray(), Base64.NO_WRAP))
        }
        edit.apply()
    }
}

@Suppress("DEPRECATION")
private fun currentSigners(app: Application): List<String> = try {
    val pkg = app.packageManager.getPackageInfo(app.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
    pkg.signingInfo?.apkContentsSigners.orEmpty().map { signature ->
        MessageDigest.getInstance("SHA-256").digest(signature.toByteArray()).toHexString()
    }
} catch (_: SecurityException) {
    emptyList()
} catch (_: PackageManager.NameNotFoundException) {
    emptyList()
}

private object AndroidUpdates {
    private var session: UpdateSession? = null

    fun session(app: Application): UpdateSession {
        session?.let { return it }
        val http by lazy { PortUpdateHttp(OkFlyerHttpPort(Recipes.http, timeoutMs = SOURCE_TIMEOUT_MS)) }
        return UpdateSession(Preferences(app), MainScope(), !BuildConfig.DEBUG, System::currentTimeMillis,
            BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT, { currentSigners(app) }) {
            withContext(Dispatchers.IO) {
                if (BuildConfig.DEBUG) {
                    checkWithFixture(File(app.filesDir, "update-fixture.json"), updateUrls, http)
                } else checkForUpdate(updateUrls, http)
            }
        }.also { session = it }
    }
}

internal fun ComponentActivity.updateModel(): UpdateViewModel {
    val factory = viewModelFactory { initializer { UpdateViewModel(AndroidUpdates.session(application)) } }
    return ViewModelProvider(this, factory)[UpdateViewModel::class.java]
}
