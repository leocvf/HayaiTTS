# Qualcomm NPU (QNN) support — leocvf/HayaiTTS fork

This fork adds an **optional** Hexagon HTP path for on-device TTS via
sherpa-onnx `provider=qnn`, aimed first at **SM8750** (Snapdragon 8 Elite).

**Default is CPU.** Streaming to other apps (Piper, Kokoro, all families) does
not depend on NPU. Enable QNN only from Settings after building the QNN AAR.

## Status

| Layer | Status |
|---|---|
| Settings → Inference accelerator (default **CPU**; QNN opt-in) | Done |
| SoC probe (SM8750 → HTP v79) | Done |
| Voice `qnn/` artifact loader (`model.int8.onnx`, `manifest.json`) | Done |
| CPU fallback on QNN load failure | Done |
| QNN-enabled sherpa AAR + `libQnn*.so` | **Build locally** (`tools/qnn/build_sherpa_qnn_android.sh`) — not in git |
| Converted Piper context binaries for SM8750 | **Produce on 3090** — see [`AGENTS_3090_QNN_CONVERSION.md`](AGENTS_3090_QNN_CONVERSION.md) |

Stock upstream `sherpa-onnx-1.13.2.aar` is CPU-only ORT. Without
`app/libs/sherpa-onnx-qnn.aar` and jniLibs QNN `.so` files, the UI still works
but QNN selection falls back to CPU at runtime.

## App applicationId

`com.leocvf.hayaitts` — can be installed beside upstream HayaiTTS.

## Agent handoff

Hand the RTX 3090 machine this file first:

**[`docs/AGENTS_3090_QNN_CONVERSION.md`](AGENTS_3090_QNN_CONVERSION.md)**
