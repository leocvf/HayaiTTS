#!/usr/bin/env python3
"""Convert Piper/VITS ONNX TTS graphs into QNN-friendly artifacts for HayaiTTS.

Designed for agents on a CUDA host (e.g. RTX 3090). See:
  docs/AGENTS_3090_QNN_CONVERSION.md
"""

from __future__ import annotations

import argparse
import json
import os
import shutil
import subprocess
import sys
from pathlib import Path
from typing import Any

import numpy as np

try:
    import onnx
    from onnx import shape_inference
    from onnx import TensorProto
    from onnx.helper import make_tensor_value_info
except ImportError as e:  # pragma: no cover
    print("Install onnx: pip install onnx", file=sys.stderr)
    raise SystemExit(1) from e


def cmd_inspect(args: argparse.Namespace) -> None:
    model = onnx.load(args.model)
    print(f"ir_version={model.ir_version} opset={[o.version for o in model.opset_import]}")
    for inp in model.graph.input:
        t = inp.type.tensor_type
        dims = []
        for d in t.shape.dim:
            if d.HasField("dim_value"):
                dims.append(d.dim_value)
            elif d.HasField("dim_param"):
                dims.append(d.dim_param)
            else:
                dims.append("?")
        print(f"input  {inp.name}: {[d for d in dims]} elem={t.elem_type}")
    for out in model.graph.output:
        print(f"output {out.name}")


def _set_dim(dim, value: int) -> None:
    dim.ClearField("dim_param")
    dim.dim_value = value


def cmd_fix_shapes(args: argparse.Namespace) -> None:
    model = onnx.load(args.model)
    changed = False
    for inp in model.graph.input:
        shape = inp.type.tensor_type.shape
        if not shape.dim:
            continue
        # Heuristic: 2-D int64 phoneme id input → [1, max_phoneme_ids]
        if len(shape.dim) == 2 and inp.type.tensor_type.elem_type in (
            TensorProto.INT64,
            TensorProto.INT32,
        ):
            _set_dim(shape.dim[0], 1)
            _set_dim(shape.dim[1], args.max_phoneme_ids)
            changed = True
        # lengths → [1]
        if len(shape.dim) == 1 and "length" in inp.name.lower():
            _set_dim(shape.dim[0], 1)
            changed = True
    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    try:
        model = shape_inference.infer_shapes(model)
    except Exception as exc:  # noqa: BLE001
        print(f"warn: shape_inference failed: {exc}", file=sys.stderr)
    onnx.save(model, out)
    print(f"wrote {out} changed={changed} max_phoneme_ids={args.max_phoneme_ids}")
    if not changed:
        print(
            "warn: no obvious dynamic dims rewritten — verify with `inspect` "
            "and perform manual graph surgery if needed.",
            file=sys.stderr,
        )


def _calibration_batches(max_ids: int, n: int = 32) -> list[dict[str, np.ndarray]]:
    """Synthetic phoneme-id batches (pad to max_ids). Replace with real espeak ids for quality."""
    rng = np.random.default_rng(0)
    batches = []
    for _ in range(n):
        length = int(rng.integers(8, min(80, max_ids)))
        ids = rng.integers(0, 100, size=(1, max_ids), dtype=np.int64)
        ids[0, length:] = 0
        batches.append(
            {
                "input": ids,
                "input_lengths": np.array([length], dtype=np.int64),
                "scales": np.array([0.667, 1.0, 0.8], dtype=np.float32),
            }
        )
    return batches


def cmd_quantize(args: argparse.Namespace) -> None:
    try:
        from onnxruntime.quantization import (  # type: ignore
            CalibrationDataReader,
            QuantFormat,
            QuantType,
            quantize_static,
        )
    except ImportError as e:  # pragma: no cover
        print("pip install onnxruntime-gpu (or onnxruntime)", file=sys.stderr)
        raise SystemExit(1) from e

    model_path = Path(args.model)
    # Discover real input names
    m = onnx.load(model_path)
    input_names = [i.name for i in m.graph.input]
    print("graph inputs:", input_names)

    class Reader(CalibrationDataReader):
        def __init__(self) -> None:
            self._data = _calibration_batches(args.max_phoneme_ids)
            self._i = 0

        def get_next(self) -> dict[str, Any] | None:
            if self._i >= len(self._data):
                return None
            raw = self._data[self._i]
            self._i += 1
            # Map heuristic keys onto actual graph input names.
            out: dict[str, Any] = {}
            for name in input_names:
                lname = name.lower()
                if "scale" in lname:
                    out[name] = raw["scales"]
                elif "length" in lname:
                    out[name] = raw["input_lengths"]
                elif "sid" in lname or "speaker" in lname:
                    out[name] = np.array([0], dtype=np.int64)
                else:
                    out[name] = raw["input"]
            return out

    out = Path(args.out)
    out.parent.mkdir(parents=True, exist_ok=True)
    quantize_static(
        model_input=str(model_path),
        model_output=str(out),
        calibration_data_reader=Reader(),
        quant_format=QuantFormat.QDQ,
        activation_type=QuantType.QUInt8,
        weight_type=QuantType.QInt8,
    )
    print(f"wrote {out}")


def _run(cmd: list[str], env: dict[str, str] | None = None) -> None:
    print("+", " ".join(cmd))
    subprocess.run(cmd, check=True, env=env)


