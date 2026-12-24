package com.couli.app.clipboard

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.privacy.AppPrivacy
import com.couli.app.routing.AppRouting
import com.couli.core.config.CouliPreferenceNamespaces
import com.couli.core.config.EnvironmentGate
import com.couli.core.config.EnvironmentStartupReconciler
import com.couli.core.network.ApiCall
import com.couli.core.network.ApiResult
import com.couli.core.network.CallEpochs
import com.couli.core.network.CallOwnership
import com.couli.core.network.PageApi
import com.couli.core.privacy.PrivacyDecision
import com.couli.core.privacy.PrivacyGate
import com.couli.core.privacy.SharedPreferencesPrivacyStore
import com.couli.core.router.PrivacyState
import com.couli.feature.login.PendingInviteCode
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.cancel
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/** 运行中拒绝补同意（10004）也是「已同意 → 基本模式」，但不是撤回：剪贴板不通知撤回钩子；对照真撤回会通知。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
class ClipboardRenewalDeclinedTest {
    private val context: Context = ApplicationProvider.getApplicationContext()

    private object NoApi : PageApi {
        override suspend fun send(call: ApiCall): ApiResult = error("不发请求")

        override fun cancelOwned(owner: CallOwnership) = Unit

        override fun epochs() = CallEpochs(0, 0)
    }

    @Test
    fun aDeclinedRenewalIsNotAWithdrawal() {
        context.deleteSharedPreferences(CouliPreferenceNamespaces.PRIVACY_DECISION)
        val store =
            SharedPreferencesPrivacyStore(context).apply {
                consentedVersion = "1"
                consentedAtMillis = 1L
                decisionRaw = PrivacyDecision.CONSENTED.raw
            }
        val gate = PrivacyGate(store, clock = { 1L }, bundledPolicyVersion = "1").apply { withdrawalCleanup = {} }
        val privacy = AppPrivacy(gate, environmentSettled = { true }, clock = { 1L }).also { it.coldStart() }
        val environment = EnvironmentGate { EnvironmentStartupReconciler.Outcome.UNCHANGED }.also { it.settleAtStartup() }
        val routing = AppRouting(context, environment, clock = { 1L })
        val scope = MainScope()
        var withdrawals = 0
        val clipboard =
            AppClipboard(
                system = CountingClipboard0724(),
                api = NoApi,
                routing = routing,
                privacy = { privacy.conclusion },
                promptShowing = { privacy.promptShowing },
                configData = { Clipboard0724Fixture.json("{}") },
                prefs = ClipboardPreferences(context, SampleCipher),
                clock = { 1L },
                onImportConsentWithdrawn = { withdrawals += 1 },
                workScope = scope,
                pendingInvite = PendingInviteCode(),
            )
        clipboard.connect(privacy, routing, cleaners = null)

        privacy.declineRenewal()
        assertEquals(PrivacyState.BASIC_MODE, privacy.conclusion)
        assertEquals("不是撤回", 0, withdrawals)

        privacy.requestFullFunction()
        privacy.agree()
        privacy.withdraw()
        assertEquals("真撤回", 1, withdrawals)
        scope.cancel()
    }
}
