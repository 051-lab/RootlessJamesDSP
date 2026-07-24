#!/usr/bin/env python3
"""Deterministic Darwin FIR package and sample-rate interpretation analysis."""

from __future__ import annotations

import argparse
import csv
import hashlib
import json
import math
import re
import sys
import zipfile
from dataclasses import dataclass
from pathlib import Path, PurePosixPath

import matplotlib

matplotlib.use("Agg")
import matplotlib.pyplot as plt
import numpy as np
import scipy
from scipy import signal


FILTER_TAPS = 256
FILTER_BYTES = FILTER_TAPS * 4
Q31_SCALE = 2**31
ROUTE_RATES = (44_100, 48_000, 88_200, 96_000)
THRESHOLDS_DB = (-1.0, -3.0, -6.0, -12.0, -20.0)
HIBY_PREFIX = "/mnt/sdcard/filter/"
REMAP_LENGTH = 133
REMAP_BASE_DELAY = 2.0
SAFE_DECIMATOR_TAPS = 8193
SAFE_DECIMATOR_CUTOFF = 0.5
SAFE_DECIMATOR_KAISER_BETA = 12.0
RESPONSE_EXPORT_BINS = 4097


@dataclass(frozen=True)
class DarwinFilter:
    title: str
    file_name: str
    public: bool
    crc32: str
    raw: np.ndarray
    normalized: np.ndarray


def parse_args() -> argparse.Namespace:
    parser = argparse.ArgumentParser()
    parser.add_argument("--package", type=Path, required=True, help="Darwin ZIP path")
    parser.add_argument(
        "--output",
        type=Path,
        default=Path("build/darwin_analysis"),
        help="Derived-results directory (default: build/darwin_analysis)",
    )
    parser.add_argument("--bins", type=int, default=131_073, help="response grid points")
    parser.add_argument("--no-plots", action="store_true")
    return parser.parse_args()


def kahan_sum(values: np.ndarray) -> float:
    total = 0.0
    compensation = 0.0
    for value in values:
        corrected = float(value) - compensation
        following = total + corrected
        compensation = (following - total) - corrected
        total = following
    return total


def safe_manifest_name(path: str) -> str:
    file_name = path.rsplit("/", 1)[-1]
    valid_location = path == file_name or path == HIBY_PREFIX + file_name
    pure = PurePosixPath(file_name)
    if (
        not valid_location
        or not file_name.lower().endswith(".flt")
        or "\\" in path
        or ":" in path
        or pure.name != file_name
        or file_name in ("", ".", "..")
    ):
        raise ValueError(f"unsafe filter path: {path!r}")
    return file_name


def decode_filter(data: bytes) -> tuple[np.ndarray, np.ndarray]:
    if len(data) != FILTER_BYTES:
        raise ValueError(f"expected {FILTER_BYTES} bytes, got {len(data)}")
    raw = np.frombuffer(data, dtype="<i4").astype(np.float64) / Q31_SCALE
    dc_sum = kahan_sum(raw)
    magnitude = math.fsum(float(abs(value)) for value in raw)
    if (
        not math.isfinite(dc_sum)
        or not math.isfinite(magnitude)
        or magnitude <= 0.0
        or abs(dc_sum) < magnitude * 0.01
    ):
        raise ValueError("invalid or strongly canceling Q31 impulse")
    normalized = raw / dc_sum
    if not np.all(np.isfinite(normalized)):
        raise ValueError("non-finite normalized impulse")
    return raw, normalized


