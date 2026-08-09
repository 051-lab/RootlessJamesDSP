"""Airwindows-inspired FIR designs for the Darwin pack.

All designs are *sample-rate independent*: they are defined on the normalized
frequency axis the app consumes (see runtime.py for the 256->133 transform).

The two tone renderers below are EXACT fixed-parameter FIR renderings of the
Airwindows source equations (see SOURCES.md for exact line citations),
including the dry/wet blend embedded into the coefficients.

Average (plugins/WinVST/Average/AverageProc.cpp):
    overallscale = A*9.0 + 1.0             (line 26)
    gain = overallscale; for i in 0..9:
        if gain > 1.0: f[i] = 1.0; gain -= 1.0
        else:          f[i] = gain; gain  = 0.0   (lines 31-40)
    overallscale = max(overallscale, 1.0)
    f[i] /= overallscale                   (lines 43-54)
    wet = sum f[i] x[n-i]; out = wet*acc + (1-wet)*dry   (lines 78-112)
    => h_final = B*f + (1-B)*identity   [dry/wet embedded in the FIR]

ToneSlant (plugins/WinVST/ToneSlant/ToneSlantProc.cpp):
    overallscale = A*99.0 + 1.0            (line 26)
    applySlant = B*2.0 - 1.0               (line 27)
    f[0] = 1/N; f[k] = (1-k)/N, k = 1..floor(N)   (lines 30-40)
    out = x + applySlant*(x - 2*sum f[k]*x[n-k])    (lines 57-71)
    => h[0] = 1+s - 2*s*f[0];  h[k] = -2*s*f[k] (k >= 1)

PrimeFIR (plugins/WinVST/PrimeFIR/PrimeFIRProc.cpp), non-prime mode:
    freq = pow(A,2)*M_PI_2                (line 11)
    positionMiddle = sin(freq)*0.5        (line 12)
    freq /= overallscale                  (line 13)
    window = max(2, min(B*256*overallscale, 998)) (lines 14-15)
    middle = int(window*positionMiddle)   (line 17)
    nonPrime (C < 0.5): fir[k] = sinc((k-middle)*freq)*sin((k/window)*pi)
        for every k != middle; fir[middle] = 1.0  (lines 19-30)
    the plugin's buffer loop is a direct-form FIR on the past samples
    (y[n] = sum_{k=1..window-1} fir[k]*x[n-k], lines 55-83), so the plugins
    exact impulse response is h[k] = fir[k] (fir[0] is 0 by the window).
    => taps = fir, zero-padded (constant gains *0.25 and sqrt(freq) are
        global and are absorbed by the app's DC normalization).

SmoothEQ (plugins/WinVST/SmoothEQ/SmoothEQProc.cpp):
    six fixed Bessel lowpass banks (A,B,C from pow(D,2); D,E,F from pow(E,4)),
    each a Tan-DF1 biquad with the plugin's exact reorderings (lines 17-40, 42-83).
    three cascade stages of band-split + gain merge (lines 92-129):
        treble = x - LP_A(x);  bass = LP_D(mid);  mid -= bass
        mix = bass*bassGain + mid*midGain + treble*trebleGain
        (repeated with banks B,E then C,F)
    strictly linear: taps = exact impulse response of the cascade (truncated
    to FILTER_TAPS; the Bessel banks decay inside ~25 samples at these corners).
"""

from __future__ import annotations

import math
from dataclasses import dataclass

from . import core

FILTER_TAPS = core.FILTER_TAPS


@dataclass(frozen=True)
class Design:
    key: str
    title: str
    file_name: str
    taps: list[float]
    description: str
    source: str = ""
    params: dict = None


def render_average(A: float, B: float, taps: int = FILTER_TAPS) -> list[float]:
    """Exact fixed-parameter FIR rendering of Airwindows Average (see module doc)."""
    overall_scale = A * 9.0 + 1.0
    gain = overall_scale
    f = [0.0] * 10
    for index in range(10):
        if gain > 1.0:
            f[index] = 1.0
            gain -= 1.0
        else:
            f[index] = gain
            gain = 0.0
    if overall_scale < 1.0:
        overall_scale = 1.0
    for index in range(10):
        f[index] /= overall_scale
    h = [0.0] * 10
    h[0] = B * f[0] + (1.0 - B)      # dry/wet embedded: B*wet + (1-B)*dry
    for index in range(1, 10):
        h[index] = B * f[index]
    out = [0.0] * taps
    out[:10] = h
    return out


def render_tone_slant(A: float, B: float, taps: int = FILTER_TAPS) -> list[float]:
    """Exact fixed-parameter FIR rendering of Airwindows ToneSlant (module doc)."""
    overall_scale = A * 99.0 + 1.0
    apply_slant = B * 2.0 - 1.0
    k_max = int(math.floor(overall_scale))  # largest k with k <= overall_scale
    f = [(1.0 - k / overall_scale) / overall_scale for k in range(k_max + 1)]
    h = [0.0] * (k_max + 1)
    h[0] = (1.0 + apply_slant) - 2.0 * apply_slant * f[0]
    for k in range(1, k_max + 1):
        h[k] = -2.0 * apply_slant * f[k]
    out = [0.0] * taps
    out[: k_max + 1] = h
    return out


