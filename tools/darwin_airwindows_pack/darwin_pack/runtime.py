"""Exact Python port of DarwinOversampling.kt (RootlessJamesDSP).

Every function in this module mirrors the production implementation in
``app/src/main/java/me/timschneeberger/rootlessjamesdsp/dsp/DarwinOversampling.kt``
line-for-line. Comments cite the Kotlin method/line each block corresponds to.
The port is deterministic: it uses only IEEE-754 double arithmetic, and the
Kahan compensation sequences are reproduced verbatim.

Parity method: Kotlin unit tests (app/src/test/.../DarwinOversamplingParity*)
emit committed JSON fixtures for five test vectors; Python re-computes the same
vectors with this module and compares within the documented tolerance
(see tests/test_runtime_parity.py).
"""

from __future__ import annotations

import math
from dataclasses import dataclass

# --- Constants (DarwinOversampling.kt:178-187) ------------------------------
RESPONSE_BINS = 2048            # private const RESPONSE_BINS (line 178)
MAX_HARMONIC_ADDITION = 0.2     # private const MAX_HARMONIC_ADDITION (line 179)
REMAP_TAPS = 133                # private const REMAP_TAPS (line 180)
REMAP_BASE_DELAY = 2.0          # private const REMAP_BASE_DELAY (line 181)
MIN_ENDPOINT_MAGNITUDE = 1e-6   # private const MIN_ENDPOINT_MAGNITUDE (line 182)
MIN_REMAP_DC = 1e-12            # private const MIN_REMAP_DC (line 183)
SINC_EPSILON = 1e-12            # private const SINC_EPSILON (line 184)
DELAY_EPSILON = 1e-12           # private const DELAY_EPSILON (line 185)
IDENTITY_EPSILON = 1e-7         # private const IDENTITY_EPSILON = 1e-7f (line 186)
CORRECTED_RATE_CRC_TAG = 0x44325231  # private const CORRECTED_RATE_CRC_TAG (line 187)
HEADROOM_DB = 1.0               # const val HEADROOM_DB = 1f (line 15)

PI = math.pi


@dataclass
class PreparedImpulse:
    """Mirrors data class PreparedImpulse (DarwinOversampling.kt:17-22)."""
    samples: list[float]  # FloatArray in Kotlin; Python keeps float64 for analysis
    added_delay_samples: float
    dc_group_delay_samples: float
    legacy_direct: bool


def is_identity(samples: list[float]) -> bool:
    """Private fun isIdentity (DarwinOversampling.kt:144-151).

    Kotlin: abs(samples[0] - 1f) > IDENTITY_EPSILON -> false;
            any |samples[i]| > IDENTITY_EPSILON (i>=1) -> false; else true.
    """
    if abs(samples[0] - 1.0) > IDENTITY_EPSILON:
        return False
    for index in range(1, len(samples)):
        if abs(samples[index]) > IDENTITY_EPSILON:
            return False
    return True


def sinc(value: float) -> float:
    """Private fun sinc (DarwinOversampling.kt:153-154)."""
    return 1.0 if abs(value) < SINC_EPSILON else math.sin(PI * value) / (PI * value)


def compensated_sum(samples) -> float:
    """Private fun compensatedSum (DarwinOversampling.kt:156-166).

    Kahan-compensated summation, identical loop order.
    """
    total = 0.0
    compensation = 0.0
    for value in samples:
        corrected = value - compensation
        nxt = total + corrected
        compensation = (nxt - total) - corrected
        total = nxt
    return total


def dc_group_delay(samples: list[float]) -> float:
    """Private fun dcGroupDelay (DarwinOversampling.kt:168-176).

    Returns NaN when |sum| < MIN_REMAP_DC, exactly like Kotlin.
    """
    total = 0.0
    weighted = 0.0
    for index, value in enumerate(samples):
        total += value
        weighted += index * value
    return float("nan") if abs(total) < MIN_REMAP_DC else weighted / total