def load_package(path: Path) -> tuple[list[DarwinFilter], dict]:
    if not path.is_file():
        raise FileNotFoundError(path)
    with zipfile.ZipFile(path) as archive:
        infos = archive.infolist()
        names = [item.filename for item in infos]
        if len(names) != len(set(names)):
            raise ValueError("duplicate ZIP entry names")
        by_name = {item.filename: item for item in infos}
        manifest_info = by_name.get("filter.json")
        if manifest_info is None or manifest_info.is_dir() or not 1 <= manifest_info.file_size <= 65_536:
            raise ValueError("missing or invalid filter.json")
        manifest = json.loads(archive.read(manifest_info).decode("utf-8"))
        listed = manifest.get("list")
        if not isinstance(listed, list) or not listed:
            raise ValueError("missing filter list")

        public: list[tuple[str, str]] = []
        seen: set[str] = set()
        for item in listed:
            if not isinstance(item, dict):
                raise ValueError("invalid manifest item")
            title = str(item.get("title", "")).strip()
            file_name = safe_manifest_name(str(item.get("path", "")))
            if not title or len(title) > 128 or file_name in seen:
                raise ValueError("invalid title or duplicate manifest filter")
            seen.add(file_name)
            info = by_name.get(file_name)
            if info is None or info.is_dir() or info.file_size != FILTER_BYTES:
                raise ValueError(f"missing or invalid {file_name}")
            public.append((title, file_name))

        all_filter_names = sorted(
            name
            for name, info in by_name.items()
            if not info.is_dir() and name.lower().endswith(".flt")
        )
        title_by_name = dict((file_name, title) for title, file_name in public)
        filters: list[DarwinFilter] = []
        for file_name in [name for _, name in public] + [
            name for name in all_filter_names if name not in seen
        ]:
            data = archive.read(file_name)
            raw, normalized = decode_filter(data)
            filters.append(
                DarwinFilter(
                    title=title_by_name.get(file_name, f"Hidden: {file_name}"),
                    file_name=file_name,
                    public=file_name in seen,
                    crc32=f"{by_name[file_name].CRC:08x}",
                    raw=raw,
                    normalized=normalized,
                )
            )

    package_meta = {
        "path": str(path.resolve()),
        "sha256": hashlib.sha256(path.read_bytes()).hexdigest(),
        "public_profiles": len(public),
        "hidden_filter_files": [item.file_name for item in filters if not item.public],
        "manifest": manifest,
    }
    return filters, package_meta


def response(coefficients: np.ndarray, omega: np.ndarray) -> np.ndarray:
    if (
        len(omega) >= 2
        and len(coefficients) <= 2 * (len(omega) - 1)
        and abs(float(omega[0])) < 1e-15
        and abs(float(omega[-1]) - np.pi) < 1e-12
        and np.allclose(np.diff(omega), np.pi / (len(omega) - 1), rtol=0.0, atol=1e-14)
    ):
        return np.fft.rfft(coefficients, 2 * (len(omega) - 1))
    return signal.freqz(coefficients, worN=omega)[1]


def db(values: np.ndarray) -> np.ndarray:
    return 20.0 * np.log10(np.maximum(np.abs(values), 1e-300))


def crossing(omega: np.ndarray, magnitude_db: np.ndarray, threshold_db: float) -> float | None:
    indices = np.flatnonzero(magnitude_db <= threshold_db)
    if len(indices) == 0:
        return None
    index = int(indices[0])
    if index == 0:
        return float(omega[0])
    return float(
        np.interp(
            threshold_db,
            [magnitude_db[index], magnitude_db[index - 1]],
            [omega[index], omega[index - 1]],
        )
    )


def finite_float(value: float | np.floating | None) -> float | None:
    if value is None:
        return None
    result = float(value)
    return result if math.isfinite(result) else None


def dc_group_delay(coefficients: np.ndarray) -> float:
    coefficient_sum = float(np.sum(coefficients))
    if abs(coefficient_sum) < 1e-15:
        return float("nan")
    return float(np.dot(np.arange(len(coefficients)), coefficients) / coefficient_sum)


def measured_group_delay(transfer: np.ndarray, omega: np.ndarray) -> np.ndarray:
    return -np.gradient(np.unwrap(np.angle(transfer)), omega)


def remap_impulse(
    source: np.ndarray,
    length: int = REMAP_LENGTH,
    base_delay: float = REMAP_BASE_DELAY,
) -> tuple[np.ndarray, float]:
    """Truncated ideal time compression for H_target(exp(jw)) = H_source(exp(jw/2))."""
    if abs(source[0] - 1.0) <= 1e-7 and np.max(np.abs(source[1:])) <= 1e-7:
        return np.array([1.0]), 0.0
    endpoint = response(source, np.array([np.pi / 2.0]))[0]
    if abs(endpoint) < 1e-6:
        fractional_delay = 0.0
    else:
        fractional_delay = (np.angle(endpoint) / np.pi + 0.5) % 1.0 - 0.5
        # Either sign is equivalent at exactly half a sample. Positive leaves
        # more causal history for forward-direction impulses.
        if fractional_delay <= -0.5 + 1e-12:
            fractional_delay = 0.5
    added_delay = base_delay + fractional_delay
    output_indices = np.arange(length, dtype=np.float64)[:, None]
    source_indices = np.arange(len(source), dtype=np.float64)[None, :]
    result = np.sinc(output_indices - added_delay - source_indices / 2.0) @ source
    coefficient_sum = kahan_sum(result)
    if not math.isfinite(coefficient_sum) or abs(coefficient_sum) < 1e-12:
        raise ValueError("remapped impulse has invalid DC gain")
    result /= coefficient_sum
    return result, float(added_delay)


