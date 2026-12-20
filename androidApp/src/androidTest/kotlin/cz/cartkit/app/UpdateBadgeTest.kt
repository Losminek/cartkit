package cz.cartkit.app

import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.viewmodel.initializer
import androidx.lifecycle.viewmodel.viewModelFactory
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import cz.cartkit.app.lists.ListStorageRule
import cz.cartkit.app.update.*
import cz.cartkit.shared.flyer.HttpResult
import cz.cartkit.shared.update.*
import java.nio.file.Files
import java.security.MessageDigest
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.ExternalResource
import org.junit.rules.RuleChain
import org.junit.rules.TestRule

class UpdateBadgeTest {
    private val ui = createAndroidComposeRule<MainActivity>()
    private val context = InstrumentationRegistry.getInstrumentation().targetContext
    private val fixture = context.filesDir.resolve("update-fixture.json")
    private val requests = AtomicInteger()
    private lateinit var injected: UpdateSession

    @Suppress("DEPRECATION")
    private fun signer(): String {
        val info = context.packageManager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        val cert = requireNotNull(info.signingInfo).apkContentsSigners.single()
        return MessageDigest.getInstance("SHA-256").digest(cert.toByteArray()).toHexString()
    }

    private fun document(code: Int): String {
        val name = "${code / 10000}.${code / 100 % 100}.${code % 100}"
        return """{"schema":1,"versionName":"$name","versionCode":$code,"minSdk":29,
            "certSha256":"${signer()}","pageUrl":"${BuildConfig.CARTKIT_WEB_BASE}"}"""
    }

    // Install in the activity's own store before onStart. The debug fixture reader and UI
    // are real. Only persistence and the response after removing the fixture are isolated.
    private val callback = ActivityLifecycleCallback { activity, stage ->
        if (activity is MainActivity && stage == Stage.CREATED) {
            val store = object : UpdateStore {
                override fun load(parseBody: (ByteArray) -> UpdateInfo?) = UpdateState()
                override fun completed(time: Long, result: CheckResult) = Unit
                override fun enable(value: Boolean) = Unit
                override fun hide(code: Int) = Unit
            }
            val session = UpdateSession(store, activity.lifecycleScope, false, System::currentTimeMillis,
                BuildConfig.VERSION_CODE, Build.VERSION.SDK_INT, { listOf(signer()) }) {
                withContext(Dispatchers.IO) {
                    checkWithFixture(fixture, updateUrls) {
                        requests.incrementAndGet()
                        HttpResult(200, document(BuildConfig.VERSION_CODE).encodeToByteArray())
                    }
                }
            }
            ViewModelProvider(activity, viewModelFactory { initializer { UpdateViewModel(session) } })[UpdateViewModel::class.java]
            injected = session
        }
    }

    private val inject = object : ExternalResource() {
        override fun before() = ActivityLifecycleMonitorRegistry.getInstance().addLifecycleCallback(callback)
        override fun after() = ActivityLifecycleMonitorRegistry.getInstance().removeLifecycleCallback(callback)
    }

    @get:Rule val rules: TestRule = RuleChain.outerRule(ListStorageRule()).around(inject).around(ui)

    @Test fun availableStateIsOnSettingsTabUntilSuccessfulCheckWithoutOffer() {
        assertTrue(BuildConfig.DEBUG)
        ui.runOnIdle { assertSame(injected, ui.activity.updateModel().session) }
        val tab = hasText(context.getString(R.string.settings)) and hasClickAction()
        val available = SemanticsMatcher.expectValue(SemanticsProperties.StateDescription, context.getString(R.string.update_badge))
        val noState = !SemanticsMatcher.keyIsDefined(SemanticsProperties.StateDescription)
        val check = ui.onNodeWithText(context.getString(R.string.update_now))
        val saved = if (fixture.exists()) Files.move(fixture.toPath(),
            Files.createTempDirectory(context.cacheDir.toPath(), "badge-").resolve(fixture.name)) else null
        try {
            fixture.writeText(document(BuildConfig.VERSION_CODE + 1))
            ui.waitUntil(10_000) { ui.onAllNodes(tab and noState).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(tab and noState).performClick()
            ui.waitUntil(10_000) {
                ui.onAllNodes(hasText(context.getString(R.string.update_now)) and isEnabled()).fetchSemanticsNodes().isNotEmpty()
            }
            val actionLeft = check.performScrollTo().fetchSemanticsNode().boundsInRoot.left
            for (id in listOf(R.string.update_version, R.string.update_last_check)) {
                val label = ui.onNodeWithText(context.getString(id)).performScrollTo()
                assertTrue(label.fetchSemanticsNode().boundsInRoot.left > actionLeft)
            }
            check.performScrollTo().performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(tab and available).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(tab and available).assertIsDisplayed()
            assertEquals(0, requests.get())
            Files.delete(fixture.toPath())
            check.performScrollTo().performClick()
            ui.waitUntil(10_000) { ui.onAllNodes(tab and noState).fetchSemanticsNodes().isNotEmpty() }
            ui.onNode(tab and noState).assertIsDisplayed()
            assertEquals(1, requests.get())
        } finally {
            Files.deleteIfExists(fixture.toPath())
            if (saved != null) {
                Files.move(saved, fixture.toPath())
                Files.delete(saved.parent)
            }
        }
    }
}
