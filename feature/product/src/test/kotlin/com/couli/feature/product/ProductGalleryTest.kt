package com.couli.feature.product

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import org.junit.Assert.assertEquals
import org.junit.Test

class ProductGalleryTest {
    private val fallback = "https://img.test/seed"
    private val urls = (1..12).map { "https://img.test/$it" }

    @Test
    fun missingEmptyAndSeedUseOriginalImage() {
        assertEquals(listOf(fallback), galleryUrls(JsonObject(emptyMap()), fallback))
        assertEquals(listOf(fallback), galleryUrls(product(emptyList()), fallback))
        assertEquals(listOf(fallback), galleryUrls(product(listOf("", "http://img.test/0")), fallback))
        assertEquals(emptyList<String>(), galleryUrls(JsonObject(emptyMap()), null))
    }

    @Test
    fun oneTwoNineOrMoreKeepServerOrderWithoutAddingTheFallback() {
        for (count in listOf(1, 2, 9, 12)) {
            val input = urls.take(count)
            assertEquals(input.take(9), galleryUrls(product(input), fallback))
        }
    }

    @Test
    fun validatesAndDeduplicatesBeforeTheLimit() {
        val input = listOf(" ", "https://", "http://img.test/3", " ${urls.first()} ", urls.first()) + urls
        assertEquals(urls.take(9), galleryUrls(product(input), fallback))
    }

    private fun product(images: List<String>) =
        buildJsonObject {
            put("images", buildJsonArray { images.forEach { add(buildJsonObject { put("url", it) }) } })
        }
}
