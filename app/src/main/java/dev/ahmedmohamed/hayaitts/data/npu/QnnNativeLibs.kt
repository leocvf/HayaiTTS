package dev.ahmedmohamed.hayaitts.data.npu

import android.content.Context
import co.touchlab.kermit.Logger
import dev.ahmedmohamed.hayaitts.data.device.QualcommNpuProbe
import java.io.File

/**
 * Locates Qualcomm QNN shared libraries for the ORT QNN execution provider.
 *
 * Libs are **not** redistributed in this repo (Qualcomm SDK license). Drop them
 * into `app/src/main/jniLibs/arm64-v8a/` when building a QNN APK, or install
 * them at runtime under `filesDir/qnn/libs/` (advanced / sideload path).
 */
object QnnNativeLibs {

    private val log = Logger.withTag("QnnNativeLibs")

    data class Paths(
        val backendLib: String,
        val systemLib: String,
        val skelLib: String?,
        val libDir: File,
    )

    fun resolve(context: Context): Paths? {
        val report = QualcommNpuProbe.probe(File(context.applicationInfo.nativeLibraryDir))
        val candidates = listOfNotNull(
            File(context.applicationInfo.nativeLibraryDir),
            File(context.filesDir, "qnn/libs"),
            File(context.getExternalFilesDir(null), "qnn/libs"),
        )
        val libDir = candidates.firstOrNull { dir ->
            File(dir, "libQnnHtp.so").isFile && File(dir, "libQnnSystem.so").isFile
        } ?: return null

        val skel = report.htpArch?.let { arch ->
            val name = QualcommNpuProbe.optionalSkelLib(arch)
            File(libDir, name).takeIf { it.isFile }?.absolutePath
        }
        log.i { "QNN libs from $libDir (skel=${skel != null})" }
        return Paths(
            backendLib = File(libDir, "libQnnHtp.so").absolutePath,
            systemLib = File(libDir, "libQnnSystem.so").absolutePath,
            skelLib = skel,
            libDir = libDir,
        )
    }

    /**
     * Best-effort preload so ORT's QNN EP can `dlopen` backends. Failures are
     * non-fatal — provider selection will fall back to CPU.
     */
    fun preload(context: Context): Boolean {
        val paths = resolve(context) ?: return false
        val names = listOf("QnnSystem", "QnnHtp")
        var ok = true
        for (name in names) {
            try {
                System.loadLibrary(name)
            } catch (t: Throwable) {
                // Absolute-path load when not packaged as libName.so in jniLibs.
                val file = File(paths.libDir, "lib$name.so")
                try {
                    System.load(file.absolutePath)
                } catch (t2: Throwable) {
                    log.w(t2) { "Failed to load $name from ${file.absolutePath}" }
                    ok = false
                }
            }
        }
        paths.skelLib?.let { skel ->
            runCatching { System.load(skel) }
                .onFailure { log.w(it) { "Optional skel load failed: $skel" } }
        }
        return ok
    }
}
