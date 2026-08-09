"""Core package encoder/analyzer that mirrors the RootlessJamesDSP Darwin contract.

This module re-implements, in pure Python, the exact decode/validate/normalize
steps from the app so generated filters are guaranteed to load:

  - DarwinFilterPackage.read: app/src/main/java/.../dsp/DarwinFilterPackage.kt
      * 256 taps, signed little-endian int32, 1024 bytes
      * value / 2^31 decode
      * Kahan-compensated DC sum + |sum| >= 0.01 * sum(|value|)
      * samples = coefficients / sum
  - DarwinOversampling.headroomScale: app/src/main/java/.../dsp/DarwinOversampling.kt
      * peak magnitude of H(exp(jw)) over RESPONSE_BINS=2048 bins of [0, pi]
      * returns min(1, 10^(-1/20) / peak)   (HEADROOM_DB = 1f)
  - DarwinOversampling.prepareImpulse remap (256 -> 133 taps) for reporting only.

Designs stay sample-rate independent (defined on normalized frequency), so the
pack behaves identically on the 44.1 and 48 kHz routes the app exposes.
"""

from __future__ import annotations

import json
import math
import struct
import zipfile
from dataclasses import dataclass, field
from pathlib import Path

FILTER_TAPS = 256
Q31_SCALE = 2147483648.0  # 2**31
MIN_DC_SUM_RATIO = 0.01
MAX_MANIFEST_BYTES = 64 * 1024
HIBY_FILTER_PREFIX = "/mnt/sdcard/filter/"
RESPONSE_BINS = 2048
REMAP_TAPS = 133
REMAP_BASE_DELAY = 2.0
HEADROOM_DB = 1.0
HEADROOM_LIN = 10.0 ** (-HEADROOM_DB / 20.0)
VERSION = "0.2"


@dataclass
class PreparedReport:
    """Facts the app would compute for a prepared impulse (for validation output)."""
    added_delay_samples: float
    dc_group_delay_samples: float
    headroom_scale: float
    peak_response_db: float


@dataclass
class FilterResult:
    title: str
    file_name: str
    coefficients: list[float]
    int32: list[int]
    dc_sum: float
    dc_ratio: float
    crc32: int
    prepared: PreparedReport
    max_gain_linear: float
    max_gain_db: float
    pass_dc_check: bool = True
    notes: list[str] = field(default_factory=list)


def kahan_sum(values) -> float:
    """Kahan-compensated summation, matching the app."""
    total = 0.0
    compensation = 0.0
    for value in values:
        corrected = value - compensation
        nxt = total + corrected
        compensation = (nxt - total) - corrected
        total = nxt
    return total


def response_magnitudes(coefficients, bins: int = RESPONSE_BINS) -> list[float]:
    """|H(exp(jw))| for w = pi*k/bins, k = 0..bins. Mirrors headroomScale."""
    magnitudes = []
    for bin_index in range(bins + 1):
        omega = math.pi * bin_index / bins
        real = 0.0
        imaginary = 0.0
        for tap, value in enumerate(coefficients):
            angle = omega * tap
            real += value * math.cos(angle)
            imaginary -= value * math.sin(angle)
        magnitudes.append(math.hypot(real, imaginary))
    return magnitudes


def headroom_scale(coefficients) -> float:
    peak = max(response_magnitudes(coefficients))
    if peak <= 0.0:
        raise ValueError("zero magnitude response")
    return min(1.0, HEADROOM_LIN / peak)


def dc_group_delay(coefficients) -> float:
    total = kahan_sum(coefficients)
    if abs(total) < 1e-12:
        return float("nan")
    weighted = sum(i * value for i, value in enumerate(coefficients))
    return weighted / total


