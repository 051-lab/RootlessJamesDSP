"""C7 + D: acceptance tests for the SHIPPED final filters.

Guards the deliverable properties: exactly the five filters, the reselected
gentle average A=1/9 B=0.25 (two-tap [0.875, 0.125]), warm slant A=0.35 B=0.425,
the PrimeFIR "Clarity Brick" high-cut (A=0.9, B=1.0) and the SmoothEQ
"Smooth Tilt" (treble=0.8, D=0.87, E=0.88), monotonic post-Darwin shape,
bounded gain/DC, and a stable reference identity. Runtime numbers are the
post-remap 48 kHz view (pipeline.run_pipeline). The clarity brick's stopband
is probed separately: the engine preserves its high-cut wall.
"""

from __future__ import annotations

import math
import zipfile

from darwin_pack import core, package
from darwin_pack.designs import all_designs
from darwin_pack.pipeline import max_gain_db, response_db, run_pipeline

RATE = 48000.0


def test_exactly_five_filters():
    designs = all_designs()
    assert [d.key for d in designs] == [
        "reference", "gentle_average", "warm_slant", "clarity_brick", "smooth_tilt",
    ]
    assert [d.file_name for d in designs] == [
        "reference_identity.flt", "gentle_average.flt", "warm_slant.flt",
        "clarity_brick.flt", "smooth_tilt.flt",
    ]
    assert all(d.params for d in designs if d.key != "reference")


def test_average_is_reselected_two_tap():
    gentle = next(d for d in all_designs() if d.key == "gentle_average")
    assert gentle.params["A"] == 1 / 9 and gentle.params["B"] == 0.25
    assert abs(gentle.taps[0] - 0.875) < 1e-12
    assert abs(gentle.taps[1] - 0.125) < 1e-12
    assert all(abs(v) < 1e-12 for v in gentle.taps[2:])


def test_warm_slant_is_selected():
    warm = next(d for d in all_designs() if d.key == "warm_slant")
    assert warm.params["A"] == 0.35 and warm.params["B"] == 0.425
    assert abs(warm.taps[0] - (0.85 - 2 * -0.15 * 1.0 / 35.65)) < 1e-9


def test_clarity_brick_is_primefir_render():
    brick = next(d for d in all_designs() if d.key == "clarity_brick")
    assert brick.params["A"] == 0.9 and brick.params["B"] == 1.0
    # the kernel is the non-prime windowed sinc: nonzero sum, center braced
    assert sum(brick.taps) > 0.0
    assert len(brick.taps) == core.FILTER_TAPS
    center = max(range(core.FILTER_TAPS), key=lambda i: abs(brick.taps[i]))
    # A=0.9, B=1.0 -> window 256, middle = 122 (position_middle=0.477)
    assert 100 <= center <= 140, center


def test_smooth_tilt_is_smooth_render():
    smooth = next(d for d in all_designs() if d.key == "smooth_tilt")
    assert smooth.params["treble"] == 0.8
    assert abs(smooth.params["D"] - 0.87) < 1e-9
    assert abs(smooth.params["E"] - 0.88) < 1e-9
    assert sum(smooth.taps) > 0.0  # DC-real (not a highpass), passive gains <= 1
    assert max(smooth.taps) <= 1.0


def test_runtime_shape_monotonic_pre_headroom():
    for design in all_designs():
        if design.key == "reference":
            continue
        if design.key == "clarity_brick":
            continue  # see test_clarity_brick_runtime_cut
        stages = run_pipeline(design.taps, key=design.key)
        probes = [5_000, 10_000, 15_000, 20_000, RATE / 2]
        gains = [response_db(stages.prepared, f, RATE) for f in probes]
        assert all(gains[i] >= gains[i + 1] + 1e-9 for i in range(len(gains) - 1)), (
            f"{design.key} not monotonic: {gains}"
        )


def test_clarity_brick_runtime_cut():
    brick = next(d for d in all_designs() if d.key == "clarity_brick")
    stages = run_pipeline(brick.taps, key=brick.key)
    assert response_db(stages.prepared, 5_000, RATE) < 0.5
    assert response_db(stages.prepared, 20_000, RATE) < -5.0
    assert response_db(stages.prepared, RATE / 2, RATE) <= -10.0


def test_max_gain_is_flat_and_bounded():
    for design in all_designs():
        stages = run_pipeline(design.taps, key=design.key)
        peak, _norm = max_gain_db(stages.prepared, bins=8192)
        limit = 0.3 if design.key == "clarity_brick" else 0.1
        assert peak <= limit, f"{design.key} exceeds {limit} dB ({peak:.3f})"
        assert peak > -0.001 or design.key == "gentle_average", design.key


def test_no_notch_or_resonance():
    """No gains below -20 dB in the audible passband (stopband gates separate)."""
    pass_band = [20, 100, 1000, 5000, 10000]
    for design in all_designs():
        if design.key == "reference":
            continue
        stages = run_pipeline(design.taps, key=design.key)
        for freq in pass_band:
            gain = response_db(stages.prepared, freq, RATE)
            assert gain > -20.0, f"{design.key} notch at {freq} Hz ({gain:.2f} dB)"


def test_dc_and_delay_are_stable():
    gentle = next(d for d in all_designs() if d.key == "gentle_average")
    warm = next(d for d in all_designs() if d.key == "warm_slant")
    for design in (gentle, warm):
        stages = run_pipeline(design.taps, key=design.key)
        assert abs(sum(stages.normalized) - 1.0) < 1e-6
        assert abs(stages.headroom_scale - 0.8912511) < 1e-6
        assert 1.0 < stages.added_delay < 2.5
        assert 0.0 <= stages.dc_group_delay < 4.0


def test_new_designs_pass_dc_gate():
    for key in ("clarity_brick", "smooth_tilt"):
        design = next(d for d in all_designs() if d.key == key)
        stages = run_pipeline(design.taps, key=key)
        assert stages.dc_ok, f"{key} failed the app DC gate"


def test_identity_entry_stays_one_tap(tmp_path):
    """reference_identity.flt must survive the full quantize/decode cycle as a unit impulse."""
    out = tmp_path / "pkg.zip"
    package.assemble(all_designs(), out)
    with zipfile.ZipFile(out) as archive:
        raw = archive.read("reference_identity.flt")
    int32 = core.decode_int32(raw)
    assert int32[0] != 0 and all(v == 0 for v in int32[1:])
    normalized, dc_sum, magnitude, ok = core.simulate_app_decode(int32)
    assert ok and len(normalized) == core.FILTER_TAPS
    assert abs(normalized[0] - 1.0) < 1e-9 and all(abs(v) < 1e-9 for v in normalized[1:])


def test_final_package_is_deterministic_without_plots(tmp_path):
    first = tmp_path / "a.zip"
    second = tmp_path / "b.zip"
    package.assemble(all_designs(), first)
    package.assemble(all_designs(), second)
    assert first.read_bytes() == second.read_bytes()
    with zipfile.ZipFile(first) as archive:
        assert not any(name.endswith(".png") for name in archive.namelist())
        assert {n for n in archive.namelist() if n.endswith(".flt")} == {
            d.file_name for d in all_designs()
        }