def _sinc(value: float) -> float:
    return 1.0 if abs(value) < 1e-12 else math.sin(value) / value


def render_prime_fir(A: float, B: float, taps: int = FILTER_TAPS,
                     sample_rate: float = 44100.0) -> list[float]:
    """Exact fixed-parameter FIR rendering of Airwindows PrimeFIR (module doc).

    Rendered at the plugin's canonical 44100 Hz host (overallscale = 1.0); the
    kernel length never exceeds ``taps`` because B scales the window in tap
    units. The app's DC normalization absorbs the constant gain factors.
    """
    overallscale = sample_rate / 44100.0
    freq = A * A * math.pi / 2.0
    if freq < 0.0001:
        freq = 0.0001
    position_middle = math.sin(freq) * 0.5
    freq_sr = freq / overallscale
    window = int(B * 256.0 * overallscale)
    if window < 2:
        window = 2
    if window > 998:
        window = 998
    middle = int(window * position_middle)
    fir = [0.0] * window
    for fip in range(middle):
        fir[fip] = _sinc((fip - middle) * freq_sr) * math.sin(fip / window * math.pi)
    fir[middle] = 1.0
    for fip in range(middle + 1, window):
        fir[fip] = _sinc((fip - middle) * freq_sr) * math.sin(fip / window * math.pi)
    out = [0.0] * taps
    out[:window] = fir
    return out


def _bessel_bank(freq_hint: float, reso: float, overallscale: float) -> dict:
    """One of SmoothEQ's Tan-DF1 Bessel banks (fixed coefficients per render)."""
    freq = freq_hint
    if freq < 0.00025:
        freq = 0.00025
    if freq > 0.4999:
        freq = 0.4999
    k = math.tan(math.pi * freq)
    norm = 1.0 / (1.0 + k / reso + k * k)
    return {
        "a0": k * k * norm, "a1": 2.0 * k * k * norm, "a2": k * k * norm,
        "b1": 2.0 * (k * k - 1.0) * norm, "b2": (1.0 - k / reso + k * k) * norm,
        "s1": 0.0, "s2": 0.0,
    }


def _bank_step(bank: dict, value: float) -> float:
    out = value * bank["a0"] + bank["s1"]
    bank["s1"] = value * bank["a1"] - out * bank["b1"] + bank["s2"]
    bank["s2"] = value * bank["a2"] - out * bank["b2"]
    return out


def render_smooth_eq(treble: float, mid: float, bass: float,
                     d_param: float, e_param: float, taps: int = FILTER_TAPS,
                     sample_rate: float = 44100.0) -> list[float]:
    """Exact impulse response of the (linear) Airwindows SmoothEQ cascade.

    `treble`, `mid`, `bass` are the final band gains (plugin computes gain*2 from
    its A/B/C; kept <= 1 so the filter is passive and DC-realistic). d_param/e_param
    set the lower/upper crossovers exactly as the plugin's pow(D,2)/pow(E,4) banks.
    The plugin renders no dry/wet; the fixed per-render banks make the whole chain
    LTI, so the truncated impulse response is an exact linear rendering.
    """
    overall_scale = sample_rate / 44100.0
    bank_a = _bessel_bank((d_param ** 2) * (0.25 / overall_scale) * 1.9047076123, 1.02331395383, overall_scale)
    bank_b = _bessel_bank((d_param ** 2) * (0.25 / overall_scale) * 1.68916826762, 0.611194546878, overall_scale)
    bank_c = _bessel_bank((d_param ** 2) * (0.25 / overall_scale) * 1.60391912877, 0.510317824749, overall_scale)
    bank_d = _bessel_bank((e_param ** 4) * (0.25 / overall_scale) * 1.904707620937, 1.02331395383, overall_scale)
    bank_e = _bessel_bank((e_param ** 4) * (0.25 / overall_scale) * 1.68916826762, 0.611194546878, overall_scale)
    bank_f = _bessel_bank((e_param ** 4) * (0.25 / overall_scale) * 1.60391912877, 0.510317824749, overall_scale)

    result = [0.0] * taps
    for index in range(taps):
        sample = 1.0 if index == 0 else 0.0
        treble_sample = sample
        out = _bank_step(bank_a, treble_sample); mid_sample = out; treble_sample -= out
        out = _bank_step(bank_d, mid_sample); bass_sample = out; mid_sample -= out
        treble_sample = (bass_sample * bass) + (mid_sample * mid) + (treble_sample * treble)
        out = _bank_step(bank_b, treble_sample); mid_sample = out; treble_sample -= out
        out = _bank_step(bank_e, mid_sample); bass_sample = out; mid_sample -= out
        treble_sample = (bass_sample * bass) + (mid_sample * mid) + (treble_sample * treble)
        out = _bank_step(bank_c, treble_sample); mid_sample = out; treble_sample -= out
        out = _bank_step(bank_f, mid_sample); bass_sample = out; mid_sample -= out
        result[index] = (bass_sample * bass) + (mid_sample * mid) + (treble_sample * treble)
    return result