def collapsed_impulse(source: np.ndarray, phase: int) -> tuple[np.ndarray, float]:
    result = 2.0 * source[phase::2]
    interpolation_dc_gain = kahan_sum(result)
    if not math.isfinite(interpolation_dc_gain) or abs(interpolation_dc_gain) < 1e-12:
        return result, interpolation_dc_gain
    return result / interpolation_dc_gain, interpolation_dc_gain


def explicit_multirate(
    samples: np.ndarray,
    source: np.ndarray,
    phase: int,
) -> np.ndarray:
    upsampled = np.zeros(len(samples) * 2, dtype=np.float64)
    upsampled[::2] = samples
    filtered = np.convolve(upsampled, 2.0 * source)
    return filtered[phase::2]


def equivalence_error(source: np.ndarray, phase: int) -> float | None:
    collapsed_raw = 2.0 * source[phase::2]
    if len(collapsed_raw) == 0:
        return None
    rng = np.random.default_rng(0xDA_2)
    samples = rng.standard_normal(1024)
    explicit = explicit_multirate(samples, source, phase)
    collapsed = np.convolve(samples, collapsed_raw)
    count = min(len(explicit), len(collapsed))
    return float(np.max(np.abs(explicit[:count] - collapsed[:count])))


def safe_multirate_impulse(
    source: np.ndarray,
    decimator: np.ndarray,
    phase: int,
) -> np.ndarray:
    """Exact collapsed branch of 2x interpolation, Darwin FIR, and decimator."""
    combined_2x_impulse = np.convolve(2.0 * source, decimator)
    return combined_2x_impulse[phase::2]


def safe_equivalence_error(
    source: np.ndarray,
    decimator: np.ndarray,
    phase: int,
) -> float:
    rng = np.random.default_rng(0xDA_2)
    samples = rng.standard_normal(128)
    upsampled = np.zeros(len(samples) * 2, dtype=np.float64)
    upsampled[::2] = samples
    explicit = np.convolve(np.convolve(upsampled, 2.0 * source), decimator)[phase::2]
    collapsed = np.convolve(samples, safe_multirate_impulse(source, decimator, phase))
    count = min(len(explicit), len(collapsed))
    return float(np.max(np.abs(explicit[:count] - collapsed[:count])))


def response_errors(
    actual: np.ndarray,
    target: np.ndarray,
    omega: np.ndarray,
) -> dict[str, float | None]:
    target_db = db(target)
    valid = (omega <= 0.99 * np.pi) & (target_db >= -80.0)
    if not np.any(valid):
        return {
            "max_magnitude_error_db": None,
            "rms_magnitude_error_db": None,
            "rms_complex_error": None,
            "rms_phase_error_deg": None,
        }
    magnitude_error = db(actual[valid]) - target_db[valid]
    phase_error = np.unwrap(np.angle(actual[valid] * np.conj(target[valid])))
    return {
        "max_magnitude_error_db": finite_float(np.max(np.abs(magnitude_error))),
        "rms_magnitude_error_db": finite_float(np.sqrt(np.mean(magnitude_error**2))),
        "rms_complex_error": finite_float(np.sqrt(np.mean(np.abs(actual[valid] - target[valid]) ** 2))),
        "rms_phase_error_deg": finite_float(
            np.sqrt(np.mean(phase_error**2)) * 180.0 / np.pi
        ),
    }


def coefficient_metrics(coefficients: np.ndarray) -> dict[str, float | int | None]:
    indices = np.arange(len(coefficients))
    peak_index = int(np.argmax(np.abs(coefficients)))
    energy = float(np.dot(coefficients, coefficients))
    return {
        "tap_count": len(coefficients),
        "sum": finite_float(kahan_sum(coefficients)),
        "peak_tap": finite_float(coefficients[peak_index]),
        "peak_index": peak_index,
        "symmetry_error": finite_float(np.max(np.abs(coefficients - coefficients[::-1]))),
        "impulse_energy": finite_float(energy),
        "energy_centroid_samples": finite_float(
            np.dot(indices, coefficients**2) / energy if energy > 0.0 else None
        ),
        "dc_group_delay_samples": finite_float(dc_group_delay(coefficients)),
    }


