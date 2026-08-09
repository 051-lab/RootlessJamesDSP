"""Assembly and validation of a Darwin package."""

from __future__ import annotations

import json
from pathlib import Path

from . import core
from .designs import Design, quantize_to_int32


def assemble(designs: list[Design], out_path: Path) -> Path:
    """Quantize each design and write a deterministic zip."""
    entries = []
    for design in designs:
        int32_values, _ = quantize_to_int32(design)
        raw = core.encode_int32(int32_values)
        entries.append((design.title, design.file_name, raw))
    manifest = core.build_manifest([(design.title, design.file_name) for design in designs])
    core.write_package(out_path, entries, manifest, deterministic=True)
    return out_path


def validate(path: Path) -> dict:
    """Run the same structural checks the app performs in DarwinFilterPackage.list."""
    result = core.validate_package(path)
    decoded = []
    for title, file_name, raw in result.get("entries", []):
        int32_values = core.decode_int32(raw)
        normalized, dc_sum, magnitude, dc_ok = core.simulate_app_decode(int32_values)
        decoded.append(
            {
                "title": title,
                "file_name": file_name,
                "dc_sum": dc_sum,
                "magnitude": magnitude,
                "dc_ratio": abs(dc_sum) / magnitude if magnitude > 0 else 0.0,
                "dc_ok": dc_ok,
                "sum_after_normalize": sum(normalized),
                "crc32": core.crc32_int(raw),
            }
        )
    result["decoded"] = decoded
    result["ok"] = result["ok"] and all(entry["dc_ok"] for entry in decoded)
    return result