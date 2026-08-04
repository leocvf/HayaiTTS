package dev.ahmedmohamed.hayaitts.domain.model

/**
 * ONNX Runtime execution provider used by [dev.ahmedmohamed.hayaitts.tts.SherpaTtsRuntime].
 *
 * Maps to sherpa-onnx `OfflineTtsModelConfig.provider`:
 * - [CPU] → `"cpu"`
 * - [NNAPI] → `"nnapi"` (Android Neural Networks API; often falls back / crashes on TTS graphs)
 * - [QNN] → `"qnn"` (Qualcomm Hexagon HTP via ORT QNN EP — requires QNN-enabled AAR + libs)
 * - [AUTO] → prefer QNN when the device + native stack + voice artifacts allow it, else CPU
 *
 * Default for new installs is [CPU]. QNN/NNAPI/AUTO are opt-in in Settings.
 */
enum class InferenceProvider {
    AUTO,
    CPU,
    NNAPI,
    QNN,
    ;

    /** Value passed into sherpa-onnx when this preference resolves to a concrete EP. */
    fun sherpaProviderOrNull(): String? = when (this) {
        CPU -> "cpu"
        NNAPI -> "nnapi"
        QNN -> "qnn"
        AUTO -> null
    }

    companion object {
        fun fromStorage(raw: String?): InferenceProvider {
            if (raw.isNullOrBlank()) return CPU
            return entries.firstOrNull { it.name.equals(raw, ignoreCase = true) } ?: CPU
        }
    }
}
