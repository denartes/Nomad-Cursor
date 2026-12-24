package com.denartes.nomad.cursor

import android.content.Context
import android.util.Log
import java.io.PrintWriter
import java.io.StringWriter

object DiagnosticLog {
    private const val PREFS = "diagnostics"
    private const val KEY = "entries"
    private const val MAX_CHARS = 48_000
    private val tokenPattern = Regex("(?i)\\b[0-9a-f]{64}\\b")

    fun add(context: Context, message: String) {
        val line = redact("${System.currentTimeMillis()} $message")
        Log.i("NomadCursor", line)
        val prefs = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val next = (prefs.getString(KEY, "").orEmpty() + "\n" + line).takeLast(MAX_CHARS)
        prefs.edit().putString(KEY, next).apply()
    }

    fun throwable(error: Throwable): String =
        redact(StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()).take(8_000)

    fun get(context: Context): String = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        .getString(KEY, "No diagnostics yet.")?.let(::redact) ?: "No diagnostics yet."

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().clear().apply()
    }

    private fun redact(value: String): String = tokenPattern.replace(value, "[redacted-token]")
}
