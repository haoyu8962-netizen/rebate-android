package com.couli.core.me

import android.content.SharedPreferences

/**
 * 分得清内存和磁盘的 SharedPreferences：commit 先改内存再写盘，[failing] 时返回 false、磁盘不变（与系统实现写盘失败时一样）。
 * 用同一份 [disk] 再建一个就是进程重开。
 */
@Suppress("TooManyFunctions") // SharedPreferences 的接口
internal class DiskPrefs(
    val disk: MutableMap<String, Any> = linkedMapOf(),
    var failing: Boolean = false,
) : SharedPreferences {
    private val memory = LinkedHashMap(disk)

    override fun getAll(): MutableMap<String, *> = LinkedHashMap(memory)

    override fun getString(
        key: String,
        defValue: String?,
    ): String? = memory[key] as String? ?: defValue

    @Suppress("UNCHECKED_CAST")
    override fun getStringSet(
        key: String,
        defValues: MutableSet<String>?,
    ): MutableSet<String>? = memory[key] as MutableSet<String>? ?: defValues

    override fun getInt(
        key: String,
        defValue: Int,
    ): Int = memory[key] as Int? ?: defValue

    override fun getLong(
        key: String,
        defValue: Long,
    ): Long = memory[key] as Long? ?: defValue

    override fun getFloat(
        key: String,
        defValue: Float,
    ): Float = memory[key] as Float? ?: defValue

    override fun getBoolean(
        key: String,
        defValue: Boolean,
    ): Boolean = memory[key] as Boolean? ?: defValue

    override fun contains(key: String): Boolean = key in memory

    override fun edit(): SharedPreferences.Editor = Edit()

    override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

    private inner class Edit : SharedPreferences.Editor {
        private val changes = linkedMapOf<String, Any?>()
        private var clear = false

        private fun put(
            key: String,
            value: Any?,
        ): SharedPreferences.Editor = apply { changes[key] = value }

        override fun putString(
            key: String,
            value: String?,
        ) = put(key, value)

        override fun putStringSet(
            key: String,
            values: MutableSet<String>?,
        ) = put(key, values)

        override fun putInt(
            key: String,
            value: Int,
        ) = put(key, value)

        override fun putLong(
            key: String,
            value: Long,
        ) = put(key, value)

        override fun putFloat(
            key: String,
            value: Float,
        ) = put(key, value)

        override fun putBoolean(
            key: String,
            value: Boolean,
        ) = put(key, value)

        override fun remove(key: String) = put(key, null)

        override fun clear(): SharedPreferences.Editor = apply { clear = true }

        override fun commit(): Boolean {
            if (clear) memory.clear()
            changes.forEach { (key, value) -> if (value == null) memory.remove(key) else memory[key] = value }
            if (failing) return false
            disk.clear()
            disk.putAll(memory)
            return true
        }

        override fun apply() {
            commit()
        }
    }
}