def _reference() -> Design:
    taps = [0.0] * FILTER_TAPS
    taps[0] = 1.0
    return Design(
        key="reference",
        title="Reference (Identity)",
        file_name="reference_identity.flt",
        taps=taps,
        description="Single-unit impulse; the app short-circuits it to a one-tap "
        "[1f] convolver impulse (runtime.prepare_impulse identity branch). "
        "Validates the decode/normalize chain; constant-gain relative to bypass "
        "(1.0, or 0.8913 with autoHeadroom).",
        source="none",
    )


def _gentle_average(A: float, B: float) -> Design:
    return Design(
        key="gentle_average",
        title="Gentle Average",
        file_name="gentle_average.flt",
        taps=render_average(A, B),
        description=(
            f"Exact Airwindows Average render, A={A}, B={B}. Embedding "
            "dry/wet into the FIR: h[0] = B*f[0] + (1-B), h[k] = B*f[k]. May be "
            "updated by the parameter sweep (Phase C4)."
        ),
        source=f"Airwindows Average A={A} B={B}",
        params={"A": A, "B": B},
    )


def _warm_slant(A: float, B: float) -> Design:
    return Design(
        key="warm_slant",
        title="Warm Slant",
        file_name="warm_slant.flt",
        taps=render_tone_slant(A, B),
        description=(
            f"Exact ToneSlant render A={A}, B={B} "
            f"(applySlant={B * 2.0 - 1.0:.2f}, overallscale={A * 99.0 + 1.0:.2f}). "
            "Warm (treble-down) tilt; may be updated by the post-selection sweep."
        ),
        source=f"Airwindows ToneSlant A={A} B={B}",
        params={"A": A, "B": B},
    )


def _clarity_brick(A: float, B: float) -> Design:
    return Design(
        key="clarity_brick",
        title="Clarity Brick",
        file_name="clarity_brick.flt",
        taps=render_prime_fir(A, B),
        description=(
            f"Exact PrimeFIR render A={A}, B={B} (non-prime windowed sinc; "
            f"cutoff = A^2 * 11025 Hz). Linear-phase windowed-sinc high-cut; the "
            "app's DC normalization absorbs the constant gain factors. No "
            "dry/wet mixing in the source; kernel is the plugin's direct-form."
        ),
        source=f"Airwindows PrimeFIR A={A} B={B}, non-prime mode, 44100 Hz",
        params={"A": A, "B": B},
    )


def _smooth_tilt(treble: float, d_param: float, e_param: float,
                 mid: float = 1.0, bass: float = 1.0) -> Design:
    return Design(
        key="smooth_tilt",
        title="Smooth Tilt",
        file_name="smooth_tilt.flt",
        taps=render_smooth_eq(treble, mid, bass, d_param, e_param),
        description=(
            f"Exact SmoothEQ render treble={treble}, mid={mid}, bass={bass}, "
            f"D={d_param}, E={e_param}. Smooth extended-band tilt (three "
            "Bessel lowpass banks built from the plugin's two crossover params); "
            "linear, passive, DC-real. Band-split + gain merge reproduced exactly."
        ),
        source=f"Airwindows SmoothEQ treble={treble} mid={mid} bass={bass} D={d_param} E={e_param}",
        params={"treble": treble, "mid": mid, "bass": bass, "D": d_param, "E": e_param},
    )


def all_designs() -> list[Design]:
    """Final five-filter package (values finalized after the C3/C4/D-phase sweeps)."""
    return [
        _reference(),
        _gentle_average(1 / 9, 0.25),
        _warm_slant(0.35, 0.425),
        _clarity_brick(0.9, 1.0),
        _smooth_tilt(0.8, 0.87, 0.88),
    ]


def quantize_to_int32(design: Design, max_int: int = core.Q31_SCALE) -> tuple[list[int], float]:
    """Scale a design to the full signed-int32 range, then round.

    The app's DC normalization divides by the decoded sum, so any global scale is
    undone; using the full range maximizes quantization SNR. A constant slightly
    under 2**31 keeps the identity tap representable (2**31 itself is not a valid
    signed int32).
    """
    peak = max(abs(value) for value in design.taps)
    if peak == 0.0:
        raise ValueError(f"design {design.key} is all zeros")
    scale = (core.Q31_SCALE - 1.0) / peak
    return [int(round(value * scale)) for value in design.taps], scale