def cmd_qnn_context(args: argparse.Namespace) -> None:
    sdk = Path(args.qnn_sdk_root or os.environ.get("QNN_SDK_ROOT", ""))
    if not sdk.is_dir():
        raise SystemExit("Set --qnn-sdk-root or QNN_SDK_ROOT to the QAIRT SDK")

    out_dir = Path(args.out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)
    converter = sdk / "bin" / "x86_64-linux-clang" / "qnn-onnx-converter"
    ctxgen = sdk / "bin" / "x86_64-linux-clang" / "qnn-context-binary-generator"
    if not converter.is_file() or not ctxgen.is_file():
        raise SystemExit(f"QNN tools not found under {sdk}")

    model = Path(args.model)
    cpp_out = out_dir / "qnn_model"
    htp_config = out_dir / "htp_backend.json"
    htp_config.write_text(
        json.dumps(
            {
                "backend_extensions": {
                    "shared_library_path": "libQnnHtpNetRunExtensions.so",
                    "config_file_path": str(out_dir / "htp_config.json"),
                }
            },
            indent=2,
        ),
        encoding="utf-8",
    )
    (out_dir / "htp_config.json").write_text(
        json.dumps(
            {
                "graphs": [
                    {
                        "graph_names": ["model"],
                        "vtcm_mb": 8,
                        "fp16_relaxed_precision": 1,
                        "optimization": "3",
                    }
                ],
                "devices": [
                    {
                        "soc_id": args.soc,
                        "dsp_arch": f"v{args.htp_arch}",
                        "cores": [{"perf_profile": "burst", "rpc_control_latency": 100}],
                    }
                ],
            },
            indent=2,
        ),
        encoding="utf-8",
    )

    env = os.environ.copy()
    env["QNN_SDK_ROOT"] = str(sdk)
    lib = sdk / "lib" / "x86_64-linux-clang"
    env["LD_LIBRARY_PATH"] = f"{lib}:{env.get('LD_LIBRARY_PATH', '')}"

    _run(
        [
            str(converter),
            "--input_network",
            str(model),
            "--output_path",
            str(cpp_out),
            "--input_list",
            "",  # optional; converter versions differ — agent may need to adjust
        ],
        env=env,
    )

    # Context binary generator inputs vary by SDK version. Agents should adjust
    # flags per QAIRT docs if this fails — keep the HTP arch / SoC in manifest.
    binary_out = out_dir / "model.bin"
    _run(
        [
            str(ctxgen),
            "--model",
            str(cpp_out) + ".so" if (Path(str(cpp_out) + ".so")).is_file() else str(cpp_out),
            "--backend",
            str(lib / "libQnnHtp.so"),
            "--binary_file",
            str(binary_out.with_suffix("")),
            "--config_file",
            str(htp_config),
        ],
        env=env,
    )
    # Normalize name
    candidates = list(out_dir.glob("*.bin")) + list(out_dir.glob("**/model.bin"))
    if binary_out.is_file():
        print(f"wrote {binary_out}")
    elif candidates:
        shutil.copy2(candidates[0], binary_out)
        print(f"copied {candidates[0]} -> {binary_out}")
    else:
        print("warn: context binary not found — check SDK flags", file=sys.stderr)


def cmd_write_manifest(args: argparse.Namespace) -> None:
    voice = Path(args.voice_dir)
    qnn = voice / "qnn"
    qnn.mkdir(parents=True, exist_ok=True)
    manifest = {
        "schemaVersion": 1,
        "family": "piper",
        "sourceModel": "model.onnx",
        "socTargets": [args.soc],
        "htpArch": args.htp_arch,
        "qnnSdkVersion": args.qnn_sdk_version,
        "int8_onnx": "model.int8.onnx",
        "context_binary": "model.bin" if (qnn / "model.bin").is_file() else None,
        "maxPhonemeIds": args.max_phoneme_ids,
        "notes": "Generated by tools/qnn/convert_tts_to_qnn.py",
    }
    path = qnn / "manifest.json"
    path.write_text(json.dumps(manifest, indent=2) + "\n", encoding="utf-8")
    print(f"wrote {path}")


def main() -> None:
    p = argparse.ArgumentParser(description=__doc__)
    sub = p.add_subparsers(dest="cmd", required=True)

    s = sub.add_parser("inspect")
    s.add_argument("--model", required=True)
    s.set_defaults(func=cmd_inspect)

    s = sub.add_parser("fix-shapes")
    s.add_argument("--model", required=True)
    s.add_argument("--out", required=True)
    s.add_argument("--max-phoneme-ids", type=int, default=256)
    s.set_defaults(func=cmd_fix_shapes)

    s = sub.add_parser("quantize")
    s.add_argument("--model", required=True)
    s.add_argument("--out", required=True)
    s.add_argument("--max-phoneme-ids", type=int, default=256)
    s.add_argument("--providers", nargs="*", default=["CUDAExecutionProvider", "CPUExecutionProvider"])
    s.set_defaults(func=cmd_quantize)

    s = sub.add_parser("qnn-context")
    s.add_argument("--model", required=True)
    s.add_argument("--out-dir", required=True)
    s.add_argument("--soc", default="SM8750")
    s.add_argument("--htp-arch", type=int, default=79)
    s.add_argument("--qnn-sdk-root", default=None)
    s.set_defaults(func=cmd_qnn_context)

    s = sub.add_parser("write-manifest")
    s.add_argument("--voice-dir", required=True)
    s.add_argument("--soc", default="SM8750")
    s.add_argument("--htp-arch", type=int, default=79)
    s.add_argument("--max-phoneme-ids", type=int, default=256)
    s.add_argument("--qnn-sdk-version", default="unknown")
    s.set_defaults(func=cmd_write_manifest)

    args = p.parse_args()
    args.func(args)


if __name__ == "__main__":
    main()
