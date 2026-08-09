"""Phase C3/C4: Airwindows parameter sweeps evaluated on the post-Darwin response.

All gain figures are the pre-headroom post-Darwin shape at a 48 kHz route rate.
Every candidate shape peaks at ~0 dB, so the app's autoHeadroom applies the same
uniform -1.00 dB at the listener (headroomScale 0.8913); it does not change the
shape and therefore does not affect selection.
"""

from __future__ import annotations

from . import pipeline
from .designs import render_average, render_prime_fir, render_smooth_eq, render_tone_slant

ROUTE_48 = 48000.0
NYQUIST_48 = 24000.0

PROBE_FREQS = (20, 100, 1000, 2000, 5000, 10000, 15000, 20000)


def gains_at(samples, sample_rate: float = ROUTE_48) -> dict:
    out = {}
    for f in PROBE_FREQS:
        if f < sample_rate / 2.0:
            out[f] = pipeline.response_db(samples, f, sample_rate)
    out["nyquist"] = pipeline.response_db(samples, sample_rate / 2.0, sample_rate)
    return out


def _score_average(stages: pipeline.PipelineStages) -> dict:
    g = gains_at(stages.normalized)
    violations = []
    for f in (20, 100, 1000, 2000):
        if abs(g[f]) > 0.15:
            violations.append(f"|g({f}Hz)|={g[f]:.3f}dB > 0.15dB")
    max_db, _max_norm = pipeline.max_gain_db(stages.normalized)
    if max_db > 0.1:
        violations.append(f"max gain {max_db:.3f}dB > +0.1dB")
    notch = min(g[f] for f in PROBE_FREQS)
    if notch < -20.0:
        violations.append(f"notch {notch:.2f}dB < -20dB")
    b05 = -0.6 <= g[5000] <= -0.1
    b10 = -1.5 <= g[10000] <= -0.5
    b20 = -3.0 <= g[20000] <= -1.0
    center_error = (
        (g[5000] - (-0.35)) ** 2
        + (g[10000] - (-1.00)) ** 2
        + (g[20000] - (-2.00)) ** 2
    )
    penalty = (0.0 if b05 else 0.5) + (0.0 if b10 else 0.5) + (0.0 if b20 else 0.5) + 4.0 * len(violations)
    return {
        "gains_48k": g,
        "max_gain_db_pre": max_db,
        "violations": violations,
        "center_error": center_error,
        "penalty": penalty,
        "score": center_error + penalty,
        "vetoed": bool(violations),
    }


def _score_tone_slant(stages: pipeline.PipelineStages) -> dict:
    g = gains_at(stages.normalized)
    violations = []
    for f in (20, 100, 1000):
        if abs(g[f]) > 0.2:
            violations.append(f"|g({f}Hz)|={g[f]:.3f}dB > 0.2dB")
    max_db, _max_norm = pipeline.max_gain_db(stages.normalized)
    if max_db > 0.1:
        violations.append(f"max gain {max_db:.3f}dB > +0.1dB")
    if not (-1.8 <= g[10000] <= -0.5):
        violations.append(f"g(10kHz)={g[10000]:.3f}dB outside [-1.8,-0.5]")
    if not (-3.5 <= g[20000] <= -1.5):
        violations.append(f"g(20kHz)={g[20000]:.3f}dB outside [-3.5,-1.5]")
    if not (g[5000] >= g[10000] >= g[15000] >= g[20000]):
        violations.append("not monotonic 5k..20k")
    center_error = (
        (g[10000] - (-1.15)) ** 2
        + (g[20000] - (-2.50)) ** 2
    )
    penalty = 4.0 * len(violations)
    return {
        "gains_48k": g,
        "max_gain_db_pre": max_db,
        "violations": violations,
        "center_error": center_error,
        "penalty": penalty,
        "score": center_error + penalty,
        "vetoed": bool(violations),
    }


def sweep_average(A_values, B_values) -> list[dict]:
    results = []
    for A in A_values:
        for B in B_values:
            stages = pipeline.run_pipeline(
                render_average(A, B), key=f"average A={A} B={B}"
            )
            score = _score_average(stages)
            score.update({"A": A, "B": B, "stages": stages})
            results.append(score)
    return sorted(results, key=lambda r: (r["vetoed"], r["score"]))


def sweep_tone_slant(A_values, B_values) -> list[dict]:
    results = []
    for A in A_values:
        for B in B_values:
            stages = pipeline.run_pipeline(
                render_tone_slant(A, B), key=f"tone_slant A={A} B={B}"
            )
            score = _score_tone_slant(stages)
            score.update({"A": A, "B": B, "stages": stages})
            results.append(score)
    return sorted(results, key=lambda r: (r["vetoed"], r["score"]))


