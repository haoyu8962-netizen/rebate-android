package com.couli.core.home

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive

/**
 * 拿 JSON Schema 核对一份 JSON，只实现首页契约用到的关键字；契约以后用上别的关键字时直接报错，不当作通过。
 * 结果是不符合的位置与原因，空表即符合。
 */
internal class SchemaCheck(
    private val root: JsonObject,
) {
    fun errors(value: JsonElement): List<String> = check(root, value, "$")

    private fun check(
        schema: JsonElement,
        value: JsonElement,
        at: String,
    ): List<String> {
        if (schema is JsonPrimitive) return if (schema.content == "true") emptyList() else listOf("$at forbidden")
        return follow(schema.jsonObject, value, at)
    }

    private fun follow(
        rules: JsonObject,
        value: JsonElement,
        at: String,
    ): List<String> {
        val unknown = rules.keys - KEYWORDS
        check(unknown.isEmpty()) { "首页契约用了这里没实现的关键字：$unknown" }
        val type = rules["type"]
        if (type != null && !typed(type, value)) return listOf("$at type")
        return values(rules, value, at) + combined(rules, value, at) +
            when (value) {
                is JsonObject -> fields(rules, value, at)
                is JsonArray -> items(rules, value, at)
                is JsonPrimitive -> scalar(rules, value, at)
            }
    }

    private fun typed(
        type: JsonElement,
        value: JsonElement,
    ): Boolean {
        val names = if (type is JsonArray) type.map { it.jsonPrimitive.content } else listOf(type.jsonPrimitive.content)
        return names.any { name ->
            when (name) {
                "null" -> value is JsonNull
                "object" -> value is JsonObject
                "array" -> value is JsonArray
                "string" -> value is JsonPrimitive && value.isString
                "boolean" -> value is JsonPrimitive && !value.isString && value.content in setOf("true", "false")
                "number" -> number(value) != null
                "integer" -> number(value)?.let { it % 1.0 == 0.0 } == true
                else -> error("没实现的类型：$name")
            }
        }
    }

    private fun number(value: JsonElement): Double? = (value as? JsonPrimitive)?.takeIf { !it.isString && it !is JsonNull }?.doubleOrNull

    private fun values(
        rules: JsonObject,
        value: JsonElement,
        at: String,
    ): List<String> =
        listOfNotNull(
            "$at enum".takeIf { rules["enum"]?.let { value in it.jsonArray } == false },
            "$at const".takeIf { rules["const"]?.let { it == value } == false },
        )

    private fun scalar(
        rules: JsonObject,
        value: JsonPrimitive,
        at: String,
    ): List<String> {
        val n = number(value)
        val length = value.content.codePointCount(0, value.content.length)

        fun limit(key: String) = rules[key]?.jsonPrimitive?.doubleOrNull
        return listOfNotNull(
            "$at pattern".takeIf {
                value.isString && rules["pattern"]?.let { Regex(it.jsonPrimitive.content).containsMatchIn(value.content) } == false
            },
            "$at length".takeIf { value.isString && outside(length, limit("minLength"), limit("maxLength")) },
            "$at range".takeIf {
                n != null && (outside(n, limit("minimum"), limit("maximum")) || limit("exclusiveMinimum")?.let { n <= it } == true)
            },
        )
    }

    private fun outside(
        n: Number,
        min: Double?,
        max: Double?,
    ): Boolean = (min != null && n.toDouble() < min) || (max != null && n.toDouble() > max)

    private fun count(
        rules: JsonObject,
        key: String,
    ) = rules[key]?.jsonPrimitive?.doubleOrNull

    private fun items(
        rules: JsonObject,
        value: JsonArray,
        at: String,
    ): List<String> {
        val each = rules["items"]?.let { rule -> value.flatMapIndexed { index, item -> check(rule, item, "$at[$index]") } }.orEmpty()
        val matching = rules["contains"]?.let { rule -> value.count { check(rule, it, at).isEmpty() } }
        return each +
            listOfNotNull(
                "$at items".takeIf { outside(value.size, count(rules, "minItems"), count(rules, "maxItems")) },
                "$at unique".takeIf { rules["uniqueItems"]?.jsonPrimitive?.content == "true" && value.toSet().size != value.size },
                "$at contains".takeIf {
                    matching != null && outside(matching, count(rules, "minContains") ?: 1.0, count(rules, "maxContains"))
                },
            )
    }

    private fun fields(
        rules: JsonObject,
        value: JsonObject,
        at: String,
    ): List<String> {
        val known = rules["properties"]?.jsonObject.orEmpty()
        val other = rules["additionalProperties"]
        val needed =
            rules["required"]?.jsonArray.orEmpty() +
                rules["dependentRequired"]
                    ?.jsonObject
                    .orEmpty()
                    .filterKeys { it in value }
                    .values
                    .flatMap { it.jsonArray }
        return value.flatMap { (key, item) -> (known[key] ?: other)?.let { check(it, item, "$at.$key") }.orEmpty() } +
            needed.map { it.jsonPrimitive.content }.filter { it !in value }.map { "$at missing $it" } +
            listOfNotNull("$at minProperties".takeIf { outside(value.size, count(rules, "minProperties"), null) })
    }

    private fun combined(
        rules: JsonObject,
        value: JsonElement,
        at: String,
    ): List<String> {
        fun fits(schema: JsonElement) = check(schema, value, at).isEmpty()

        fun list(key: String) = rules[key]?.jsonArray
        val target = rules["\$ref"]?.jsonPrimitive?.content?.let(::resolve)
        val branch = rules["if"]?.let { rules[if (fits(it)) "then" else "else"] }
        return (list("allOf").orEmpty() + listOfNotNull(target, branch)).flatMap { check(it, value, at) } +
            listOfNotNull(
                "$at anyOf".takeIf { list("anyOf")?.none(::fits) == true },
                "$at oneOf".takeIf { list("oneOf")?.let { all -> all.count(::fits) != 1 } == true },
                "$at not".takeIf { rules["not"]?.let(::fits) == true },
            )
    }

    private fun resolve(ref: String): JsonElement =
        ref.removePrefix("#/").split('/').fold(root as JsonElement) { node, key -> node.jsonObject.getValue(key) }

    private companion object {
        /** 前一行是说明性的，不参与核对。 */
        val KEYWORDS =
            setOf("\$comment", "description", "format", "title", "\$schema", "\$id", "\$defs") +
                setOf("\$ref", "type", "enum", "const", "pattern", "minLength", "maxLength", "minimum", "maximum", "exclusiveMinimum") +
                setOf("minItems", "maxItems", "uniqueItems", "items", "contains", "minContains", "maxContains") +
                setOf("properties", "additionalProperties", "required", "dependentRequired", "minProperties") +
                setOf("allOf", "anyOf", "oneOf", "not", "if", "then", "else")
    }
}