def frequency_metrics(
    transfer: np.ndarray,
    omega: np.ndarray,
    sample_rate: int,
) -> dict[str, float | None]:
    magnitude_db = db(transfer)
    delay = measured_group_delay(transfer, omega)
    one_db_edge = crossing(omega, magnitude_db, -1.0)
    passband_limit = np.pi if one_db_edge is None else 0.8 * one_db_edge
    passband = omega <= passband_limit
    passband_values = magnitude_db[passband]
    result: dict[str, float | None] = {
        "dc_gain_db": finite_float(magnitude_db[0]),
        "nyquist_gain_db": finite_float(magnitude_db[-1]),
        "maximum_gain_db": finite_float(np.max(magnitude_db)),
        "minimum_gain_db": finite_float(np.min(magnitude_db)),
        "passband_max_gain_db": finite_float(np.max(passband_values)),
        "passband_ripple_to_80pct_1db_edge_db": finite_float(
            np.max(passband_values) - np.min(passband_values)
        ),
        "dc_group_delay_samples": finite_float(delay[0]),
        "dc_group_delay_ms": finite_float(delay[0] * 1000.0 / sample_rate),
        "passband_group_delay_median_samples": finite_float(
            np.median(delay[passband]) if np.any(passband) else None
        ),
        "passband_group_delay_median_ms": finite_float(
            np.median(delay[passband]) * 1000.0 / sample_rate
            if np.any(passband)
            else None
        ),
    }
    for threshold in THRESHOLDS_DB:
        omega_crossing = crossing(omega, magnitude_db, threshold)
        result[f"{abs(int(threshold))}db_hz"] = (
            None
            if omega_crossing is None
            else finite_float(omega_crossing * sample_rate / (2.0 * np.pi))
        )
    return result


def write_csv(path: Path, rows: list[dict]) -> None:
    path.parent.mkdir(parents=True, exist_ok=True)
    fieldnames: list[str] = []
    for row in rows:
        for key in row:
            if key not in fieldnames:
                fieldnames.append(key)
    with path.open("w", newline="", encoding="utf-8") as stream:
        writer = csv.DictWriter(stream, fieldnames=fieldnames)
        writer.writeheader()
        writer.writerows(rows)


def slug(value: str) -> str:
    return re.sub(r"[^a-z0-9]+", "-", value.lower()).strip("-")


def write_response_csv(
    path: Path,
    omega: np.ndarray,
    transfers: dict[str, np.ndarray],
) -> None:
    indices = np.linspace(0, len(omega) - 1, RESPONSE_EXPORT_BINS).round().astype(int)
    rows = []
    delay_by_name = {
        name: measured_group_delay(transfer, omega) for name, transfer in transfers.items()
    }
    unwrapped_phase_by_name = {
        name: np.unwrap(np.angle(transfer)) for name, transfer in transfers.items()
    }
    for index in indices:
        row: dict[str, float] = {
            "normalized_to_nyquist": float(omega[index] / np.pi),
        }
        for name, transfer in transfers.items():
            row[f"{name}_magnitude_db"] = float(db(transfer[index : index + 1])[0])
            row[f"{name}_phase_rad"] = float(np.angle(transfer[index]))
            row[f"{name}_unwrapped_phase_rad"] = float(
                unwrapped_phase_by_name[name][index]
            )
            row[f"{name}_group_delay_samples"] = float(delay_by_name[name][index])
        rows.append(row)
    write_csv(path, rows)


