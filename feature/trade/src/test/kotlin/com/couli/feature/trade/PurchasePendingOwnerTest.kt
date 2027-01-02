package com.couli.feature.trade

import com.couli.core.network.IdentityVerdict
import com.couli.core.network.SessionIdentity
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** 购买待办归哪一次登录（BR-ID-10「退出登录、切换账号时清除」）：同一进程、重启之后、没有持久化登录世代的旧会话。 */
class PurchasePendingOwnerTest {
    private val guest = SessionIdentity(known = true, account = null, loginEpoch = 0L, partition = null)
    private val member = SessionIdentity(known = true, account = "fixture-member-a", loginEpoch = 2L, partition = "fixture-login-2")
    private val params = JsonObject(mapOf("link_id" to JsonPrimitive("link-1")))

    private fun stamped(who: SessionIdentity) = PurchasePendingOwner.stamp(params, who)

    /** 换一个进程读到的同一条记录。 */
    private fun afterRestart(who: SessionIdentity) =
        JsonObject(stamped(who) + ("client_owner_process" to JsonPrimitive("fixture-old-process")))

    private fun check(
        expected: IdentityVerdict,
        params: JsonObject,
        now: SessionIdentity,
    ) = assertEquals(expected, PurchasePendingOwner.verdict(params, now))

    @Test
    fun withoutAPersistedLoginOnlyTheSameProcessCanTell() {
        val old = member.copy(partition = null)
        check(IdentityVerdict.SAME, stamped(old), old)
        check(IdentityVerdict.CHANGED, stamped(old), old.copy(loginEpoch = 3L))
        check(IdentityVerdict.CHANGED, afterRestart(old), old)
        check(IdentityVerdict.CHANGED, afterRestart(old), member)
        check(IdentityVerdict.CHANGED, afterRestart(member), old)
    }

    @Test
    fun aPersistedLoginIsComparedAcrossProcesses() {
        check(IdentityVerdict.SAME, afterRestart(member), member.copy(loginEpoch = 0L))
        check(IdentityVerdict.CHANGED, afterRestart(member), member.copy(partition = "fixture-login-3"))
        check(IdentityVerdict.CHANGED, afterRestart(member), member.copy(account = "fixture-member-b"))
        check(IdentityVerdict.CHANGED, afterRestart(member), guest)
        check(IdentityVerdict.UNKNOWN, afterRestart(member), SessionIdentity.unknown(2L))
    }

    /** 确认是游客登记的：同一进程里由随后登录的人继续，重启之后谁都不给。 */
    @Test
    fun aGuestsPurchaseGoesOnOnlyInTheSameProcess() {
        check(IdentityVerdict.ADOPT, stamped(guest), member)
        check(IdentityVerdict.ADOPT, stamped(guest), guest)
        check(IdentityVerdict.CHANGED, afterRestart(guest), member)
        check(IdentityVerdict.CHANGED, afterRestart(guest), guest)
        check(IdentityVerdict.UNKNOWN, stamped(guest), SessionIdentity.unknown(2L))
    }

    /** 登记时读不出是谁，之后读得出了：同一进程、登录序号没变才继续。 */
    @Test
    fun anUnreadableOwnerGoesOnOnlyForTheSameLogin() {
        val unread = stamped(SessionIdentity.unknown(member.loginEpoch))
        for (now in listOf(member, member.copy(partition = null), guest.copy(loginEpoch = member.loginEpoch))) {
            assertTrue("$now：继续", PurchasePendingOwner.verdict(unread, now) in setOf(IdentityVerdict.SAME, IdentityVerdict.ADOPT))
        }
        check(IdentityVerdict.UNKNOWN, unread, SessionIdentity.unknown(member.loginEpoch))
        val later = member.loginEpoch + 1
        for (now in listOf(member.copy(loginEpoch = later), OTHER.copy(loginEpoch = later), guest.copy(loginEpoch = later))) {
            check(IdentityVerdict.CHANGED, unread, now)
        }
    }

    /** 登记时连登录序号都没读到过，或进程已经重启：证明不了是谁的，谁都不给。 */
    @Test
    fun anUnreadableOwnerThatCannotBeProvedBelongsToNobody() {
        val neverRead = stamped(SessionIdentity.unknown(Long.MIN_VALUE))
        val restarted = afterRestart(SessionIdentity.unknown(member.loginEpoch))
        for (record in listOf(neverRead, restarted)) {
            for (now in listOf(
                member,
                OTHER,
                guest,
                guest.copy(loginEpoch = member.loginEpoch),
            )) {
                check(IdentityVerdict.CHANGED, record, now)
            }
        }
    }

    /** 旧版本存下的记录没有会员、也没说是游客还是读不出：谁都不给，不抛错。 */
    @Test
    fun anOlderRecordThatDoesNotSayWhoBelongsToNobody() {
        for (who in listOf(guest, SessionIdentity.unknown(member.loginEpoch))) {
            val older = JsonObject(stamped(who).filterKeys { it in params || it in OLDER_FIELDS })
            for (now in listOf(member, OTHER, guest, guest.copy(loginEpoch = member.loginEpoch))) check(IdentityVerdict.CHANGED, older, now)
        }
    }

    /** 没有归属、归属字段不是原来的样子：谁都不给，不抛错。 */
    @Test
    fun aRecordWithoutAReadableOwnerBelongsToNobody() {
        check(IdentityVerdict.CHANGED, params, member)
        check(IdentityVerdict.CHANGED, params, guest)
        for (field in listOf("client_owner_account", "client_owner_process", "client_owner_login_seq")) {
            for (broken in listOf(JsonNull, JsonPrimitive(7), JsonObject(emptyMap()))) {
                check(IdentityVerdict.CHANGED, JsonObject(afterRestart(member.copy(partition = null)) + (field to broken)), member)
            }
        }
    }

    /** 落盘的是账号标签，不是用户 id 原文。 */
    @Test
    fun theAccountItselfIsNotStored() {
        assertFalse(stamped(member).toString().contains("fixture-member-a"))
    }

    /** 每登记一次就是另一次购买，哪怕同一个人、同一件商品、内容一样；续时还是同一次。 */
    @Test
    fun eachRegistrationIsItsOwnPurchase() {
        val marks = List(3) { PurchasePendingOwner.purchaseOf(stamped(member)) }
        assertFalse("都有标识：$marks", marks.any { it.isNullOrBlank() })
        assertEquals("各不相同：$marks", 3, marks.toSet().size)
        var now = 0L
        val pending = MemoryPurchasePending { now }
        pending.register(stamped(member))
        val registered = checkNotNull(pending.peek()).let(PurchasePendingOwner::purchaseOf)
        now += 60_000L
        pending.stepDone()
        assertEquals("续时不换", registered, checkNotNull(pending.peek()).let(PurchasePendingOwner::purchaseOf))
    }

    /** 旧版本登记的没有标识，字段不是原来的样子也当没有，不抛错。 */
    @Test
    fun aRecordWithoutAReadableMarkHasNone() {
        assertNull(PurchasePendingOwner.purchaseOf(params))
        for (broken in listOf(JsonNull, JsonPrimitive(7), JsonObject(emptyMap()))) {
            assertNull(PurchasePendingOwner.purchaseOf(JsonObject(stamped(member) + ("client_purchase" to broken))))
        }
    }

    private companion object {
        val OTHER = SessionIdentity(known = true, account = "fixture-member-b", loginEpoch = 3L, partition = "fixture-login-3")

        /** 旧版本写进记录的归属字段。 */
        val OLDER_FIELDS = setOf("client_owner_account", "client_owner_login", "client_owner_login_seq", "client_owner_process")
    }
}
