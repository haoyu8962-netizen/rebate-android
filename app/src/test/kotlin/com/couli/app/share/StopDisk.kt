package com.couli.app.share

import android.content.SharedPreferences

/**
 * 停用记录那份偏好文件的替身。[open] 一次相当于一次新的 App 进程：只看得到已经写进文件的。同步写（commit）当场进文件；异步写（apply）只改
 * 这一次进程的内存，进程没了就没了。
 */
internal class StopDisk {
    private var file: Map<String, Any?> = emptyMap()

    /** 关掉之后写不进文件，commit 返回 false；这一次进程的内存照改（系统的实现就是这样）。 */
    var writable = true

    /** 打开之后 commit 直接抛错，文件和这一次进程的内存都没改。 */
    var crashes = false

    /** 关掉之后一读就抛错。 */
    var readable = true

    /** 文件里的全部内容。 */
    fun text(): String = file.entries.joinToString("\n") { (key, value) -> "$key=$value" }

    fun open(): SharedPreferences = Opened()

    private inner class Opened : SharedPreferences {
        private val memory = file.toMutableMap()

        private fun read(): Map<String, Any?> = memory.also { check(readable) { "停用记录读不出来" } }

        override fun getAll(): MutableMap<String, *> = read().toMutableMap()

        override fun getString(
            key: String,
            defValue: String?,
        ): String? = read()[key] as String? ?: defValue

        @Suppress("UNCHECKED_CAST")
        override fun getStringSet(
            key: String,
            defValues: MutableSet<String>?,
        ): MutableSet<String>? = read()[key] as MutableSet<String>? ?: defValues

        override fun getInt(
            key: String,
            defValue: Int,
        ): Int = read()[key] as Int? ?: defValue

        override fun getLong(
            key: String,
            defValue: Long,
        ): Long = read()[key] as Long? ?: defValue

        override fun getFloat(
            key: String,
            defValue: Float,
        ): Float = read()[key] as Float? ?: defValue

        override fun getBoolean(
            key: String,
            defValue: Boolean,
        ): Boolean = read()[key] as Boolean? ?: defValue

        override fun contains(key: String): Boolean = key in read()

        override fun edit(): SharedPreferences.Editor = Changes()

        override fun registerOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        override fun unregisterOnSharedPreferenceChangeListener(listener: SharedPreferences.OnSharedPreferenceChangeListener?) = Unit

        /** 同系统的实现：先清空，再放进新的值，与调用先后无关。 */
        private inner class Changes : SharedPreferences.Editor {
            private val changed = mutableMapOf<String, Any?>()
            private var clearing = false

            private fun put(
                key: String,
                value: Any?,
            ): SharedPreferences.Editor {
                changed[key] = value
                return this
            }

            override fun putString(
                key: String,
                value: String?,
            ) = put(key, value)

            override fun putStringSet(
                key: String,
                values: MutableSet<String>?,
            ) = put(key, values?.toMutableSet())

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

            override fun clear(): SharedPreferences.Editor {
                clearing = true
                return this
            }

            override fun commit(): Boolean {
                check(!crashes) { "停用记录写不进去" }
                toMemory()
                if (writable) file = memory.toMap()
                return writable
            }

            override fun apply() = toMemory()

            private fun toMemory() {
                if (clearing) memory.clear()
                memory += changed
                memory.keys.removeAll(changed.filterValues { it == null }.keys)
            }
        }
    }
}
