package dev.ahmedmohamed.hayaitts.tts

import android.media.AudioFormat
import android.speech.tts.SynthesisCallback
import android.speech.tts.SynthesisRequest
import android.speech.tts.TextToSpeech
import android.speech.tts.TextToSpeechService
import android.speech.tts.Voice
import co.touchlab.kermit.Logger
import dev.ahmedmohamed.hayaitts.data.playground.VoiceTuning
import dev.ahmedmohamed.hayaitts.data.playground.VoiceTuningRepository
import dev.ahmedmohamed.hayaitts.data.voices.parseLocale
import dev.ahmedmohamed.hayaitts.domain.model.InstalledVoice
import dev.ahmedmohamed.hayaitts.domain.repo.SettingsRepository
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.koin.core.context.GlobalContext
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.Future

/**
 * System-wide TTS engine. Iterates every voice the user has installed
 * (Room), exposing each one to the TTS framework via [onGetVoices].
 *
 * Locale resolution: when the framework picks a [language/country] the
 * framework calls [onIsLanguageAvailable]; we return `LANG_AVAILABLE` if any
 * installed voice tags it (BCP-47 prefix match). The actual voice picked is
 * decided by [SynthesisRequest.voiceName].
 */
class HayaiTtsService : TextToSpeechService() {

    private val log = Logger.withTag("HayaiTtsService")

    @Volatile private var stopRequested: Boolean = false
    @Volatile private var lastSelectedVoiceId: String = ""

    override fun onCreate() {
        super.onCreate()
        TtsLog.i("HayaiTtsService.onCreate")
        // Warm the default installed voice off the binder thread so the first
        // reader paragraph does not pay OfflineTts construction (~1–2s).
        // Dedicated thread — must not share PIPELINE_EXECUTOR with prefetch.
        Thread({
            val runtime = runtimeOrNull() ?: return@Thread
            val voice = runtime.listAvailableVoices().firstOrNull() ?: return@Thread
            runtime.warm(voice.voiceId, languageHint = voice.languages.firstOrNull())
            TtsLog.i("warmed voice=${voice.voiceId}")
        }, "HayaiTtsWarm").apply { isDaemon = true }.start()
    }

    override fun onIsLanguageAvailable(lang: String?, country: String?, variant: String?): Int {
        val voices = runtimeOrNull()?.listAvailableVoices().orEmpty()
        val requested = TtsLocale.buildBcp47(lang, country, variant)
        val reqRegion = TtsLocale.normalizeRegion(country)
        val result = when {
            requested.isEmpty() -> TextToSpeech.LANG_NOT_SUPPORTED
            // Prefer country-level match — some OEM Settings UIs treat
            // LANG_AVAILABLE (0) as failure in truthy checks.
            voices.any { it.matchesLocale(requested) && reqRegion.isNotEmpty() } ->
                TextToSpeech.LANG_COUNTRY_AVAILABLE
            voices.any { it.matchesLanguage(lang) } -> TextToSpeech.LANG_AVAILABLE
            else -> TextToSpeech.LANG_NOT_SUPPORTED
        }
        TtsLog.d(
            "onIsLanguageAvailable lang=$lang country=$country -> $requested " +
                "voices=${voices.size} result=${ttsLangResultName(result)}",
        )
        return result
    }

    private fun ttsLangResultName(code: Int): String = when (code) {
        TextToSpeech.LANG_AVAILABLE -> "LANG_AVAILABLE"
        TextToSpeech.LANG_COUNTRY_AVAILABLE -> "LANG_COUNTRY_AVAILABLE"
        TextToSpeech.LANG_COUNTRY_VAR_AVAILABLE -> "LANG_COUNTRY_VAR_AVAILABLE"
        TextToSpeech.LANG_MISSING_DATA -> "LANG_MISSING_DATA"
        TextToSpeech.LANG_NOT_SUPPORTED -> "LANG_NOT_SUPPORTED"
        else -> code.toString()
    }

    override fun onLoadLanguage(lang: String?, country: String?, variant: String?): Int =
        onIsLanguageAvailable(lang, country, variant)

    override fun onGetLanguage(): Array<String> {
        // The framework expects ISO-639 alpha-3 + ISO-3166 alpha-3 + variant.
        // For the currently selected voice, derive these from its first
        // language tag. Defaults to eng/USA so the framework treats the engine
        // as English-capable when no synthesis has run yet.
        val voice = runtimeOrNull()?.listAvailableVoices()?.firstOrNull { it.voiceId == lastSelectedVoiceId }
        val tag = voice?.languages?.firstOrNull() ?: "en-US"
        val locale = parseLocale(tag)
        return arrayOf(locale.isO3Language.ifEmpty { "eng" }, runCatching { locale.isO3Country }.getOrDefault("USA"), "")
    }

