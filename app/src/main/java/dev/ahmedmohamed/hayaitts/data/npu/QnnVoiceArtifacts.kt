package dev.ahmedmohamed.hayaitts.data.npu

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * Layout produced by `tools/qnn/convert_tts_to_qnn.py` inside an installed
 * voice directory:
 *
 * ```
 * <voiceDir>/
 *   model.onnx                 # original / CPU path
 *   qnn/
 *     manifest.json            # this schema
 *     model.int8.onnx          # fixed-shape INT8 graph for ORT QNN EP
 *     model.bin                # optional precompiled QNN context binary
 * ```
 */
object QnnVoiceArtifacts {

    private val json = Json {
        ignoreUnknownKeys = true
        isLenient = true
    }

    @Serializable
    data class Manifest(
        val schemaVersion: Int = 1,
        val family: String = "piper",
        val sourceModel: String = "model.onnx",
        val socTargets: List<String> = emptyList(),
        val htpArch: Int? = null,
        val qnnSdkVersion: String? = null,
        @SerialName("int8_onnx") val int8Onnx: String = "model.int8.onnx",
        @SerialName("context_binary") val contextBinary: String? = "model.bin",
        val maxPhonemeIds: Int? = null,
        val notes: String? = null,
    )

    data class Resolved(
        val qnnDir: File,
        val manifest: Manifest,
        val int8Onnx: File?,
        val contextBinary: File?,
        val matchesDeviceSoc: Boolean,
    )

    fun resolve(voiceDir: File, deviceSoc: String?, deviceHtpArch: Int?): Resolved? {
        val qnnDir = File(voiceDir, "qnn")
        if (!qnnDir.isDirectory) return null
        val manifestFile = File(qnnDir, "manifest.json")
        val manifest = if (manifestFile.isFile) {
            runCatching { json.decodeFromString<Manifest>(manifestFile.readText()) }
                .getOrElse { Manifest() }
        } else {
            Manifest()
        }
        val int8 = File(qnnDir, manifest.int8Onnx).takeIf { it.isFile }
            ?: File(qnnDir, "model.int8.onnx").takeIf { it.isFile }
        val ctx = manifest.contextBinary
            ?.let { File(qnnDir, it) }
            ?.takeIf { it.isFile }
            ?: File(qnnDir, "model.bin").takeIf { it.isFile }

        if (int8 == null && ctx == null) return null

        val socOk = when {
            deviceSoc.isNullOrBlank() -> true
            manifest.socTargets.isEmpty() -> true
            else -> manifest.socTargets.any { it.equals(deviceSoc, ignoreCase = true) }
        }
        val htpOk = when {
            deviceHtpArch == null -> true
            manifest.htpArch == null -> true
            else -> manifest.htpArch == deviceHtpArch
        }
        return Resolved(
            qnnDir = qnnDir,
            manifest = manifest,
            int8Onnx = int8,
            contextBinary = ctx,
            matchesDeviceSoc = socOk && htpOk,
        )
    }

    /** Prefer the QNN INT8 graph when present; else keep the CPU onnx path. */
    fun preferModelPath(cpuModelPath: String, artifacts: Resolved?): String {
        val qnnOnnx = artifacts?.int8Onnx?.absolutePath
        return if (artifacts?.matchesDeviceSoc == true && qnnOnnx != null) qnnOnnx else cpuModelPath
    }
}
