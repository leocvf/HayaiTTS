package dev.ahmedmohamed.hayaitts.data.device

import android.os.Build
import java.io.File

/**
 * Detects Qualcomm Hexagon HTP suitability for sherpa-onnx `provider=qnn`.
 *
 * SoC list mirrors upstream sherpa-onnx QNN docs (SM8350+). HTP architecture
 * IDs match Qualcomm QAIRT / Ultralytics QNN export tables.
 */
object QualcommNpuProbe {

    data class Report(
        val socModel: String,
        val hardware: String,
        val board: String,
        val isQualcommSoc: Boolean,
        val htpArch: Int?,
        val qnnReady: Boolean,
        val missingNativeLibs: List<String>,
        val summary: String,
    )

    fun probe(nativeLibraryDir: File? = null): Report {
        val soc = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) Build.SOC_MODEL.orEmpty() else ""
        val hardware = Build.HARDWARE.orEmpty()
        val board = Build.BOARD.orEmpty()
        val htp = htpArchForSoc(soc)
        val isQc = htp != null ||
            hardware.contains("qcom", ignoreCase = true) ||
            SOC_TO_HTP.containsKey(soc.uppercase())

        val missing = requiredQnnLibs().filterNot { name ->
            nativeLibraryDir?.let { File(it, name).isFile } == true ||
                runCatching {
                    // Already mapped into the process (e.g. extracted from APK).
                    System.mapLibraryName(name.removePrefix("lib").removeSuffix(".so"))
                    File("/system/lib64", name).isFile || File("/vendor/lib64", name).isFile
                }.getOrDefault(false)
        }

        // Vendor system trees sometimes ship QNN; APK-bundled libs are preferred.
        val libsPresent = missing.isEmpty() ||
            (nativeLibraryDir?.list()?.any { it.startsWith("libQnn") } == true)

        val qnnReady = isQc && htp != null && libsPresent
        val summary = buildString {
            append(if (soc.isNotBlank()) soc else "unknown-soc")
            if (htp != null) append(" · HTP v$htp")
            append(
                when {
                    qnnReady -> " · QNN ready"
                    !isQc -> " · not Qualcomm HTP"
                    htp == null -> " · SoC not in HTP map"
                    else -> " · missing QNN native libs"
                },
            )
        }
        return Report(
            socModel = soc.ifBlank { "unknown" },
            hardware = hardware,
            board = board,
            isQualcommSoc = isQc,
            htpArch = htp,
            qnnReady = qnnReady,
            missingNativeLibs = missing,
            summary = summary,
        )
    }

    fun htpArchForSoc(socModel: String): Int? =
        SOC_TO_HTP[socModel.trim().uppercase()]

    fun requiredQnnLibs(): List<String> = listOf(
        "libQnnHtp.so",
        "libQnnSystem.so",
    )

    /**
     * Optional skel / prepare libs — versioned per QAIRT. Conversion agents
     * must ship the matching `libQnnHtpVNNSkel.so` for the target HTP arch.
     */
    fun optionalSkelLib(htpArch: Int): String = "libQnnHtpV${htpArch}Skel.so"

    private val SOC_TO_HTP = mapOf(
        "SM8350" to 68,
        "SM8450" to 69,
        "SM8475" to 69,
        "SM8550" to 73,
        "SM8650" to 75,
        "SM8750" to 79, // Snapdragon 8 Elite (Galaxy S25 family)
        "SM8850" to 81,
        "SM7675" to 73,
        "SM7475" to 73,
    )
}
