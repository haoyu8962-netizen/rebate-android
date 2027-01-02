package com.couli.core.clientcore

import com.couli.generated.DefaultTexts

/**
 * 一句带 {变量} 的文字怎么填（BR-TEXT-12）。值没给、为 null 或空串算缺失，0 不算。缺了就用这个键不带变量的包内句子 fallback；
 * 没有那一句时整条不显示（返回空串）并记 text_var_missing（键、变量名），任何时候都不把「{」显示给用户。
 */
object TextTemplate {
    private val PLACEHOLDER = Regex("\\{([a-z0-9_]+)\\}")

    /** 记 text_var_missing 的出口（App 接上）；同一个键的同一个变量一个进程只记一次。 */
    @Volatile var onMissing: (key: String, variable: String) -> Unit = { _, _ -> }

    private val reported = HashSet<Pair<String, String>>()

    fun hasVariable(text: String): Boolean = PLACEHOLDER.containsMatchIn(text)

    /** 句子里的变量名。 */
    fun variables(text: String): Set<String> = PLACEHOLDER.findAll(text).map { it.groupValues[1] }.toSet()

    /** 去掉占位之后有没有剩下花括号（写坏的占位）。 */
    fun hasStrayBrace(text: String): Boolean = PLACEHOLDER.replace(text, "").any { it == '{' || it == '}' }

    @Suppress("ReturnCount") // 填完、回落、不显示三个出口
    fun fill(
        key: String,
        template: String,
        vars: Map<String, String?>,
        fallback: String?,
    ): String {
        val missing = variables(template).filter { vars[it].isNullOrEmpty() }
        // 一次填完：值里碰巧有花括号（用户自己起的昵称）原样显示，不再当成占位
        if (missing.isEmpty()) return PLACEHOLDER.replace(template) { vars[it.groupValues[1]].orEmpty() }
        if (fallback != null) return fallback
        missing.forEach { report(key, it) }
        return ""
    }

    private fun report(
        key: String,
        variable: String,
    ) {
        if (synchronized(reported) { reported.add(key to variable) }) onMissing(key, variable)
    }
}

/**
 * 页面文案表的统一取字（BR-TEXT-12）：下发的文字 → 契约字典 → 本页草稿 [drafts] → 不带变量的那一句 [fallbacks]。各 *DraftTexts 都经它取字，
 * 不各写一遍。[contractKey] 把草稿键换成已有的正式键；[leftover] 是 [text] 取带变量的句子时要去掉的部分。
 */
class TextTable(
    private val drafts: (String) -> String?,
    private val fallbacks: (String) -> String? = { null },
    private val contractKey: (String) -> String = { it },
    private val leftover: Regex = Regex("\\{[a-z0-9_]+\\}"),
    private val trim: Boolean = false,
) {
    /** 原文（变量没填）；都没有为 null。 */
    fun raw(key: String): String? {
        val formal = contractKey(key)
        return DefaultTexts.text(formal) ?: drafts(key)?.let { DefaultTexts.resolve(formal, it) }
    }

    /** 不带变量的文字。句子本身带变量时取不带变量的那一句，没有就只留变量以外的字。缺键为空串。 */
    fun text(key: String): String {
        val raw = raw(key) ?: return fallback(key).orEmpty()
        val plain = if (TextTemplate.hasVariable(raw)) fallback(key) else raw
        return plain ?: raw.replace(leftover, "").let { if (trim) it.trim() else it }
    }

    /** 填 {变量}（[TextTemplate.fill]）。缺键为空串。 */
    fun format(
        key: String,
        vars: Map<String, String?>,
    ): String {
        val raw = raw(key) ?: return text(key)
        return TextTemplate.fill(contractKey(key), raw, vars, fallback(key))
    }

    private fun fallback(key: String): String? = DefaultTexts.fallback(contractKey(key)) ?: fallbacks(key)
}
