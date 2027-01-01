package com.couli.core.network

import android.app.Application
import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.core.config.CouliPreferenceNamespaces
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config

/**
 * 同一段密文只真解一次（[SecretCipher.keySerial]）：主线程一次点按会读几十遍会话，每遍都找 Keystore 会卡住界面。
 * 值改了、删了、别处改了、密钥删了之后，都不能再给出记着的旧值。
 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class)
class SecureStorageOnceTest {
    private val context: Context = ApplicationProvider.getApplicationContext()
    private val cipher = CountingCipher()
    private val storage = EncryptedPreferences(context, cipher)
    private val raw get() = context.getSharedPreferences(CouliPreferenceNamespaces.SESSION, Context.MODE_PRIVATE)

    /** 可逆的假加密；每次加密的密文都不同（同真的 GCM），删过密钥的旧密文解不开。 */
    private class CountingCipher(
        private val remembers: Boolean = true,
    ) : SecretCipher {
        var opened = 0
        var down = false
        var beforeDecrypt: () -> Unit = {}
        private var key: Byte = 1
        private var salt: Byte = 0

        override val keySerial: Long? get() = key.toLong().takeIf { remembers }

        override fun encrypt(plain: ByteArray): ByteArray {
            salt++
            return byteArrayOf(key, salt) + plain.map { it.toInt().inv().toByte() }
        }

        override fun decrypt(sealed: ByteArray): ByteArray {
            opened += 1
            if (down) throw SecureStorageReadException("暂时不可用")
            check(sealed[0] == key) { "密钥已删" }
            val plain = sealed.drop(2).map { it.toInt().inv().toByte() }.toByteArray()
            beforeDecrypt()
            return plain
        }

        override fun destroyKey() {
            key++
        }
    }

    @Before
    fun clean() {
        raw.edit().clear().commit()
    }

    private fun text(key: String = "k") = (storage.read(key) as? StoredValue.Present)?.text

    @Test
    fun readingTheSessionAgainDoesNotOpenItAgain() {
        val tokens = KeystoreSessionTokens(storage)
        tokens.save("a", "r", SessionScopeRaw.FULL, "user-1")
        tokens.readSession()
        val once = cipher.opened
        repeat(20) {
            assertEquals("a", tokens.accessToken)
            assertEquals("user-1", tokens.userId)
            tokens.persistedLoginEpoch()
        }
        assertEquals(once, cipher.opened)
        tokens.save("a2", "r2", SessionScopeRaw.FULL, "user-2")
        assertEquals("a2", tokens.accessToken)
        assertEquals("user-2", tokens.userId)
        tokens.clear()
        assertNull(tokens.accessToken)
    }

    @Test
    fun aDestroyedKeyEndsWhatWasRemembered() {
        val tokens = KeystoreSessionTokens(storage)
        tokens.save("a", "r", SessionScopeRaw.FULL)
        assertEquals("a", tokens.accessToken)
        cipher.destroyKey()
        assertNull(tokens.accessToken)
    }

    @Test
    fun aKeyDestroyedWhileOpeningIsNotRemembered() {
        storage.putAll(mapOf("k" to "v"))
        cipher.beforeDecrypt = { cipher.destroyKey() }
        text()
        cipher.beforeDecrypt = {}
        assertEquals(StoredValue.Corrupt, storage.read("k"))
    }

    @Test
    fun aValueChangedOrRemovedByAnotherInstanceIsReadAgain() {
        storage.putAll(mapOf("k" to "v"))
        assertEquals("v", text())
        val other = EncryptedPreferences(context, cipher)
        other.putAll(mapOf("k" to "w"))
        assertEquals("w", text())
        other.remove("k")
        assertEquals(StoredValue.Absent, storage.read("k"))
        raw.edit().putInt("k", 1).commit()
        assertEquals(StoredValue.Corrupt, storage.read("k"))
    }

    @Test
    fun onlyASuccessfulReadIsRemembered() {
        storage.putAll(mapOf("k" to "v"))
        cipher.down = true
        assertEquals(StoredValue.Failed, storage.read("k"))
        cipher.down = false
        assertEquals("v", text())
        // 已经解开过的，系统密钥库之后暂时不可用也读得出
        cipher.down = true
        assertEquals("v", text())
    }

    @Test
    fun aCipherWithoutASerialIsAskedEveryTime() {
        val plain = CountingCipher(remembers = false)
        val each = EncryptedPreferences(context, plain)
        each.putAll(mapOf("k" to "v"))
        repeat(3) { each.read("k") }
        assertEquals(3, plain.opened)
    }
}
