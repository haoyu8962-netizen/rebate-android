package com.couli.app.me

import android.content.SharedPreferences

/** 包一层真实的 SharedPreferences：[failing] 时 commit 返回 false、不落盘（磁盘写不进）。 */
internal class FlakyPrefs(
    private val real: SharedPreferences,
) : SharedPreferences by real {
    var failing = false

    override fun edit(): SharedPreferences.Editor {
        val editor = real.edit()
        return object : SharedPreferences.Editor by editor {
            override fun putString(
                key: String,
                value: String?,
            ): SharedPreferences.Editor = apply { editor.putString(key, value) }

            override fun putLong(
                key: String,
                value: Long,
            ): SharedPreferences.Editor = apply { editor.putLong(key, value) }

            override fun putBoolean(
                key: String,
                value: Boolean,
            ): SharedPreferences.Editor = apply { editor.putBoolean(key, value) }

            override fun remove(key: String): SharedPreferences.Editor = apply { editor.remove(key) }

            override fun clear(): SharedPreferences.Editor = apply { editor.clear() }

            override fun commit(): Boolean = !failing && editor.commit()

            override fun apply() {
                commit()
            }
        }
    }
}