    override fun onGetVoices(): List<Voice> {
        val voices = runtimeOrNull()?.listAvailableVoices().orEmpty()
        return voices.flatMap { voice ->
            if (voice.speakers.size > 1) {
                voice.speakers.map { speaker ->
                    val voiceName = "${voice.voiceId}#${speaker.id}#${speaker.name}"
                    val locale = parseLocale(voice.languages.firstOrNull() ?: "en-US")
                    Voice(
                        voiceName,
                        locale,
                        Voice.QUALITY_NORMAL,
                        Voice.LATENCY_NORMAL,
                        /* requiresNetworkConnection = */ false,
                        /* features = */ emptySet(),
                    )
                }
            } else {
                listOf(voice.toFrameworkVoice())
            }
        }
    }

    override fun onIsValidVoiceName(name: String?): Int =
        if (resolveVoiceName(name) != null) TextToSpeech.SUCCESS else TextToSpeech.ERROR

    override fun onLoadVoice(name: String?): Int {
        val voice = resolveVoiceName(name) ?: return TextToSpeech.ERROR
        lastSelectedVoiceId = name!!
        Thread({
            runtimeOrNull()?.warm(voice.voiceId, languageHint = voice.languages.firstOrNull())
        }, "HayaiTtsWarm").apply { isDaemon = true }.start()
        return TextToSpeech.SUCCESS
    }

    /**
     * Parse a framework voice name and validate it against the installed
     * catalog. Returns the resolved [InstalledVoice] (and optionally the
     * speaker id parsed from a `voiceId#speakerId#name` form) on success, or
     * null if the name is malformed or unknown.
     */
    private fun resolveVoiceName(name: String?): InstalledVoice? {
        if (name.isNullOrEmpty()) return null
        val (voiceId, speakerId) = parseVoiceName(name)
        val voice = runtimeOrNull()?.listAvailableVoices().orEmpty()
            .firstOrNull { it.voiceId == voiceId } ?: return null
        if (speakerId != null && voice.speakers.none { it.id == speakerId }) return null
        return voice
    }

    /**
     * Voice names exposed via [onGetVoices] use the form
     * `voiceId#speakerId#speakerName` for multi-speaker models and plain
     * `voiceId` otherwise. This helper recovers both parts.
     */
    private fun parseVoiceName(name: String): Pair<String, Int?> {
        if (name.isEmpty()) return "" to null
        val parts = name.split("#", limit = 3)
        val voiceId = parts[0]
        val speakerId = parts.getOrNull(1)?.toIntOrNull()
        return voiceId to speakerId
    }

    override fun onStop() {
        stopRequested = true
    }