def plot_filter(
    path: Path,
    item: DarwinFilter,
    omega: np.ndarray,
    coefficients: dict[str, np.ndarray],
    transfers: dict[str, np.ndarray],
) -> None:
    normalized_frequency = omega / np.pi
    figure, axes = plt.subplots(2, 2, figsize=(13, 8), constrained_layout=True)
    for name in (
        "direct",
        "target",
        "literal_collapsed_phase0",
        "literal_collapsed_phase1",
        "safe_collapsed_phase0",
        "remapped",
    ):
        axes[0, 0].plot(normalized_frequency, np.maximum(db(transfers[name]), -100.0), label=name)
    axes[0, 0].set(title="Magnitude", xlabel="Normalized to route Nyquist", ylabel="dB", ylim=(-80, 3))
    axes[0, 0].grid(True)
    axes[0, 0].legend(fontsize=8)

    for name in ("target", "remapped"):
        axes[0, 1].plot(normalized_frequency, np.unwrap(np.angle(transfers[name])), label=name)
    axes[0, 1].set(title="Unwrapped phase", xlabel="Normalized to route Nyquist", ylabel="rad")
    axes[0, 1].grid(True)
    axes[0, 1].legend(fontsize=8)

    for name in ("target", "remapped"):
        delay = measured_group_delay(transfers[name], omega)
        mask = db(transfers[name]) >= -60.0
        axes[1, 0].plot(normalized_frequency[mask], delay[mask], label=name)
    axes[1, 0].set(title="Group delay where response >= -60 dB", xlabel="Normalized to route Nyquist", ylabel="samples")
    axes[1, 0].grid(True)
    axes[1, 0].legend(fontsize=8)

    axes[1, 1].plot(coefficients["direct"], label="direct")
    axes[1, 1].plot(coefficients["remapped"], label="remapped")
    axes[1, 1].set(title="Impulse responses", xlabel="base-rate sample", ylabel="coefficient")
    axes[1, 1].grid(True)
    axes[1, 1].legend(fontsize=8)
    figure.suptitle(f"{item.title} ({item.file_name})")
    path.parent.mkdir(parents=True, exist_ok=True)
    figure.savefig(path, dpi=140)
    plt.close(figure)


def validation_signals(sample_rate: int, frames: int = 16_384) -> dict[str, np.ndarray]:
    time = np.arange(frames) / sample_rate
    rng = np.random.default_rng(0xD4_12)
    white = rng.standard_normal(frames)
    white /= np.max(np.abs(white))
    frequencies = np.fft.rfftfreq(frames, 1.0 / sample_rate)
    pink_spectrum = np.fft.rfft(white)
    pink_spectrum[1:] /= np.sqrt(frequencies[1:])
    pink = np.fft.irfft(pink_spectrum, frames)
    pink /= np.max(np.abs(pink))
    tones = np.geomspace(30.0, sample_rate * 0.45, 24)
    multitone = np.sum(np.sin(2.0 * np.pi * tones[:, None] * time), axis=0)
    multitone /= np.max(np.abs(multitone))
    impulse = np.zeros(frames)
    impulse[0] = 1.0
    return {
        "impulse": impulse,
        "log_sweep": signal.chirp(
            time,
            f0=20.0,
            f1=sample_rate * 0.49,
            t1=time[-1],
            method="logarithmic",
        ),
        "multitone": multitone,
        "white_noise": white,
        "pink_noise": pink,
        "997_hz_sine": np.sin(2.0 * np.pi * 997.0 * time),
        "near_nyquist_sine": np.sin(2.0 * np.pi * sample_rate * 0.49 * time),
    }


def signal_validation_rows(
    item: DarwinFilter,
    source: np.ndarray,
    production: np.ndarray,
    added_delay: float,
    sample_rate: int = 48_000,
) -> list[dict]:
    rows: list[dict] = []
    signals = validation_signals(sample_rate)
    frames = len(next(iter(signals.values())))
    omega = 2.0 * np.pi * np.fft.rfftfreq(frames)
    target = response(source, omega / 2.0) * np.exp(-1j * omega * added_delay)
    actual = response(production, omega)
    for name, samples in signals.items():
        spectrum = np.fft.rfft(samples)
        reference_output = np.fft.irfft(spectrum * target, frames)
        actual_output = np.fft.irfft(spectrum * actual, frames)
        difference = actual_output - reference_output
        reference_rms = float(np.sqrt(np.mean(reference_output**2)))
        difference_rms = float(np.sqrt(np.mean(difference**2)))
        for stereo_mode, right_sign in (("correlated", 1.0), ("opposed", -1.0)):
            right_output = actual_output * right_sign
            channel_error = actual_output - right_output * right_sign
            rows.append(
                {
                    "file_name": item.file_name,
                    "signal": name,
                    "stereo_mode": stereo_mode,
                    "reference_peak": float(np.max(np.abs(reference_output))),
                    "actual_peak": float(np.max(np.abs(actual_output))),
                    "reference_rms": reference_rms,
                    "actual_rms": float(np.sqrt(np.mean(actual_output**2))),
                    "dc_offset": float(np.mean(actual_output)),
                    "dc_offset_error": float(
                        np.mean(actual_output) - np.mean(reference_output)
                    ),
                    "null_rms": difference_rms,
                    "null_db_relative": (
                        -300.0
                        if difference_rms == 0.0
                        else float(20.0 * np.log10(difference_rms / max(reference_rms, 1e-15)))
                    ),
                    "inter_channel_max_error": float(np.max(np.abs(channel_error))),
                }
            )
    return rows


