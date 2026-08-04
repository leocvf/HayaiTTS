package dev.ahmedmohamed.hayaitts.tts

import android.util.Log
import co.touchlab.kermit.Logger

/**
 * Logcat-only logger under a stable tag so we can filter with
 * `adb logcat -s HayaiTTS` from Termux. (Avoid also writing via Kermit — that
 * double-printed every line when a LogcatWriter was installed.)
 */
internal object TtsLog {
    const val TAG = "HayaiTTS"

    fun i(message: String) {
        Log.i(TAG, message)
    }

    fun w(message: String, throwable: Throwable? = null) {
        if (throwable != null) Log.w(TAG, message, throwable) else Log.w(TAG, message)
    }

    fun e(message: String, throwable: Throwable? = null) {
        if (throwable != null) Log.e(TAG, message, throwable) else Log.e(TAG, message)
    }

    fun d(message: String) {
        Log.d(TAG, message)
    }
}