    override fun onSynthesizeText(request: SynthesisRequest, callback: SynthesisCallback) {
        stopRequested = false
        val startedAt = android.os.SystemClock.elapsedRealtime()

        val rawText = request.charSequenceText?.toString().orEmpty()
        val text = if (rawText.length > MAX_TEXT_LENGTH) {
            rawText.substring(0, MAX_TEXT_LENGTH)
        } else rawText

        TtsLog.i(
            "onSynthesizeText chars=${text.length} lang=${request.language}/" +
                "${request.country} voice=${request.voiceName} rate=${request.speechRate}",
        )

        val runtime = try {
            SherpaTtsRuntime.get(applicationContext)
        } catch (t: Throwable) {
            TtsLog.e("Failed to initialise SherpaTtsRuntime", t)
            log.e(t) { "Failed to initialise SherpaTtsRuntime" }
            callback.error()
            return
        }

        val requestVoiceName = request.voiceName ?: lastSelectedVoiceId
        val requestLanguageHint = TtsLocale.buildBcp47(
            request.language,
            request.country,
            request.variant,
        ).ifBlank { null }
        val (selectedVoiceId, selectedSpeakerId) = parseVoiceName(requestVoiceName)
        val (fallbackVoiceId, _) = parseVoiceName(lastSelectedVoiceId)

        val candidates = runtime.listAvailableVoices()
        val voice = candidates.firstOrNull { it.voiceId == selectedVoiceId }
            ?: candidates.firstOrNull { it.voiceId == fallbackVoiceId }
            ?: candidates.firstOrNull { it.bundled }
            ?: candidates.firstOrNull()
            ?: run {
                TtsLog.e("No voices available (candidates=0)")
                log.e { "No voices available" }
                callback.error()
                return
            }

        if (text.isEmpty()) {
            if (callback.start(voice.sampleRateHz, AudioFormat.ENCODING_PCM_16BIT, 1) ==
                TextToSpeech.SUCCESS
            ) callback.done()
            return
        }

        val tuningRepo = runCatching { GlobalContext.get().get<VoiceTuningRepository>() }.getOrNull()
        val tuning = tuningRepo?.let { repo ->
            runCatching { runBlocking { repo.tuningFor(voice.voiceId).first() } }.getOrNull()
        } ?: VoiceTuning.Default

        val requestSpeed = (request.speechRate.toFloat() / 100f).coerceIn(0.5f, 2.0f)
        val speed = (requestSpeed * tuning.speed).coerceIn(0.5f, 2.0f)

        val settingsRepo = runCatching { GlobalContext.get().get<SettingsRepository>() }.getOrNull()
        val defaultSpeaker = settingsRepo?.let { repo ->
            runCatching { runBlocking { repo.defaultSpeakerByVoice.first()[voice.voiceId] } }.getOrNull()
        }

        val sid = selectedSpeakerId
            ?: request.params?.getString("speakerId")?.toIntOrNull()
            ?: defaultSpeaker
            ?: voice.speakers.firstOrNull()?.id
            ?: 0

        // Prefer catalog sample rate so callback.start is not blocked on a
        // redundant engine probe; the synth path warms the OfflineTts anyway.
        val sampleRate = voice.sampleRateHz.takeIf { it > 0 } ?: try {
            runtime.sampleRateOf(voice.voiceId, languageHint = requestLanguageHint)
        } catch (t: Throwable) {
            TtsLog.e("Could not load voice ${voice.voiceId}", t)
            log.e(t) { "Could not load voice ${voice.voiceId}" }
            callback.error()
            return
        }

        if (callback.start(sampleRate, AudioFormat.ENCODING_PCM_16BIT, /* channelCount = */ 1)
            != TextToSpeech.SUCCESS
        ) {
            TtsLog.e("callback.start rejected sampleRate=$sampleRate")
            return
        }

        val units = SpeakUnitSplitter.split(text)
        TtsLog.i("pipeline units=${units.size} chars=${text.length}")

        try {
            synthesizePipelined(
                runtime = runtime,
                units = units,
                voiceId = voice.voiceId,
                sid = sid,
                speed = speed,
                tuning = tuning,
                languageHint = requestLanguageHint,
                callback = callback,
                startedAt = startedAt,
            )
        } catch (t: Throwable) {
            TtsLog.e("sherpa-onnx synthesis failed", t)
            log.e(t) { "sherpa-onnx synthesis failed" }
            callback.error()
            return
        }

        TtsLog.i(
            "onSynthesizeText done voice=${voice.voiceId} units=${units.size} " +
                "elapsedMs=${android.os.SystemClock.elapsedRealtime() - startedAt}",
        )
        callback.done()
    }

    /**
     * Synthesize speak-unit N+1 on a background thread while unit N's PCM is
     * still being drained through [streamPcmChunk]. That hides most of the
     * inter-clause gap readers hear with cori-high (Piper returns audio only
     * after each unit finishes).
     */
    private fun synthesizePipelined(
        runtime: SherpaTtsRuntime,
        units: List<String>,
        voiceId: String,
        sid: Int,
        speed: Float,
        tuning: VoiceTuning,
        languageHint: String?,
        callback: SynthesisCallback,
        startedAt: Long,
    ) {
        fun synthUnit(unit: String): FloatArray {
            val t0 = android.os.SystemClock.elapsedRealtime()
            val samples = runtime.synthesize(
                voiceId = voiceId,
                text = unit,
                sid = sid,
                speed = speed,
                pitch = tuning.pitch,
                lengthScale = tuning.lengthScale,
                noiseScale = tuning.noiseScale,
                noiseScaleW = tuning.noiseScaleW,
                languageHint = languageHint,
            ).samples
            TtsLog.d(
                "synthUnit chars=${unit.length} samples=${samples.size} " +
                    "genMs=${android.os.SystemClock.elapsedRealtime() - t0}",
            )
            return samples
        }

        var firstAudioLogged = false
        // Prefetch unit N+1 while unit N plays. OfflineTts is not safe for
        // concurrent generate() on one instance, so keep a single worker.
        var pending: Future<FloatArray>? = null
        if (units.size > 1) {
            pending = PIPELINE_EXECUTOR.submit<FloatArray> { synthUnit(units[1]) }
        }

        var samples = synthUnit(units[0])
        for (index in units.indices) {
            if (stopRequested) {
                pending?.cancel(true)
                break
            }
            if (index > 0) {
                samples = try {
                    pending?.get()
                } catch (_: Throwable) {
                    null
                } ?: synthUnit(units[index])
                pending = if (index + 1 < units.size) {
                    val next = units[index + 1]
                    PIPELINE_EXECUTOR.submit<FloatArray> { synthUnit(next) }
                } else {
                    null
                }
            }
            if (!firstAudioLogged) {
                firstAudioLogged = true
                TtsLog.i(
                    "firstAudio voice=$voiceId ttfaMs=" +
                        "${android.os.SystemClock.elapsedRealtime() - startedAt} " +
                        "unitSamples=${samples.size} units=${units.size} " +
                        "unitChars=${units[index].length}",
                )
            }
            if (!streamPcmChunk(callback, samples)) {
                pending?.cancel(true)
                break
            }
        }
    }