def prepare_impulse_report(coefficients: list[float]) -> tuple[list[float], float, float]:
    """Simulate the 256 -> 133 tap remap (reporting only).

    Mirrors DarwinOversampling.prepareImpulse: fractional delay from the phase at
    the pi/2 endpoint, sinc interpolation into REMAP_TAPS bins, DC renormalization.
    The identity filter short-circuits to a single [1] tap.
    """
    if (abs(coefficients[0] - 1.0) <= 1e-7 and
            all(abs(value) <= 1e-7 for value in coefficients[1:])):
        return [1.0], 0.0, 0.0

    endpoint_real = 0.0
    endpoint_imaginary = 0.0
    for tap, value in enumerate(coefficients):
        angle = math.pi * tap / 2.0
        endpoint_real += value * math.cos(angle)
        endpoint_imaginary -= value * math.sin(angle)
    endpoint_magnitude = math.hypot(endpoint_real, endpoint_imaginary)

    if endpoint_magnitude < 1e-6:
        fractional_delay = 0.0
    else:
        fractional_delay = math.atan2(endpoint_imaginary, endpoint_real) / math.pi
    fractional_delay -= math.floor(fractional_delay + 0.5)
    if fractional_delay <= -0.5 + 1e-12:
        fractional_delay = 0.5
    added_delay = REMAP_BASE_DELAY + fractional_delay

    def sinc(value: float) -> float:
        return 1.0 if abs(value) < 1e-12 else math.sin(math.pi * value) / (math.pi * value)

    remapped = []
    for output_index in range(REMAP_TAPS):
        total = kahan_sum(
            value * sinc(output_index - added_delay - tap / 2.0)
            for tap, value in enumerate(coefficients)
        )
        remapped.append(total)
    dc = kahan_sum(remapped)
    prepared = [value / dc for value in remapped]
    return prepared, added_delay, dc_group_delay(prepared)


def encode_int32(coefficients) -> bytes:
    """Pack 256 tap values into signed LE int32 (``int(round(v))`` each)."""
    if len(coefficients) != FILTER_TAPS:
        raise ValueError(f"expected {FILTER_TAPS} taps, got {len(coefficients)}")
    payload = bytearray()
    for value in coefficients:
        payload += struct.pack("<i", int(round(value)))
    return bytes(payload)


def decode_int32(raw: bytes) -> list[int]:
    if len(raw) != FILTER_TAPS * 4:
        raise ValueError(f"expected {FILTER_TAPS * 4} bytes, got {len(raw)}")
    return list(struct.unpack(f"<{FILTER_TAPS}i", raw))


def simulate_app_decode(int32_values: list[int]) -> tuple[list[float], float, float, bool]:
    """Replicate DarwinFilterPackage.read: decode, Kahan DC, ratio check, normalize."""
    coefficients = [value / Q31_SCALE for value in int32_values]
    total = kahan_sum(coefficients)
    magnitude = sum(abs(value) for value in coefficients)
    ok = math.isfinite(total) and math.isfinite(magnitude) and magnitude > 0.0 and \
        abs(total) >= magnitude * MIN_DC_SUM_RATIO
    if ok and total != 0.0:
        normalized = [value / total for value in coefficients]
    else:
        normalized = [0.0] * FILTER_TAPS
    return normalized, total, magnitude, ok


def crc32_int(raw: bytes) -> int:
    return zipfile.crc32(raw) & 0xFFFFFFFF


def phase_unwrap(phases: list[float]) -> list[float]:
    unwrapped = [phases[0]]
    for current in phases[1:]:
        delta = current - unwrapped[-1]
        while delta > math.pi:
            delta -= 2.0 * math.pi
        while delta < -math.pi:
            delta += 2.0 * math.pi
        unwrapped.append(unwrapped[-1] + delta)
    return unwrapped


