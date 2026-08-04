# arm64-v8a native libs (QNN)

Place Qualcomm QNN shared libraries here when building an NPU APK:

- `libQnnHtp.so`
- `libQnnSystem.so`
- `libQnnHtpV79Skel.so` (SM8750 / HTP v79)

These come from the Qualcomm QAIRT SDK (`lib/aarch64-android/`). **Do not commit
them** — they are proprietary. The build script
`tools/qnn/build_sherpa_qnn_android.sh` copies them into this folder.
