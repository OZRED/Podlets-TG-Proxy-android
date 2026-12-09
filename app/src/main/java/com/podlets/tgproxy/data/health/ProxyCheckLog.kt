package com.podlets.tgproxy.data.health

import android.util.Log
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Lightweight diagnostics bridge: proxy-check stage lines go to the app's logcat
 * under the standard tag, so the existing Logs viewer (logcat --pid) shows them
 * without any dedicated persistence. INFO lines are progress/success, WARN lines
 * are failures — matching the Logs viewer INFO/ERROR filters.
 */
object ProxyCheckLog {
    private const val TAG = "PodletsTGProxy"
    private const val PREFIX = "[Проверка]"

    /** Live per-proxy check stage, keyed by `host:port` (label), for in-list UI status. */
    data class Stage(val label: String, val text: String, val isFailure: Boolean = false)

    private val stages = MutableStateFlow<Map<String, Stage>>(emptyMap())
    val stageFlow: StateFlow<Map<String, Stage>> = stages.asStateFlow()

    private fun emit(line: String) {
        Log.i(TAG, line)
    }

    private fun setStage(label: String, text: String, isFailure: Boolean) {
        emit("$PREFIX $label — $text")
        stages.value = stages.value + (label to Stage(label, text, isFailure))
    }

    fun progress(label: String, detail: String) = setStage(label, detail, isFailure = false)

    fun failure(label: String, detail: String) = setStage(label, detail, isFailure = true)

    /** Terminal verdict — the transient stage line is cleared. */
    fun verdict(label: String, ok: Boolean, detail: String) {
        emit("$PREFIX $label — $detail")
        stages.value = stages.value - label
    }

    /** Standard per-proxy label. */
    fun label(host: String, port: Int): String = "$host:$port"
}
