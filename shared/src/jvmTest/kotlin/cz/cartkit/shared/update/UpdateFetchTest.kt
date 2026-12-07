package cz.cartkit.shared.update

import cz.cartkit.shared.flyer.HttpResult
import kotlinx.coroutines.*
import kotlin.test.*

class UpdateFetchTest {
    private val ok = HttpResult(200, document.encodeToByteArray())

    @Test fun fallsBackAndFollowsGithubAssets() = runBlocking {
        val visited = mutableListOf<String>()
        val tag = "$REPO/releases/download/v1.0.1/latest.json"
        val asset = "https://release-assets.githubusercontent.com/asset?sig=a%2Fb"
        val result = checkForUpdate(urls, UpdateHttp { url ->
            visited += url
            when (url) {
                urls.webManifest -> HttpResult(404)
                urls.githubManifest -> HttpResult(302, location = tag)
                tag -> HttpResult(302, location = asset)
                asset -> ok
                else -> error("Unexpected request")
            }
        })
        assertEquals(listOf(urls.webManifest, urls.githubManifest, tag, asset), visited)
        assertEquals(UpdateSource.GITHUB, assertIs<CheckResult.Accepted>(result).source)
    }

    @Test fun badRedirectsAreTypedFailures() = runBlocking {
        for (target in listOf("http://github.com/x", "https://github.com.other.test/x", "/path", "relative",
            "//github.com/x", "https://a@github.com/x", "https://github.com:8443/x", null)) {
            var calls = 0
            val result = checkForUpdate(urls, UpdateHttp { calls++; HttpResult(302, location = target) })
            assertEquals(CheckResult.Failed(UpdateError.REDIRECT), result)
            assertEquals(2, calls)
        }
        var calls = 0
        val loop = checkForUpdate(urls, UpdateHttp { calls++; HttpResult(308, location = it) })
        assertEquals(CheckResult.Failed(UpdateError.REDIRECT), loop)
        assertEquals(8, calls)
        assertFalse(urls.allowsRedirect(UpdateSource.WEB, urls.githubManifest))
        assertFalse(urls.allowsRedirect(UpdateSource.GITHUB, urls.webManifest))
    }

    @Test fun sourceBudgetAndCancellation() = runBlocking {
        assertEquals(5000L, SOURCE_TIMEOUT_MS)
        var calls = 0
        val waiting = UpdateHttp {
            calls++
            if (it == urls.webManifest) awaitCancellation()
            ok
        }
        assertIs<CheckResult.Accepted>(checkForUpdate(urls, waiting, timeoutMs = 100))
        assertEquals(2, calls)
        val entered = CompletableDeferred<Unit>()
        val pending = async {
            checkForUpdate(urls, UpdateHttp {
                assertEquals(urls.webManifest, it)
                entered.complete(Unit)
                awaitCancellation()
            })
        }
        entered.await()
        pending.cancel()
        assertFailsWith<CancellationException> { pending.await() }
        Unit
    }

    @Test fun redirectHopsShareTheDeadline() = runBlocking {
        var hops = 0
        val result = checkForUpdate(urls, UpdateHttp { url ->
            if (url == urls.githubManifest) return@UpdateHttp ok
            delay(180)
            hops++
            if (url == urls.webManifest) HttpResult(307, location = "$PAGE/next") else ok
        }, timeoutMs = 300)
        assertEquals(UpdateSource.GITHUB, assertIs<CheckResult.Accepted>(result).source)
        assertTrue(hops <= 1)
    }

    @Test fun signerMismatchDoesNotTriggerFallback() = runBlocking {
        var calls = 0
        val result = checkForUpdate(urls, UpdateHttp { calls++; ok })
        val info = assertIs<CheckResult.Accepted>(result).info
        assertFalse(updateStatus(info, 1, 35, null, listOf("ff".repeat(32))))
        assertEquals(1, calls)
    }

    @Test fun invalidWebDocumentTriesBackup() = runBlocking {
        val result = checkForUpdate(urls, UpdateHttp { if (it == urls.webManifest) HttpResult(200) else ok })
        assertEquals(UpdateSource.GITHUB, assertIs<CheckResult.Accepted>(result).source)
    }
}
