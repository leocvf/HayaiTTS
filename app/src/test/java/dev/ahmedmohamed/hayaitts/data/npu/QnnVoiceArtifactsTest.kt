package dev.ahmedmohamed.hayaitts.data.npu

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import java.io.File
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class QnnVoiceArtifactsTest {

    @get:Rule
    val tmp = TemporaryFolder()

    @Test
    fun resolve_readsManifestAndPrefersMatchingSoc() {
        val voice = tmp.newFolder("voice")
        val qnn = File(voice, "qnn").also { it.mkdirs() }
        File(qnn, "model.int8.onnx").writeText("fake")
        File(qnn, "model.bin").writeText("fake")
        File(qnn, "manifest.json").writeText(
            """
            {
              "schemaVersion": 1,
              "family": "piper",
              "socTargets": ["SM8750"],
              "htpArch": 79,
              "int8_onnx": "model.int8.onnx",
              "context_binary": "model.bin",
              "maxPhonemeIds": 256
            }
            """.trimIndent(),
        )

        val resolved = QnnVoiceArtifacts.resolve(voice, deviceSoc = "SM8750", deviceHtpArch = 79)
        assertNotNull(resolved)
        assertTrue(resolved!!.matchesDeviceSoc)
        assertTrue(resolved.int8Onnx!!.exists())
        assertTrue(resolved.contextBinary!!.exists())

        val path = QnnVoiceArtifacts.preferModelPath("/cpu/model.onnx", resolved)
        assertEquals(resolved.int8Onnx!!.absolutePath, path)
    }

    @Test
    fun resolve_rejectsWrongSoc() {
        val voice = tmp.newFolder("voice2")
        val qnn = File(voice, "qnn").also { it.mkdirs() }
        File(qnn, "model.int8.onnx").writeText("fake")
        File(qnn, "manifest.json").writeText(
            """{"schemaVersion":1,"socTargets":["SM8550"],"htpArch":73,"int8_onnx":"model.int8.onnx"}""",
        )
        val resolved = QnnVoiceArtifacts.resolve(voice, "SM8750", 79)
        assertNotNull(resolved)
        assertFalse(resolved!!.matchesDeviceSoc)
        val path = QnnVoiceArtifacts.preferModelPath("/cpu/model.onnx", resolved)
        assertEquals("/cpu/model.onnx", path)
    }
}
