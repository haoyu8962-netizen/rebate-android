package com.couli.app

import android.app.Application
import android.os.Build
import java.io.File

/**
 * 当前进程是不是主进程（TB-APP-AUTH-AND 计划 §4.5、R10）：百川 SDK 会起 `:channel` 等子进程，Application.onCreate 在每个进程都会跑；
 * 只有主进程（进程名等于包名）才跑 [AppStartup]，子进程不做设备注册、不初始化联盟 SDK。进程名读不出（[processName] 为 null）时按主进程，
 * 保持现状。
 */
internal fun isMainProcess(
    processName: String?,
    packageName: String,
): Boolean = processName == null || processName == packageName

/** 本进程的进程名：API 28 起用 Application.getProcessName()，更早读 /proc/self/cmdline；读不出为 null（按主进程）。 */
internal fun currentProcessName(): String? =
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
        Application.getProcessName()
    } else {
        runCatching {
            File("/proc/self/cmdline")
                .readBytes()
                .takeWhile { it != 0.toByte() }
                .toByteArray()
                .toString(Charsets.UTF_8)
                .trim()
                .ifEmpty { null }
        }.getOrNull()
    }
