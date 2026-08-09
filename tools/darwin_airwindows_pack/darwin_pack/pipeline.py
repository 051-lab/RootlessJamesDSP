"""Staged analysis pipeline mirroring the app's runtime path (Phase C1).

For every candidate the pipeline produces the exact eight stages:

  1. original float64 design coefficients       (designs.render_*)
  2. quantized signed little-endian int32       (core.quantize)
  3. app-equivalent int32 decode                (core.simulate_app_decode)
  4. app-equivalent DC normalization            (core.simulate_app_decode)
  5. post-Darwin 256->133 transform             (runtime.prepare_impulse)
  6. fractional-delay alignment                 (addedDelaySamples,
                                                 dcGroupDelaySamples)
  7. headroom scaling                           (runtime.headroom_scale)
  8. final coefficients sent to the convolver   (apply_gain(prepared, gain))

Gains are reported pre-headroom (the filter *shape*). The app's autoHeadroom
(HEADROOM_DB = 1 dB, the default) multiplies the prepared impulse by
headroomScale, shifting every reported dB value by -20*log10(headroomScale)
(1.00 dB when the shape peaks at 0 dB) without changing the shape.
"""

from __future__ import annotations

import math
from dataclasses import dataclass

from . import core, runtime
from .designs import quantize_to_int32


@dataclass
class PipelineStages:
    key: str
    design: list[float]
    int32: list[int]
    decoded: list[float]
    normalized: list[float]
    prepared: list[float]
    added_delay: float
    dc_group_delay: float
    headroom_scale: float
    final_coefficients: list[float]
    harmonic_amount: float
    harmonic_headroom: float
    dc_sum: float
    dc_ratio: float
    dc_ok: bool
    peak_response_db: float


def run_pipeline(taps: list[float], harmonic_percent: float = 0.0,
                 auto_headroom: bool = True, key: str = "candidate") -> PipelineStages:
    int32_values, _ = quantize_to_int32(int32_design_from_taps(key, taps))
    # core.simulate_app_decode returns (normalized, dc_sum, magnitude, ok) where
    # normalized = (int32/2^31) / dc_sum ; recover the raw decode as stage 3.
    # The app stores samples as FloatArray (Float32): DarwinFilterPackage.read
    # computes Double coefficients then casts each to Float, so every value that
    # enters prepareImpulse is float32.
    normalized, dc_sum, magnitude, dc_ok = core.simulate_app_decode(int32_values)
    decoded = [runtime.to_float32(value * dc_sum) for value in normalized]
    prepared_obj = runtime.prepare_impulse(decoded)
    scale = runtime.headroom_scale(prepared_obj.samples)
    harmonic_amount = runtime.harmonic_amount(harmonic_percent)
    harmonic_headroom = runtime.harmonic_headroom_scale(harmonic_amount)
    raw_gain = (scale * harmonic_headroom) if auto_headroom else harmonic_headroom
    gain = runtime.to_float32(raw_gain)  # Float * Float in Kotlin stays Float32
    prepared = list(prepared_obj.samples)
    final_coefficients = [runtime.to_float32(value * gain) for value in prepared]
    peak_db = 20.0 * math.log10(max(core.response_magnitudes(prepared)))
    return PipelineStages(
        key=key,
        design=list(taps),
        int32=int32_values,
        decoded=decoded,
        normalized=normalized,
        prepared=prepared,
        added_delay=prepared_obj.added_delay_samples,
        dc_group_delay=prepared_obj.dc_group_delay_samples,
        headroom_scale=scale,
        final_coefficients=final_coefficients,
        harmonic_amount=harmonic_amount,
        harmonic_headroom=harmonic_headroom,
        dc_sum=dc_sum,
        dc_ratio=abs(dc_sum) / magnitude if magnitude > 0 else 0.0,
        dc_ok=dc_ok,
        peak_response_db=peak_db,
    )


def int32_design_from_taps(key: str, taps: list[float]):
    """Minimal Design wrapper to reuse designs.quantize_to_int32 on raw taps."""
    from .designs import Design

    return Design(key=key, title=key, file_name=f"{key}.flt", taps=list(taps), description="")


def response_db(samples: list[float], frequency_hz: float, sample_rate: float) -> float:
    """|H| in dB at a specific frequency for a discrete FIR at a given route rate."""
    omega = 2.0 * math.pi * frequency_hz / sample_rate
    real = 0.0
    imaginary = 0.0
    for tap, value in enumerate(samples):
        angle = omega * tap
        real += value * math.cos(angle)
        imaginary -= value * math.sin(angle)
    magnitude = math.hypot(real, imaginary)
    return 20.0 * math.log10(magnitude) if magnitude > 0 else float("-inf")


def max_gain_db(samples: list[float], bins: int = 4096) -> tuple[float, float]:
    """Peak |H| (dB) over [0, pi] and its normalized frequency (rad/pi)."""
    peak = -float("inf")
    peak_bin = 0
    for bin_index in range(bins + 1):
        magnitude = math.hypot(*_half_response(samples, math.pi * bin_index / bins))
        db = 20.0 * math.log10(magnitude) if magnitude > 0 else float("-inf")
        if db > peak:
            peak = db
            peak_bin = bin_index
    return peak, peak_bin / bins


def _half_response(samples, omega):
    real = 0.0
    imaginary = 0.0
    for tap, value in enumerate(samples):
        angle = omega * tap
        real += value * math.cos(angle)
        imaginary -= value * math.sin(angle)
    return real, imaginary
