# Agent instructions: convert HayaiTTS / Piper models for Qualcomm NPU (SM8750)

**Audience:** coding agents running on a Linux host with an **NVIDIA RTX 3090** (or similar CUDA GPU) and access to the Qualcomm AI Runtime (QAIRT / QNN) SDK.

**Goal:** produce SoC-specific QNN artifacts for voices used by the `leocvf/HayaiTTS` fork so Android synthesis can use `provider=qnn` on **Snapdragon 8 Elite (SM8750, HTP v79)** — e.g. Galaxy S25 (`SM-S936B`).

**Repo:** https://github.com/leocvf/HayaiTTS  
**Branch:** `feature/qnn-npu`  
**Target device SoC:** `SM8750` · **HTP arch:** `79`

Do **not** commit Qualcomm proprietary `.so` files or the QAIRT SDK into git.

---

## Success criteria (definition of done)

For at least one Piper voice (start with `vits-piper-en_US-amy-low`):

1. Output directory layout:

```text
<voiceDir>/
  model.onnx                 # unchanged CPU model (keep)
  tokens.txt
  espeak-ng-data/            # unchanged
  qnn/
    manifest.json            # schema below
    model.int8.onnx          # fixed-shape INT8 ONNX for ORT QNN EP
    model.bin                # QNN context binary for SM8750 / HTP79 (if tools succeed)
    calibration_report.json  # optional metrics
```

2. `manifest.json` validates against `tools/qnn/qnn_voice_manifest.schema.json`.
3. On-device smoke (S25): install voice, Settings → Inference accelerator → **Qualcomm NPU (QNN)** or **Auto**, speak a short sentence, logcat shows `provider=qnn` without fallback, audio is intelligible.
4. Publish artifacts as a GitHub Release asset on `leocvf/HayaiTTS` named like:
   `qnn-SM8750-vits-piper-en_US-amy-low.tar.bz2`

---

## Hard constraints

| Constraint | Detail |
|---|---|
| SoC-specific binaries | `model.bin` built for SM8750 **must not** be labeled for SM8550/SM8650. |
| SDK version lock | Record exact QAIRT / QNN SDK version in `manifest.json` (`qnnSdkVersion`). App QNN `.so` must match. |
| No dynamic shapes | Hexagon HTP needs **fixed** tensor shapes. Piper/VITS graphs usually have dynamic `[batch, phoneme_len]`. You must pad/reshape to a fixed `max_phoneme_ids` (start with **256**, then tune 128/512). |
| License | Do not vendor `libQnn*.so` in the public repo. Document paths only. |
| GPU role | The 3090 is for **ONNX export / quantization / calibration speed**. Context-binary generation still uses Qualcomm tools (often x86_64 Linux host tools; some steps are CPU). CUDA helps PyTorch/onnxruntime quantization loops, not HTP itself. |

---

## Environment setup (3090 machine)

```bash
# CUDA + Python
nvidia-smi   # expect 3090 visible
python3 -m venv ~/venvs/hayai-qnn && source ~/venvs/hayai-qnn/bin/activate
pip install -U pip
pip install onnx onnxruntime-gpu onnxruntime-extensions numpy scipy soundfile tqdm

# Clone fork
git clone https://github.com/leocvf/HayaiTTS.git
cd HayaiTTS && git checkout feature/qnn-npu

# Qualcomm AI Runtime (QAIRT) SDK — obtain from Qualcomm; set:
export QNN_SDK_ROOT=/path/to/qairt/<version>
export LD_LIBRARY_PATH="$QNN_SDK_ROOT/lib/x86_64-linux-clang:$LD_LIBRARY_PATH"
# Confirm tools exist:
ls "$QNN_SDK_ROOT/bin/x86_64-linux-clang/qnn-onnx-converter"
ls "$QNN_SDK_ROOT/bin/x86_64-linux-clang/qnn-context-binary-generator"
```

Also install Android NDK r26+ if you will rebuild the sherpa QNN AAR on this machine (`tools/qnn/build_sherpa_qnn_android.sh`).

---

## Pipeline (run in order)

### 0) Fetch a stock Piper / VITS voice bundle

Prefer upstream sherpa-onnx TTS bundles (already have `tokens.txt` + `espeak-ng-data`):

```bash
mkdir -p /data/tts-voices && cd /data/tts-voices
# Example — use the same tarball HayaiTTS catalog installs:
# https://github.com/k2-fsa/sherpa-onnx/releases/tag/tts-models
```

Unpack so you have `model.onnx` at the voice root.

### 1) Inspect graph & find dynamic dims

```bash
python tools/qnn/convert_tts_to_qnn.py inspect \
  --model /data/tts-voices/vits-piper-en_US-amy-low/model.onnx
```

Record input names/shapes. Typical VITS/Piper: `input` / `input_lengths` / `scales` / `sid`.

### 2) Export fixed-shape ONNX

```bash
python tools/qnn/convert_tts_to_qnn.py fix-shapes \
  --model /data/tts-voices/vits-piper-en_US-amy-low/model.onnx \
  --out /data/tts-voices/vits-piper-en_US-amy-low/qnn/model.fp32.fixed.onnx \
  --max-phoneme-ids 256
```