def select_average() -> dict:
    A_values = (1 / 9, 2 / 9, 1 / 3, 0.5, 1.0)
    B_values = (0.125, 0.25, 0.375, 0.5, 1.0)
    ranked = sweep_average(A_values, B_values)
    return ranked[0], ranked


def select_tone_slant() -> dict:
    A_values = (0.20, 0.35, 0.50, 0.75, 1.00)
    B_values = (0.40, 0.425, 0.45, 0.25)
    ranked = sweep_tone_slant(A_values, B_values)
    return ranked[0], ranked


def _score_prime_fir(stages: pipeline.PipelineStages) -> dict:
    """PrimeFIR brick, measured on the STAGES.PREPARED (post-Darwin) view.

    The 256->133 remap is what the app actually plays, so the wall is scored
    there: flat transparent passband to 10 kHz, clean high-cut at 20 kHz and a
    deep floor through Nyquist. Preference to the deepest 24 kHz stop and least
    passband ripple; veto only non-bricks.
    """
    g = gains_at(stages.prepared)
    violations = []
    for f in (20, 100, 1000, 5000):
        if abs(g[f]) > 0.25:
            violations.append(f"|g({f}Hz)|={g[f]:.3f}dB > 0.25dB")
    max_db, _max_norm = pipeline.max_gain_db(stages.prepared)
    if max_db > 0.5:
        violations.append(f"max gain {max_db:.3f}dB > +0.5dB")
    if g[20000] > -1.0 or g["nyquist"] > -3.0:
        violations.append(
            f"not a real high-cut (20k {g[20000]:.3f}dB, "
            f"nyquist {g['nyquist']:.3f}dB)"
        )
    if not (g[10000] + 0.01 >= g[15000] >= g[20000]):
        violations.append("not monotonic 10..20k")
    deep = max(0.0, -45.0 - g[20000]) / 10.0  # deepest 20k wins
    center = abs(g[10000] - 0.0)
    score = center + deep
    penalty = 4.0 * len(violations)
    return {
        "gains_48k": g,
        "max_gain_db_pre": max_db,
        "violations": violations,
        "center_error": center,
        "penalty": penalty,
        "score": score + penalty,
        "vetoed": bool(violations),
    }


def _score_smooth_eq(stages: pipeline.PipelineStages) -> dict:
    """SmoothEQ extended tilt, measured on the STAGES.PREPARED (post-Darwin) view.

    The remap tints an already-gentle shelf, so a smooth tilt should land at
    about -1.0..-1.6 dB at 10k/20k, monotonic, flat below 1 kHz. Veto stands on
    kink/ripple/not-monotonic only.
    """
    g = gains_at(stages.prepared)
    violations = []
    for f in (20, 100, 1000):
        if abs(g[f]) > 0.2:
            violations.append(f"|g({f}Hz)|={g[f]:.3f}dB > 0.2dB")
    max_db, _max_norm = pipeline.max_gain_db(stages.prepared)
    if max_db > 0.1:
        violations.append(f"max gain {max_db:.3f}dB > +0.1dB")
    if not (g[5000] >= g[10000] >= g[15000] >= g[20000]):
        violations.append("not monotonic 5..20k")
    if not (-2.0 <= g[10000] <= -0.2):
        violations.append(f"10k {g[10000]:.3f}dB outside [-2.0,-0.2]")
    if not (-2.5 <= g[20000] <= -1.0):
        violations.append(f"20k {g[20000]:.3f}dB outside [-2.5,-1.0]")
    center_error = (g[10000] - (-0.9)) ** 2 + (g[20000] - (-1.6)) ** 2
    penalty = 3.0 * len(violations)
    return {
        "gains_48k": g,
        "max_gain_db_pre": max_db,
        "violations": violations,
        "center_error": center_error,
        "penalty": penalty,
        "score": center_error + penalty,
        "vetoed": bool(violations),
    }


def sweep_prime_fir(A_values, B_values) -> list[dict]:
    results = []
    for A in A_values:
        for B in B_values:
            stages = pipeline.run_pipeline(
                render_prime_fir(A, B), key=f"prime_fir A={A} B={B}"
            )
            score = _score_prime_fir(stages)
            score.update({"A": A, "B": B, "stages": stages})
            results.append(score)
    return sorted(results, key=lambda r: (r["vetoed"], r["score"]))


def sweep_smooth_eq(grid: list[tuple[float, float, float]]) -> list[dict]:
    """grid = [(treble, D, E)] triples; mid = bass = 1.0 fixed."""
    results = []
    for treble, d_param, e_param in grid:
        stages = pipeline.run_pipeline(
            render_smooth_eq(treble, 1.0, 1.0, d_param, e_param),
            key=f"smooth_eq t={treble} D={d_param} E={e_param}",
        )
        score = _score_smooth_eq(stages)
        score.update({"treble": treble, "D": d_param, "E": e_param, "stages": stages})
        results.append(score)
    return sorted(results, key=lambda r: (r["vetoed"], r["score"]))