def analyze_filter(title: str, file_name: str, int32_values: list[int],
                   raw: bytes, prepared_override: tuple[list[float], float, float] | None = None,
                   notes: list[str] | None = None) -> FilterResult:
    """Run the full app-side simulation for a single filter."""
    normalized, dc_sum, magnitude, dc_ok = simulate_app_decode(int32_values)
    dc_ratio = abs(dc_sum) / magnitude if magnitude > 0 else 0.0

    if prepared_override is None:
        prepared, added_delay, dc_delay = prepare_impulse_report(normalized)
    else:
        prepared, added_delay, dc_delay = prepared_override

    magnitudes = response_magnitudes(prepared)
    peak = max(magnitudes)
    scale = min(1.0, HEADROOM_LIN / peak)
    peak_db = 20.0 * math.log10(peak) if peak > 0 else float("-inf")

    result = FilterResult(
        title=title,
        file_name=file_name,
        coefficients=normalized,
        int32=int32_values,
        dc_sum=dc_sum,
        dc_ratio=dc_ratio,
        crc32=crc32_int(raw),
        prepared=PreparedReport(
            added_delay_samples=added_delay,
            dc_group_delay_samples=dc_delay,
            headroom_scale=scale,
            peak_response_db=peak_db,
        ),
        max_gain_linear=peak,
        max_gain_db=peak_db,
        pass_dc_check=dc_ok,
        notes=list(notes or []),
    )
    return result


def build_manifest(entries: list[tuple[str, str]]) -> bytes:
    """manifest = {"list":[{"title","path"}]}. Paths use the HiBy prefix form."""
    payload = {
        "list": [
            {"title": title, "path": HIBY_FILTER_PREFIX + file_name}
            for title, file_name in entries
        ]
    }
    return json.dumps(payload, ensure_ascii=False, indent=2).encode("utf-8")


def write_package(path: Path, entries: list[tuple[str, str, bytes]], manifest_bytes: bytes,
                  deterministic: bool = True) -> None:
    """Write a deterministic zip (fixed timestamps, no compression dependence)."""
    with zipfile.ZipFile(path, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for file_name, data in [("filter.json", manifest_bytes)] + [
            (file_name, raw) for _, file_name, raw in entries
        ]:
            info = zipfile.ZipInfo(file_name)
            info.date_time = (2000, 1, 1, 0, 0, 0)
            info.external_attr = 0o644 << 16
            if deterministic:
                info.compress_type = zipfile.ZIP_DEFLATED
            archive.writestr(info, data)


def validate_package(path: Path) -> dict:
    """Load a generated package with the same checks as DarwinFilterPackage.list."""
    report: dict = {"ok": True, "errors": []}
    with zipfile.ZipFile(path) as archive:
        names = archive.namelist()
        if len(names) != len(set(names)):
            report["errors"].append("duplicate archive entry names")
        try:
            manifest_raw = archive.read("filter.json")
        except KeyError:
            report["errors"].append("missing filter.json")
            report["ok"] = False
            return report
        if not 1 <= len(manifest_raw) <= MAX_MANIFEST_BYTES:
            report["errors"].append("filter.json out of size bounds")
        manifest = json.loads(manifest_raw)
        entries = []
        for item in manifest["list"]:
            title = str(item["title"]).strip()
            file_path = str(item["path"])
            file_name = file_path.rsplit("/", 1)[-1]
            if not (title and len(title) <= 128 and file_name.lower().endswith(".flt")):
                report["errors"].append(f"bad title/path: {item}")
            if file_path != file_name and file_path != HIBY_FILTER_PREFIX + file_name:
                report["errors"].append(f"path not in {file_path!r}: {file_name!r}")
            if "\\" in file_path or ":" in file_path or file_name != Path(file_name).name:
                report["errors"].append(f"unsafe path: {file_path!r}")
            data = archive.read(file_name)
            if len(data) != FILTER_TAPS * 4:
                report["errors"].append(f"{file_name}: expected 1024 bytes, got {len(data)}")
            entries.append((title, file_name, data))
        if len(entries) != len({entry[1] for entry in entries}):
            report["errors"].append("duplicate filter file names")
        report["entries"] = entries
    report["ok"] = not report["errors"]
    return report