    private fun runtimeOrNull(): SherpaTtsRuntime? = runCatching {
        SherpaTtsRuntime.get(applicationContext)
    }.getOrNull()

    private fun InstalledVoice.toFrameworkVoice(): Voice {
        val locale = parseLocale(languages.firstOrNull() ?: "en-US")
        return Voice(
            voiceId,
            locale,
            Voice.QUALITY_NORMAL,
            Voice.LATENCY_NORMAL,
            /* requiresNetworkConnection = */ false,
            /* features = */ emptySet(),
        )
    }

    private fun InstalledVoice.matchesLocale(bcp47: String): Boolean {
        val requested = parseLocale(bcp47)
        val reqLang = TtsLocale.normalizeLanguage(requested.language.ifEmpty { bcp47 })
        val reqRegion = TtsLocale.normalizeRegion(requested.country)
        return languages.any { tag ->
            if (tag.equals(bcp47, ignoreCase = true)) return@any true
            val installed = parseLocale(tag)
            val instLang = TtsLocale.normalizeLanguage(installed.language)
            if (!instLang.equals(reqLang, ignoreCase = true)) return@any false
            // Language-only request (eng / en) matches any regional variant.
            reqRegion.isEmpty() ||
                TtsLocale.normalizeRegion(installed.country)
                    .equals(reqRegion, ignoreCase = true)
        }
    }

    private fun InstalledVoice.matchesLanguage(lang: String?): Boolean {
        if (lang.isNullOrEmpty()) return false
        val target = TtsLocale.normalizeLanguage(lang)
        if (target.isEmpty()) return false
        return languages.any {
            parseLocale(it).language.equals(target, ignoreCase = true) ||
                TtsLocale.normalizeLanguage(parseLocale(it).language)
                    .equals(target, ignoreCase = true)
        }
    }

    /**
     * Convert sherpa-onnx's float samples (-1..1) to little-endian 16-bit PCM
     * and stream them through [SynthesisCallback.audioAvailable] in chunks no
     * larger than [SynthesisCallback.maxBufferSize].
     *
     * @return false if the framework rejected a buffer (caller should stop).
     */
    private fun streamPcmChunk(callback: SynthesisCallback, samples: FloatArray): Boolean {
        if (samples.isEmpty()) return true
        val maxBufferBytes = callback.maxBufferSize.coerceAtLeast(BYTES_PER_SAMPLE * 64)
        val chunkBytes = (maxBufferBytes and 0x7FFFFFFE)
        val samplesPerChunk = chunkBytes / BYTES_PER_SAMPLE
        val buffer = ByteArray(chunkBytes)

        var sampleCursor = 0
        while (sampleCursor < samples.size && !stopRequested) {
            val remaining = samples.size - sampleCursor
            val take = minOf(samplesPerChunk, remaining)
            var writeIdx = 0
            for (i in 0 until take) {
                val f = samples[sampleCursor + i]
                val clamped = when {
                    f >= 1.0f -> Short.MAX_VALUE.toInt()
                    f <= -1.0f -> Short.MIN_VALUE.toInt()
                    else -> (f * Short.MAX_VALUE).toInt()
                }
                buffer[writeIdx] = (clamped and 0xFF).toByte()
                buffer[writeIdx + 1] = ((clamped shr 8) and 0xFF).toByte()
                writeIdx += 2
            }
            if (callback.audioAvailable(buffer, 0, writeIdx) != TextToSpeech.SUCCESS) return false
            sampleCursor += take
        }
        return true
    }

    private companion object {
        const val BYTES_PER_SAMPLE = 2
        const val MAX_TEXT_LENGTH = 2000

        /** One background worker to prefetch the next speak unit. */
        private val PIPELINE_EXECUTOR = Executors.newSingleThreadExecutor { runnable ->
            Thread(runnable, "HayaiTtsPipeline").apply { isDaemon = true }
        }
    }
}
