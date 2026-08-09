"""Response analysis helpers for the validation report (pure, no plotting)."""

from __future__ import annotations

import math

from . import core
from .core import FilterResult


def frequency_response(samples, bins: int = 8192):
    """Return (freqs_hz_normalized, mag_db, phase_radians, group_delay_rad).

    Frequency axis is normalized (0..pi). Group delay is computed by finite
    difference of the unwrapped phase to avoid a second magnitude scan.
    """
    n = len(samples)
    freqs = [math.pi * k / bins for k in range(bins + 1)]
    mags = []
    phases = []
    for omega in freqs:
        real = 0.0
        imaginary = 0.0
        # H(exj*omega): real += h cos, imaginary -= h sin  (matches headroomScale)
        for tap, value in enumerate(samples):
            angle = omega * tap
            real += value * math.cos(angle)
            imaginary -= value * math.sin(angle)
        mags.append(math.hypot(real, imaginary))
        phases.append(math.atan2(imaginary, real))
    unwrapped = core.phase_unwrap(phases)
    group = []
    step = freqs[1] - freqs[0]
    for k in range(bins + 1):
        left = unwrapped[k - 1] if k > 0 else unwrapped[k]
        right = unwrapped[k + 1] if k < bins else unwrapped[k]
        group.append(-(right - left) / (2.0 * step))
    return freqs, mags, unwrapped, group


def step_response(samples, length: int = 256) -> list[float]:
    out = []
    acc = 0.0
    for n in range(length):
        acc += samples[n] if n < len(samples) else 0.0
        out.append(acc)
    return out