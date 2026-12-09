package com.podlets.tgproxy.data.health

import android.util.Log

/**
 * Lightweight diagnostics bridge: proxy-check stage lines go to the app's logcat
 * under the standard tag, so the existing Logs viewer (logcat --pid) shows them
 * without any dedicated persistence. INFO lines are progress/success, WARN lines
 * are failures — matching the Logs viewer INFO/ERROR filters.
 */
internal object ProxyCheckLog {
    private const val TAG = "PodletsTGProxy"
    private const val PREFIX = "[Проверка]"

    private fun emit(line: String) {
        Log.i(TAG, line)
    }

    fun progress(label: String, detail: String) = emit("$PREFIX $label — $detail")

    fun failure(label: String, detail: String) = emit("$PREFIX $label — $detail")

    /** Standard per-proxy label. */
    fun label(host: String, port: Int): String = "$host:$port"
}
