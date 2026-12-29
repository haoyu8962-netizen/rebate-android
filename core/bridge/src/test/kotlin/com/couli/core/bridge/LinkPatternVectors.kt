package com.couli.core.bridge

import java.io.File
import java.security.MessageDigest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 链接形态表的两份三端共用向量，都是原样文件，测试不改写：
 * - [patterns]：specs/link-pattern-vectors.json，path_patterns 写法与真实规则表；
 * - [navigation]：specs/external-navigation.vectors.json，原样拷自 rebate-platform 的同名文件。
 */
internal object LinkPatternVectors {
    const val PATTERNS_FILE = "specs/link-pattern-vectors.json"
    const val NAVIGATION_FILE = "specs/external-navigation.vectors.json"
    const val REAL_TABLE = "real_table"

    val patterns: JsonObject by lazy { read(PATTERNS_FILE) }
    val navigation: JsonObject by lazy { read(NAVIGATION_FILE) }

    private val root: File by lazy {
        val start = File(checkNotNull(System.getProperty("user.dir")) { "缺少 user.dir" }).canonicalFile
        generateSequence(start) { it.parentFile }.first { File(it, "contract.lock").isFile }
    }

    private fun read(path: String): JsonObject = Json.parseToJsonElement(File(root, path).readText(Charsets.UTF_8)).jsonObject

    /** 文件 sha256 的前 16 位：三个仓库逐字节相同，改了要三处一起改。 */
    fun sha16(path: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(File(root, path).readBytes())
        return digest.joinToString("") { "%02x".format(it) }.take(16)
    }

    /** url_cases 的 table 键对应的规则表。 */
    fun table(name: String): JsonObject =
        if (name == REAL_TABLE) patterns.child(REAL_TABLE) else patterns.child("supplement_tables").child(name).child("table")
}

internal fun JsonObject.child(key: String): JsonObject = getValue(key).jsonObject

internal fun JsonObject.rows(key: String): List<JsonObject> = getValue(key).jsonArray.map { it.jsonObject }

internal fun JsonObject.texts(key: String): List<String> = getValue(key).jsonArray.map { it.jsonPrimitive.content }

internal fun JsonObject.text(key: String): String = getValue(key).jsonPrimitive.content

/** 布尔值；JSON null 为 null。 */
internal fun JsonObject.flag(key: String): Boolean? = getValue(key).jsonPrimitive.booleanOrNull