def nonlinear_alias_rows() -> list[dict]:
    rows = []
    for sample_rate in ROUTE_RATES:
        frames = 65_536
        frequency = 0.22 * sample_rate
        time = np.arange(frames) / sample_rate
        samples = 0.9 * np.sin(2.0 * np.pi * frequency * time)
        direct = np.tanh(3.0 * samples)
        upsampled = signal.resample_poly(samples, 2, 1)
        safe = signal.resample_poly(np.tanh(3.0 * upsampled), 1, 2)[:frames]
        window = signal.windows.hann(frames, sym=False)
        direct_spectrum = np.abs(np.fft.rfft(direct * window))
        safe_spectrum = np.abs(np.fft.rfft(safe * window))
        frequencies = np.fft.rfftfreq(frames, 1.0 / sample_rate)
        alias_frequency = abs(3.0 * frequency - sample_rate)
        alias_bin = int(np.argmin(np.abs(frequencies - alias_frequency)))
        fundamental_bin = int(np.argmin(np.abs(frequencies - frequency)))
        direct_alias = direct_spectrum[alias_bin] / max(direct_spectrum[fundamental_bin], 1e-30)
        safe_alias = safe_spectrum[alias_bin] / max(safe_spectrum[fundamental_bin], 1e-30)
        rows.append(
            {
                "sample_rate": sample_rate,
                "fundamental_hz": frequency,
                "third_harmonic_alias_hz": alias_frequency,
                "base_rate_nonlinearity_alias_dbc": float(20.0 * np.log10(max(direct_alias, 1e-30))),
                "2x_with_antialias_alias_dbc": float(20.0 * np.log10(max(safe_alias, 1e-30))),
            }
        )
    return rows


