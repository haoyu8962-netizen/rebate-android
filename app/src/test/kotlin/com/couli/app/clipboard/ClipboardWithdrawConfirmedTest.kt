@file:OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)

package com.couli.app.clipboard

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.AppPrivacy
import com.couli.core.clipboard.ClipRead
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.network.ApiResult
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import java.io.File
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 撤回同意以确认那一刻为准（规划/03 §4.6）：等撤回请求返回的这段时间里，剪贴板不再读、不再上传，在途识别的结果也不显示。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ClipboardWithdrawConfirmedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private fun consented(): AppPrivacy {
        context.deleteSharedPreferences(CouliPreferenceNamespaces.PRIVACY_DECISION)
        val store =
            SharedPreferencesPrivacyStore(context).apply {
                consentedVersion = "1"
                consentedAtMillis = 1L
                decisionRaw = PrivacyDecision.CONSENTED.raw
            }
        val gate = PrivacyGate(store, clock = { 1L }, bundledPolicyVersion = "1").apply { withdrawalCleanup = {} }
        return AppPrivacy(gate, environmentSettled = { true }, clock = { 1L }).also { it.coldStart() }
    }

    @Test
    fun nothingIsReadUploadedOrShownWhileTheWithdrawalIsInFlight() =
        runTest {
            val privacy = consented()
            Clipboard0724Fixture(this).use { f ->
                f.clipboard.connect(privacy, f.routing, cleaners = null)
                val hold = CompletableDeferred<ApiResult>()
                f.held += hold
                f.system.content = ClipRead.Text(Clipboard0724Fixture.LINK)
                f.foreground()
                assertEquals("对照：确认之前照常识别", 1, f.parseBodies().size)
                val reads = f.system.reads

                privacy.withdrawConfirmed()
                f.privacy = privacy.collectionConclusion
                hold.complete(f.response)
                f.settle()
                assertNull("在途的结果不再显示", f.clipboard.result.value)
                f.now += Clipboard0724Fixture.DAY
                f.nextRound("另一条 ${Clipboard0724Fixture.LINK}")
                assertEquals("不再读", reads, f.system.reads)
                assertEquals("不再上传", 1, f.parseBodies().size)
            }
        }

    /** 只在等待撤回的这段时间按基本模式算：撤回做完、重新同意之后照常。 */
    @Test
    fun agreeingAgainAfterTheWithdrawalRestoresCollection() {
        val privacy = consented()
        assertEquals(PrivacyState.CONSENTED, privacy.collectionConclusion)
        privacy.withdrawConfirmed()
        assertEquals("隐私结论要到本地撤回之后才变", PrivacyState.CONSENTED, privacy.conclusion)
        assertEquals(PrivacyState.BASIC_MODE, privacy.collectionConclusion)
        privacy.withdraw()
        privacy.requestFullFunction()
        privacy.agree()
        assertEquals(PrivacyState.CONSENTED, privacy.collectionConclusion)
    }

    /** 装配在 AppModule：按源码核对，接回 conclusion 就退回「等撤回请求返回才停」。 */
    @Test
    fun theAppWiresTheClipboardToIt() {
        val root = generateSequence(File("").absoluteFile) { it.parentFile }.first { File(it, "settings.gradle.kts").exists() }
        val module = File(root, "app/src/main/kotlin/com/couli/app/AppModule.kt").readText()
        val clipboard = module.substringAfter("        AppClipboard(\n").substringBefore("        ).also")
        assertTrue(clipboard.contains("privacy = { privacy.collectionConclusion },"))
    }
}
