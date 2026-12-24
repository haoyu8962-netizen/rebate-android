package com.couli.app.gallery

import android.app.Application
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.couli.app.trade.OriginalImage
import com.couli.app.web.Fx24BridgeFixture
import com.couli.core.bridge.BridgeCode
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.annotation.LooperMode

/** 桥 media.saveImage 在真实 App 接线上的样子：能存的设备声明并逐张返回；Android 8、9（没有相册写入口）不声明、回 90001。 */
@RunWith(AndroidJUnit4::class)
@Config(application = Application::class, sdk = [36])
@LooperMode(LooperMode.Mode.PAUSED)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class BridgeSaveImagesTest {
    private var fixture: Fx24BridgeFixture? = null
    private val album = MemoryAlbum()

    @After
    fun close() {
        fixture?.close()
    }

    private fun start(album: GalleryAlbum?): Fx24BridgeFixture {
        val saver =
            GallerySaver(album, { url, _ ->
                if (url.endsWith("/bad.png")) {
                    OriginalImage.Failed(OriginalImage.Reason.UNAVAILABLE)
                } else {
                    OriginalImage.Ready(GalleryFixtures.png())
                }
            })
        return Fx24BridgeFixture(gallery = saver).also {
            fixture = it
            it.start()
        }
    }

    private fun JsonObject.code() = getValue("code").jsonPrimitive.int

    @Test
    fun aTrustedPageGetsOneResultPerImage() {
        val bridge = start(album)
        assertTrue(METHOD in bridge.host.declaredMethods)
        val reply = bridge.call(METHOD, PARAMS)
        assertEquals(0, reply.code())
        val expected =
            """{"total":2,"succeeded":1,"failed":1,"cancelled":0,"items":[{"index":0,"status":"saved"},
            {"index":1,"status":"failed","reason":"download_failed"}]}"""
        assertEquals(Json.parseToJsonElement(expected), reply.getValue("data").jsonObject)
        assertEquals(1, album.saved.size)
    }

    @Test
    fun aSignedOutPageCannotSave() {
        val bridge = start(album)
        bridge.clearSession()
        assertEquals(BridgeCode.NOT_LOGGED_IN, bridge.call(METHOD, PARAMS).code())
        assertTrue(album.saved.isEmpty())
    }

    @Test
    fun aRemotelyDisabledMethodDoesNotSave() {
        val bridge = start(album)
        bridge.updateDisabled(METHOD)
        assertFalse(METHOD in bridge.host.declaredMethods)
        assertEquals(BridgeCode.NOT_ALLOWED, bridge.call(METHOD, PARAMS).code())
        assertTrue(album.saved.isEmpty())
    }

    @Test
    fun anOldSystemDoesNotDeclareTheMethodAndNeverAsksForPermission() {
        val bridge = start(null)
        assertFalse(METHOD in bridge.host.declaredMethods)
        assertEquals(BridgeCode.NOT_SUPPORTED, bridge.call(METHOD, PARAMS).code())
    }

    private companion object {
        const val METHOD = "media.saveImage"
        val PARAMS =
            Json
                .parseToJsonElement("""{"urls":["https://img.example.test/ok.png","https://img.example.test/bad.png"]}""")
                .jsonObject
    }
}