def prepare_impulse(samples: list[float], legacy_direct: bool = False) -> PreparedImpulse:
    """fun prepareImpulse (DarwinOversampling.kt:28-70) — exact port.

    Stages:
      * require non-empty + all finite            (:29)
      * legacyDirect passthrough                  (:30-31)
      * identity short circuit -> one tap [1f]    (:32-33)
      * endpoint phase at w=pi/2 + fractional
        delay alignment                           (:35-48)
      * sinc remap into REMAP_TAPS bins with
        Kahan summation                           (:50-63)
      * DC normalization with |dc| >= MIN_REMAP_DC (:65-69)
    """
    if not samples:
        raise ValueError("samples must be non-empty (Kotlin: require(samples.isNotEmpty()))")
    if not all(math.isfinite(value) for value in samples):
        raise ValueError("samples must be finite (Kotlin: require(samples.all(Float::isFinite)))")

    if legacy_direct:
        return PreparedImpulse(list(samples), 0.0, dc_group_delay(samples), True)
    if is_identity(samples):
        return PreparedImpulse([1.0], 0.0, 0.0, False)

    # Endpoint response H(exp(j*pi/2)) (lines 35-41)
    endpoint_real = 0.0
    endpoint_imaginary = 0.0
    for tap, sample in enumerate(samples):
        angle = PI * tap / 2.0
        endpoint_real += sample * math.cos(angle)
        endpoint_imaginary -= sample * math.sin(angle)
    endpoint_magnitude = math.hypot(endpoint_real, endpoint_imaginary)

    # Fractional delay (lines 42-48)
    fractional_delay = (0.0 if endpoint_magnitude < MIN_ENDPOINT_MAGNITUDE
                        else math.atan2(endpoint_imaginary, endpoint_real) / PI)
    fractional_delay -= math.floor(fractional_delay + 0.5)
    if fractional_delay <= -0.5 + DELAY_EPSILON:
        fractional_delay = 0.5
    added_delay = REMAP_BASE_DELAY + fractional_delay

    # Sinc remap (lines 50-63): for each of REMAP_TAPS output bins, Kahan sum
    # over all source taps of sample[tap] * sinc(output - addedDelay - tap/2.0).
    remapped = []
    for output in range(REMAP_TAPS):
        remapped.append(compensated_sum(
            sample * sinc(output - added_delay - tap / 2.0)
            for tap, sample in enumerate(samples)
        ))

    # DC normalization (lines 65-69); Kotlin casts each tap to Float32 via
    # "(remapped[it] / dc).toFloat()" so the prepared samples are stored as float32.
    dc = compensated_sum(remapped)
    if not math.isfinite(dc) or abs(dc) < MIN_REMAP_DC:
        raise ValueError("remapped DC invalid (Kotlin: require(dc.isFinite() && abs(dc) >= MIN_REMAP_DC))")
    prepared = [to_float32(value / dc) for value in remapped]
    if not all(math.isfinite(value) for value in prepared):
        raise ValueError("prepared samples must be finite (Kotlin: require(prepared.all(Float::isFinite)))")

    return PreparedImpulse(prepared, added_delay, dc_group_delay(prepared), legacy_direct)


def headroom_scale(samples: list[float]) -> float:
    """fun headroomScale (DarwinOversampling.kt:85-100).

    Peak of |H(exp(jw))| over bins 0..RESPONSE_BINS of [0, pi], then
    min(1.0, 10^(-HEADROOM_DB/20) / peak). Kotlin returns the Float32 value
    `(... .toFloat()`, line :99)`, mirrored by the trailing to_float32.
    """
    if not samples:
        raise ValueError("samples must be non-empty")
    if not all(math.isfinite(value) for value in samples):
        raise ValueError("samples must be finite")
    peak = 0.0
    for bin_index in range(RESPONSE_BINS + 1):
        omega = PI * bin_index / RESPONSE_BINS
        real = 0.0
        imaginary = 0.0
        for tap, sample in enumerate(samples):
            real += sample * math.cos(omega * tap)
            imaginary -= sample * math.sin(omega * tap)
        peak = max(peak, math.hypot(real, imaginary))
    if not math.isfinite(peak) or peak <= 0.0:
        raise ValueError("invalid peak response")
    return to_float32(min(1.0, 10.0 ** (-HEADROOM_DB / 20.0) / peak))


def harmonic_amount(percent: float) -> float:
    """fun harmonicAmount (DarwinOversampling.kt:75-76).

    Float32 boundaries mirrored: percent.coerceIn() -> Float, /100f -> Float,
    squared -> Float.
    """
    value = percent if math.isfinite(percent) else 0.0
    value = max(0.0, min(100.0, value))
    scaled = to_float32(value / 100.0)
    return to_float32(scaled * scaled)


def harmonic_headroom_scale(amount: float) -> float:
    """fun harmonicHeadroomScale (DarwinOversampling.kt:78-80).

    1f / (1f + 0.2f * amount.coerceIn(0f, 1f)) with float32 intermediates.
    """
    value = amount if math.isfinite(amount) else 0.0
    value = max(0.0, min(1.0, value))
    product = to_float32(MAX_HARMONIC_ADDITION * value)
    denominator = to_float32(1.0 + product)
    return to_float32(1.0 / denominator)


def apply_gain(samples: list[float], gain: float) -> list[float]:
    """fun applyGain (DarwinOversampling.kt:82-83)."""
    return [sample * gain for sample in samples]


def prepared_crc(source_crc: int, legacy_direct: bool) -> int:
    """fun preparedCrc (DarwinOversampling.kt:72-73)."""
    return source_crc if legacy_direct else source_crc ^ CORRECTED_RATE_CRC_TAG


def to_float32(value: float) -> float:
    """IEEE-754 round-to-nearest-even cast, matching Kotlin Double.toFloat()."""
    import struct

    return struct.unpack("<f", struct.pack("<f", value))[0]