def filter_switch_rows(production_by_name: dict[str, np.ndarray]) -> list[dict]:
    sample_rate = 48_000
    block_frames = 1_024
    fade_frames = min(block_frames, sample_rate // 50)
    time = np.arange(block_frames * 3) / sample_rate
    samples = 0.35 * np.sin(2.0 * np.pi * 997.0 * time)
    samples += 0.1 * np.sin(2.0 * np.pi * 7_531.0 * time)
    transitions = (
        ("identity_to_ultra", "9_zero_pad.flt", "12_Darwin_Ultra_final.flt"),
        ("ultra_to_identity", "12_Darwin_Ultra_final.flt", "9_zero_pad.flt"),
        ("minimum_to_linear", "Def1_MP_fast_normal.flt", "5_fast_normal.flt"),
        ("active_to_disabled", "12_Darwin_Ultra_final.flt", None),
    )
    rows: list[dict] = []
    identity = np.array([1.0])
    for transition, old_name, new_name in transitions:
        old_impulse = production_by_name[old_name]
        new_impulse = identity if new_name is None else production_by_name[new_name]
        old_stream = np.convolve(samples, old_impulse)[: len(samples)]
        old_block = old_stream[block_frames : 2 * block_frames].copy()
        new_input = samples[2 * block_frames : 3 * block_frames]
        new_block = np.convolve(new_input, new_impulse)[:block_frames]
        tail_gain = np.ones(block_frames)
        tail_gain[-fade_frames:] = np.linspace(1.0, 0.0, fade_frames)
        head_gain = np.ones(block_frames)
        head_gain[:fade_frames] = np.linspace(0.0, 1.0, fade_frames)
        switched = np.concatenate((old_block * tail_gain, new_block * head_gain))
        for stereo_mode, right_sign in (("correlated", 1.0), ("opposed", -1.0)):
            right = switched * right_sign
            rows.append(
                {
                    "transition": transition,
                    "stereo_mode": stereo_mode,
                    "sample_rate": sample_rate,
                    "block_frames": block_frames,
                    "fade_frames": fade_frames,
                    "peak_dbfs": float(20.0 * np.log10(max(np.max(np.abs(switched)), 1e-30))),
                    "maximum_step_dbfs": float(
                        20.0 * np.log10(max(np.max(np.abs(np.diff(switched))), 1e-30))
                    ),
                    "handoff_boundary_step": float(
                        abs(switched[block_frames] - switched[block_frames - 1])
                    ),
                    "handoff_boundary_peak": float(
                        max(abs(switched[block_frames - 1]), abs(switched[block_frames]))
                    ),
                    "inter_channel_max_error": float(
                        np.max(np.abs(switched - right * right_sign))
                    ),
                }
            )
    return rows


def analyze(args: argparse.Namespace) -> dict:
    if args.bins < 4097:
        raise ValueError("--bins must be at least 4097")
    filters, package_meta = load_package(args.package)
    output = args.output.resolve()
    output.mkdir(parents=True, exist_ok=True)
    omega = np.linspace(0.0, np.pi, args.bins)
    safe_decimator = signal.firwin(
        SAFE_DECIMATOR_TAPS,
        SAFE_DECIMATOR_CUTOFF,
        window=("kaiser", SAFE_DECIMATOR_KAISER_BETA),
        fs=2.0,
    )
    safe_decimator_delay_2x = (SAFE_DECIMATOR_TAPS - 1) / 2.0

    summary_rows: list[dict] = []
    error_rows: list[dict] = []
    signal_rows: list[dict] = []
    filter_results: list[dict] = []
    production_by_name: dict[str, np.ndarray] = {}

    for item in filters:
        source = item.normalized
        collapsed0, collapsed0_gain = collapsed_impulse(source, 0)
        collapsed1, collapsed1_gain = collapsed_impulse(source, 1)
        safe_collapsed0 = safe_multirate_impulse(source, safe_decimator, 0)
        safe_collapsed1 = safe_multirate_impulse(source, safe_decimator, 1)
        remapped, remap_delay = remap_impulse(source)
        production_by_name[item.file_name] = remapped

        direct_transfer = response(source, omega)
        target_transfer = response(source, omega / 2.0)
        collapsed0_transfer = response(collapsed0, omega)
        collapsed1_transfer = response(collapsed1, omega)
        safe_collapsed0_transfer = response(safe_collapsed0, omega)
        safe_collapsed1_transfer = response(safe_collapsed1, omega)
        remapped_transfer = response(remapped, omega)
        delayed_target_transfer = target_transfer * np.exp(-1j * omega * remap_delay)
        safe_phase0_delay = safe_decimator_delay_2x / 2.0
        safe_phase1_delay = (safe_decimator_delay_2x - 1.0) / 2.0
        safe_phase0_target = target_transfer * np.exp(-1j * omega * safe_phase0_delay)
        safe_phase1_target = target_transfer * np.exp(-1j * omega * safe_phase1_delay)

        coefficients = {
            "direct": source,
            "literal_collapsed_phase0": collapsed0,
            "literal_collapsed_phase1": collapsed1,
            "safe_collapsed_phase0": safe_collapsed0,
            "safe_collapsed_phase1": safe_collapsed1,
            "remapped": remapped,
        }
        transfers = {
            "direct": direct_transfer,
            "target": target_transfer,
            "literal_collapsed_phase0": collapsed0_transfer,
            "literal_collapsed_phase1": collapsed1_transfer,
            "safe_collapsed_phase0": safe_collapsed0_transfer,
            "safe_collapsed_phase1": safe_collapsed1_transfer,
            "remapped": remapped_transfer,
        }

        base_result = {
            "title": item.title,
            "file_name": item.file_name,
            "public": item.public,
            "crc32": item.crc32,
            "raw": coefficient_metrics(item.raw),
            "normalized": coefficient_metrics(source),
            "collapsed_phase0": coefficient_metrics(collapsed0),
            "collapsed_phase1": coefficient_metrics(collapsed1),
            "safe_collapsed_phase0": coefficient_metrics(safe_collapsed0),
            "safe_collapsed_phase1": coefficient_metrics(safe_collapsed1),
            "remapped": coefficient_metrics(remapped),
            "remap_added_delay_samples": remap_delay,
            "safe_decimator_delay_2x_samples": safe_decimator_delay_2x,
            "safe_phase0_added_delay_base_samples": safe_phase0_delay,
            "safe_phase1_added_delay_base_samples": safe_phase1_delay,
            "collapsed_phase0_interpolation_dc_gain": finite_float(collapsed0_gain),
            "collapsed_phase1_interpolation_dc_gain": finite_float(collapsed1_gain),
            "literal_explicit_vs_collapsed_phase0_max_abs": equivalence_error(source, 0),
            "literal_explicit_vs_collapsed_phase1_max_abs": equivalence_error(source, 1),
            "safe_explicit_vs_collapsed_phase0_max_abs": safe_equivalence_error(
                source, safe_decimator, 0
            ),
            "safe_explicit_vs_collapsed_phase1_max_abs": safe_equivalence_error(
                source, safe_decimator, 1
            ),
            "route_rates": {},
        }

        candidates = {
            "direct": direct_transfer,
            "target_2x_interpretation": target_transfer,
            "literal_collapsed_phase0": collapsed0_transfer,
            "literal_collapsed_phase1": collapsed1_transfer,
            "safe_collapsed_phase0": safe_collapsed0_transfer,
            "safe_collapsed_phase1": safe_collapsed1_transfer,
            "remapped": remapped_transfer,
        }
        for sample_rate in ROUTE_RATES:
            base_result["route_rates"][str(sample_rate)] = {
                name: frequency_metrics(transfer, omega, sample_rate)
                for name, transfer in candidates.items()
            }
            for name, transfer in candidates.items():
                row = {
                    "title": item.title,
                    "file_name": item.file_name,
                    "public": item.public,
                    "sample_rate": sample_rate,
                    "candidate": name,
                }
                row.update(frequency_metrics(transfer, omega, sample_rate))
                summary_rows.append(row)

        for candidate_name, candidate_transfer, target in (
            ("literal_collapsed_phase0", collapsed0_transfer, target_transfer),
            ("literal_collapsed_phase1", collapsed1_transfer, target_transfer),
            ("safe_collapsed_phase0", safe_collapsed0_transfer, safe_phase0_target),
            ("safe_collapsed_phase1", safe_collapsed1_transfer, safe_phase1_target),
            ("remapped", remapped_transfer, delayed_target_transfer),
        ):
            errors = response_errors(candidate_transfer, target, omega)
            error_rows.append(
                {
                    "title": item.title,
                    "file_name": item.file_name,
                    "public": item.public,
                    "candidate": candidate_name,
                    **errors,
                }
            )

        write_response_csv(
            output / "responses" / f"{slug(item.file_name)}.csv",
            omega,
            transfers,
        )
        if not args.no_plots:
            plot_filter(
                output / "plots" / f"{slug(item.file_name)}.png",
                item,
                omega,
                coefficients,
                transfers,
            )
        if item.public:
            signal_rows.extend(signal_validation_rows(item, source, remapped, remap_delay))
        filter_results.append(base_result)

    write_csv(output / "frequency_metrics.csv", summary_rows)
    write_csv(output / "candidate_errors.csv", error_rows)
    write_csv(output / "signal_validation.csv", signal_rows)
    write_csv(output / "nonlinear_alias_reference.csv", nonlinear_alias_rows())
    write_csv(output / "filter_switch_validation.csv", filter_switch_rows(production_by_name))
    result = {
        "schema_version": 1,
        "package": package_meta,
        "analysis": {
            "route_rates": ROUTE_RATES,
            "response_bins": args.bins,
            "thresholds_db": THRESHOLDS_DB,
            "q31_scale": Q31_SCALE,
            "normalization": "divide every decoded coefficient by compensated raw coefficient sum",
            "collapsed_reference": "2 * source[phase::2], then separately level-matched for response comparison",
            "safe_2x_reference": (
                "zero-stuff, gain 2, Darwin FIR, 8193-tap Kaiser anti-alias FIR, "
                "then phase-select and decimate"
            ),
            "safe_decimator_taps": SAFE_DECIMATOR_TAPS,
            "safe_decimator_cutoff_normalized_to_2x_nyquist": SAFE_DECIMATOR_CUTOFF,
            "safe_decimator_kaiser_beta": SAFE_DECIMATOR_KAISER_BETA,
            "remap_equation": "H_target(exp(jw)) = H_source(exp(jw/2))",
            "remap_length": REMAP_LENGTH,
            "remap_base_delay_samples": REMAP_BASE_DELAY,
            "remap_fractional_delay": "source phase at half-Nyquist, wrapped to (-0.5, 0.5]",
            "python": sys.version,
            "numpy": np.__version__,
            "scipy": scipy.__version__,
            "matplotlib": matplotlib.__version__,
        },
        "filters": filter_results,
    }
    with (output / "analysis.json").open("w", encoding="utf-8") as stream:
        json.dump(result, stream, indent=2, allow_nan=False)
        stream.write("\n")
    return result


def main() -> int:
    args = parse_args()
    try:
        result = analyze(args)
    except Exception as error:
        print(f"error: {error}", file=sys.stderr)
        return 1
    print(
        json.dumps(
            {
                "output": str(args.output.resolve()),
                "package_sha256": result["package"]["sha256"],
                "public_profiles": result["package"]["public_profiles"],
                "hidden_filter_files": result["package"]["hidden_filter_files"],
            },
            indent=2,
        )
    )
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
