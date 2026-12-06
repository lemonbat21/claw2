package com.clawassistant.debug

import android.content.Context
import android.util.Log
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Small, on-device diagnostic history. Entries never include captured screen pixels. */
object DebugLogStore {
    private const val TAG = "ClawDebugLog"
    private const val PREFS_NAME = "local_debug_log"
    private const val KEY_ENTRIES = "entries"
    private const val MAX_ENTRIES = 200
    private const val MAX_ENTRY_LENGTH = 5_000
    private val lock = Any()

    // SimpleDateFormat is not thread-safe; use one per thread to avoid allocation per call.
    private val dateFormat = ThreadLocal.withInitial {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss.SSS", Locale.US)
    }

    fun info(context: Context, event: String, details: String? = null) =
        record(context, "INFO", event, details, persistImmediately = false)

    fun warning(context: Context, event: String, details: String? = null) =
        record(context, "WARN", event, details, persistImmediately = false)

    fun error(
        context: Context,
        event: String,
        details: String? = null,
        error: Throwable? = null
    ) = record(context, "ERROR", event, details, error, persistImmediately = true)

    fun fatal(context: Context, event: String, error: Throwable) =
        record(context, "FATAL", event, error = error, persistImmediately = true)

    fun read(context: Context): List<String> = synchronized(lock) {
        preferences(context).getString(KEY_ENTRIES, null)
            ?.lineSequence()
            ?.filter(String::isNotBlank)
            ?.toList()
            ?.takeLast(MAX_ENTRIES)
            .orEmpty()
    }

    fun clear(context: Context) = synchronized(lock) {
        preferences(context).edit().remove(KEY_ENTRIES).commit()
    }

    private fun record(
        context: Context,
        level: String,
        event: String,
        details: String? = null,
        error: Throwable? = null,
        persistImmediately: Boolean
    ) {
        val timestamp = dateFormat.get()!!.format(Date())
        val trace = error?.let(Log::getStackTraceString)
        val message = listOfNotNull(event, details, trace)
            .joinToString(" | ") { flatten(it) }
            .take(MAX_ENTRY_LENGTH)
        val line = "$timestamp [$level] $message"

        synchronized(lock) {
            val prefs = preferences(context)
            val entries = prefs.getString(KEY_ENTRIES, null)
                ?.lineSequence()
                ?.filter(String::isNotBlank)
                ?.toList()
                .orEmpty()
                .takeLast(MAX_ENTRIES - 1) + line
            val editor = prefs.edit().putString(KEY_ENTRIES, entries.joinToString("\n"))
            if (persistImmediately) {
                if (!editor.commit()) Log.e(TAG, "Could not persist a diagnostic event: $event")
            } else {
                editor.apply()
            }
        }
    }

    private fun preferences(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private fun flatten(value: String): String =
        value.replace('\r', ' ').replace("\n", " | ").replace('\t', ' ').trim()
}
