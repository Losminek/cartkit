package cz.cartkit.app

import android.os.Process
import androidx.test.ext.junit.runners.AndroidJUnit4
import cz.cartkit.shared.chain.*
import java.io.IOException
import kotlin.time.Clock
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class LogoLoggingTest {
    @Test fun failedTransportLeavesNoUrlInProcessLog() = runBlocking {
        val marker = "logo-marker-7f3a"
        val host = "$marker.example.test"
        var calls = 0
        val cache = object : LogoCache {
            var state = LogoAttempt()
            override fun attempt(chain: String) = state
            override fun record(chain: String, attempt: LogoAttempt) { state = attempt }
            override fun store(chain: String, bytes: ByteArray) = error("unexpected store")
            override fun remove(chain: String) = error("unexpected remove")
            override fun clear() = Unit
        }
        LogoService(setOf("market"), LogoUrlSource { "https://$host/x" }, { setOf(host) },
            LogoTransport { url, _ -> calls++; throw IOException("Test failure $url") }, cache, Clock.System)
            .refresh("market")
        assertEquals(1, calls)
        val witness = "process-log-" + System.nanoTime()
        android.util.Log.i("CartKitTest", witness)
        val logcat = Runtime.getRuntime().exec(arrayOf("logcat", "-d", "--pid=" + Process.myPid()))
        try {
            val logs = logcat.inputStream.bufferedReader().use { it.readText() }
            assertEquals(0, logcat.waitFor())
            assertTrue("Cannot read own process log", witness in logs)
            assertFalse("Process log contains the request marker", marker in logs)
        } finally { logcat.destroy() }
    }
}
