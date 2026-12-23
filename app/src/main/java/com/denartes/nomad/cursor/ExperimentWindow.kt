package com.denartes.nomad.cursor

internal object ExperimentWindow {
    fun deadline(nowElapsedMs: Long, seconds: Int, maximumSeconds: Int): Long =
        nowElapsedMs + seconds.coerceIn(5, maximumSeconds) * 1000L

    fun isActive(nowElapsedMs: Long, deadlineElapsedMs: Long, startedBootCount: Int, currentBootCount: Int): Boolean =
        currentBootCount >= 0 && startedBootCount == currentBootCount && deadlineElapsedMs > nowElapsedMs
}
