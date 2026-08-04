package dev.ahmedmohamed.hayaitts.tts

import android.util.Log
import co.touchlab.kermit.Logger

/**
 * Dual logger: Kermit (in-app) + android.util.Log under a stable tag so we can
 * filter with `adb logcat -s HayaiTTS` from Termux without hunting Kermit tags.
 */
internal object TtsLog {
    const val TAG = "HayaiTTS"

    private val kermit = Logger.withTag(TAG)

    fun i(message: String) {
        Log.i(TAG, message)
        kermit.i { message }
    }

    fun w(message: String, throwable: Throwable? = null) {
        if (throwable != null) Log.w(TAG, message, throwable) else Log.w(TAG, message)
        if (throwable != null) kermit.w(throwable) { message } else kermit.w { message }
    }

    fun e(message: String, throwable: Throwable? = null) {
        if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
        if (throwable != null) kermit.e(throwable) { message } else kermit.e { message }
    }

    fun d(message: String) {
        Log.d(TAG, message)
        kermit.d { message }
    }
}
