package com.couli.app.me

import android.os.Looper
import com.couli.feature.me.MeEnv
import com.couli.feature.me.MeIdentity

/** [ledger] 记页面出口；这里只多记进强更的次数、主线程以外现算身份的次数，并能设定「本次运行遇到过 10006」。 */
internal class MeBalanceEnv(
    val ledger: MeVisualEnv = MeVisualEnv(),
) : MeEnv by ledger {
    var forceUpdates = 0
    var banSeen = false

    /** 在主线程以外现算身份的次数：正式接线只许主线程调。 */
    @Volatile var identityOffMain = 0

    override fun identity(): MeIdentity {
        if (Looper.myLooper() != Looper.getMainLooper()) identityOffMain += 1
        return ledger.identity()
    }

    override fun forceUpdate() {
        forceUpdates += 1
    }

    override fun enteredBy10006(identity: MeIdentity) = banSeen
}
