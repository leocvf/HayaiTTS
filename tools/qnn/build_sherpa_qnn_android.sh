#!/usr/bin/env bash
# Build a QNN-enabled sherpa-onnx Android AAR for HayaiTTS (arm64-v8a).
# Requires: Android NDK, CMake, Qualcomm QAIRT SDK (QNN_SDK_ROOT).
# Docs: https://k2-fsa.github.io/sherpa/onnx/qnn/build.html
set -euo pipefail

ROOT="$(cd "$(dirname "$0")/../.." && pwd)"
OUT_AAR="${ROOT}/app/libs/sherpa-onnx-qnn.aar"
WORKDIR="${WORKDIR:-/tmp/sherpa-onnx-qnn-build}"
SHERPA_REF="${SHERPA_REF:-master}"

: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME}"
: "${QNN_SDK_ROOT:?Set QNN_SDK_ROOT to QAIRT SDK root}"

echo "==> workdir ${WORKDIR}"
mkdir -p "${WORKDIR}"
if [[ ! -d "${WORKDIR}/sherpa-onnx/.git" ]]; then
  git clone --depth 1 --branch "${SHERPA_REF}" https://github.com/k2-fsa/sherpa-onnx.git "${WORKDIR}/sherpa-onnx"
fi
cd "${WORKDIR}/sherpa-onnx"

export SHERPA_ONNX_ENABLE_QNN=ON
export SHERPA_ONNX_ENABLE_BINARY=ON

# Prefer API 27+ so NNAPI compile-time gates are not stuck at 21.
if [[ -f build-android-arm64-v8a.sh ]]; then
  sed -i.bak 's/ANDROID_PLATFORM=android-21/ANDROID_PLATFORM=android-27/g' build-android-arm64-v8a.sh || true
  ./build-android-arm64-v8a.sh
else
  echo "Missing build-android-arm64-v8a.sh — update script for current sherpa-onnx layout" >&2
  exit 1
fi

LIB_DIR="${WORKDIR}/sherpa-onnx/build-android-arm64-v8a/install/lib"
JNI_DIR="${ROOT}/app/src/main/jniLibs/arm64-v8a"
mkdir -p "${JNI_DIR}"

echo "==> copying sherpa + onnxruntime shared libs"
cp -v "${LIB_DIR}"/lib*.so "${JNI_DIR}/" || true

echo "==> copying QNN HTP libs (arm64-android) from SDK"
QNN_ANDROID_LIB=""
for cand in \
  "${QNN_SDK_ROOT}/lib/aarch64-android" \
  "${QNN_SDK_ROOT}/lib/android/aarch64"; do
  if [[ -d "${cand}" ]]; then QNN_ANDROID_LIB="${cand}"; break; fi
done
if [[ -z "${QNN_ANDROID_LIB}" ]]; then
  echo "Could not find aarch64-android libs under QNN_SDK_ROOT" >&2
  exit 1
fi
cp -v "${QNN_ANDROID_LIB}/libQnnHtp.so" "${JNI_DIR}/"
cp -v "${QNN_ANDROID_LIB}/libQnnSystem.so" "${JNI_DIR}/"
# SM8750 / HTP v79 skel — name may vary slightly by SDK version
cp -v "${QNN_ANDROID_LIB}/libQnnHtpV79Skel.so" "${JNI_DIR}/" 2>/dev/null || \
  cp -v "${QNN_ANDROID_LIB}/"libQnnHtpV79*.so "${JNI_DIR}/" || \
  echo "warn: libQnnHtpV79Skel.so not found — copy manually for SM8750" >&2

# Prefer packaging a full AAR if the android project in sherpa can assemble one.
# Fallback: keep stock classes.jar from 1.13.2 and swap jni/.
STOCK_AAR="${ROOT}/app/libs/sherpa-onnx-1.13.2.aar"
STAGE="${WORKDIR}/aar-stage"
rm -rf "${STAGE}"
mkdir -p "${STAGE}/jni/arm64-v8a"
unzip -q "${STOCK_AAR}" -d "${STAGE}"
rm -rf "${STAGE}/jni"
mkdir -p "${STAGE}/jni/arm64-v8a"
cp -v "${JNI_DIR}"/*.so "${STAGE}/jni/arm64-v8a/"
# Drop other ABIs — QNN path is arm64-only for this fork.
(
  cd "${STAGE}"
  rm -f "${OUT_AAR}"
  zip -qr "${OUT_AAR}" .
)
echo "==> wrote ${OUT_AAR}"
echo "Build the app with Gradle; it will pick sherpa-onnx-qnn.aar automatically."
echo "Do NOT commit proprietary QNN .so files to git."