If the helper cannot rewrite a particular op pattern, use `onnxruntime` + custom graph surgery or re-export from Piper/PyTorch with static axes. **Do not skip this** — QNN conversion fails on free dynamic dims.

### 3) Calibrate + quantize to INT8 (use the 3090)

Collect calibration phoneme-id tensors from real text via espeak/piper phonemizer (script does a minimal set; expand for quality):

```bash
python tools/qnn/convert_tts_to_qnn.py quantize \
  --model /data/tts-voices/vits-piper-en_US-amy-low/qnn/model.fp32.fixed.onnx \
  --out /data/tts-voices/vits-piper-en_US-amy-low/qnn/model.int8.onnx \
  --max-phoneme-ids 256 \
  --providers CUDAExecutionProvider CPUExecutionProvider
```

Validate CPU ORT can still run the INT8 graph (numeric smoke).

### 4) Convert to QNN context binary for SM8750 (HTP 79)

```bash
python tools/qnn/convert_tts_to_qnn.py qnn-context \
  --model /data/tts-voices/vits-piper-en_US-amy-low/qnn/model.int8.onnx \
  --out-dir /data/tts-voices/vits-piper-en_US-amy-low/qnn \
  --soc SM8750 \
  --htp-arch 79 \
  --qnn-sdk-root "$QNN_SDK_ROOT"
```

This wraps `qnn-onnx-converter` + `qnn-context-binary-generator` with an HTP config targeting arch **79**. If converter rejects ops:

1. Log the unsupported op list into `qnn/calibration_report.json`.
2. Try operator fallbacks / CPU partitions only as last resort (hurts NPU win).
3. Prefer simplifying the graph (remove unused outputs, fuse scales).

### 5) Write manifest

```bash
python tools/qnn/convert_tts_to_qnn.py write-manifest \
  --voice-dir /data/tts-voices/vits-piper-en_US-amy-low \
  --soc SM8750 \
  --htp-arch 79 \
  --max-phoneme-ids 256 \
  --qnn-sdk-version "$(basename "$QNN_SDK_ROOT")"
```

### 6) Package for the phone / Release

```bash
tar -C /data/tts-voices -cjf qnn-SM8750-vits-piper-en_US-amy-low.tar.bz2 \
  vits-piper-en_US-amy-low/qnn
gh release upload <tag> qnn-SM8750-vits-piper-en_US-amy-low.tar.bz2 \
  --repo leocvf/HayaiTTS
```

On device, merge `qnn/` into the installed voice directory (or reinstall a full voice tarball that includes `qnn/`).

---

## Build the QNN-enabled sherpa AAR (same machine or Linux builder)

Stock `app/libs/sherpa-onnx-1.13.2.aar` is **CPU ORT** — it will not run HTP even if `provider=qnn`.

```bash
export ANDROID_NDK_HOME=/path/to/ndk
export QNN_SDK_ROOT=/path/to/qairt/<version>
./tools/qnn/build_sherpa_qnn_android.sh
# → writes app/libs/sherpa-onnx-qnn.aar
# Copy matching libQnnHtp.so / libQnnSystem.so / libQnnHtpV79Skel.so into:
#   app/src/main/jniLibs/arm64-v8a/
```

Gradle already prefers `libs/sherpa-onnx-qnn.aar` when that file exists.

---

## On-device verification checklist

```bash
adb shell getprop ro.soc.model   # SM8750
adb logcat -s SherpaTtsRuntime QnnNativeLibs HayaiTtsService
# Expect: "Using provider=qnn (SM8750 · HTP v79 · QNN ready..."
```

If you see fallback to `cpu`:

1. Missing jniLibs QNN `.so` or SDK mismatch with `model.bin`.
2. Dynamic-shape INT8 onnx rejected by EP → fix shapes / reconvert.
3. Stock AAR still linked → ensure `sherpa-onnx-qnn.aar` is the one packaged.

---

## Priority order for voices

1. `vits-piper-en_US-amy-low` (bundled / smallest — prove the path)
2. One medium Piper en_US voice users actually want
3. Kokoro INT8 multi-lang (harder; multi-input; do after Piper works)

---

## Known upstream gaps (work around or patch)

- sherpa-onnx `OfflineTtsModelConfig` exposes `provider` but **no** `QnnConfig` (ASR models do). Context binaries are consumed best once TTS gains a `QnnConfig` field — until then rely on ORT QNN EP compiling/caching from `model.int8.onnx`, and still ship `model.bin` for the day the C++ path lands.
- If you patch sherpa: thread `QnnConfig(backendLib, contextBinary, systemLib)` into VITS/Kokoro session creation; open a PR upstream and vendor the AAR here.

---

## What to commit back to `leocvf/HayaiTTS`

- Improvements to `tools/qnn/*.py` / shell scripts
- Updated docs if SDK flags change
- **Not** proprietary QNN libs
- Optional: GitHub Release binaries for `qnn/` packs

---

## Quick reference — SM8750

| Field | Value |
|---|---|
| Device example | Samsung SM-S936B |
| `ro.soc.model` | SM8750 |
| HTP arch | 79 |
| Skel lib name | `libQnnHtpV79Skel.so` |
| App setting | Inference accelerator → QNN or Auto |
| App applicationId | `com.leocvf.hayaitts` |
