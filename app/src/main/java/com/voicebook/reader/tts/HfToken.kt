package com.voicebook.reader.tts

import android.content.Context

/**
 * The user's Hugging Face access token, remembered after a download succeeds so the next gated
 * model (Phonon 40M, Stable Audio) can reuse it. Kept in this app's private storage only: never in
 * the project, and app backups are off (allowBackup="false"), so it stays on this phone.
 * Access to each gated model is still granted per model on its web page.
 */
object HfToken {
    private const val PREFS = "hf_token"
    private const val KEY = "token"

    fun get(context: Context): String? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getString(KEY, null)?.takeIf { it.isNotBlank() }

    fun save(context: Context, token: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putString(KEY, token.trim()).apply()
    }

    fun clear(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove(KEY).apply()
    }
}
