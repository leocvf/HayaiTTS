package dev.ahmedmohamed.hayaitts.tts

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.speech.tts.TextToSpeech
import android.util.Log
import java.util.ArrayList
import java.util.Locale

/**
 * Required by Android Settings TTS UI. Without an exported activity for
 * [TextToSpeech.Engine.ACTION_CHECK_TTS_DATA], Samsung/AOSP Settings logs
 * "Failed to check TTS data" and never finishes binding the engine for Speak.
 *
 * Returns PASS when at least one voice is installed, FAIL otherwise, and
 * always lists available locales in the framework's eng-GBR form.
 */
class CheckVoiceDataActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val voices = runCatching {
            SherpaTtsRuntime.get(applicationContext).listAvailableVoices()
        }.getOrElse {
            Log.e(TAG, "listAvailableVoices failed", it)
            emptyList()
        }

        val available = ArrayList<String>()
        for (voice in voices) {
            for (tag in voice.languages) {
                val locale = runCatching { Locale.forLanguageTag(tag) }.getOrNull() ?: continue
                val lang3 = runCatching { locale.isO3Language }.getOrDefault("").ifEmpty { "eng" }
                val country3 = runCatching { locale.isO3Country }.getOrDefault("")
                val packed = if (country3.isEmpty()) lang3 else "$lang3-$country3"
                if (packed !in available) available.add(packed)
            }
        }
        // Always advertise English when we have any voice — Settings sample
        // often asks for eng even if the voice is en-GB only.
        if (voices.isNotEmpty() && available.none { it.startsWith("eng") }) {
            available.add("eng-GBR")
        }

        val result = Intent()
        result.putStringArrayListExtra(TextToSpeech.Engine.EXTRA_AVAILABLE_VOICES, available)
        result.putStringArrayListExtra(
            TextToSpeech.Engine.EXTRA_UNAVAILABLE_VOICES,
            ArrayList(),
        )

        val code = if (voices.isNotEmpty()) {
            TextToSpeech.Engine.CHECK_VOICE_DATA_PASS
        } else {
            TextToSpeech.Engine.CHECK_VOICE_DATA_FAIL
        }
        Log.i(TAG, "CHECK_TTS_DATA voices=${voices.size} available=$available result=$code")
        setResult(code, result)
        finish()
    }

    private companion object {
        const val TAG = "HayaiTTS"
    }
}
