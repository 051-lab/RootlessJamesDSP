"""Cross-language parity: Python runtime vs committed Kotlin fixtures.

The fixtures at app/src/test/resources/darwin-parity/*.json are dumped by
app/src/test/.../dsp/DarwinOversamplingParityDumpTest.kt (run with
-Dparity.dump=true) and asserted identical on the JVM by
DarwinOversamplingParityTest.kt. This suite asserts the Python port in
darwin_pack/runtime.py reproduces the same signed float32 pipeline.

Tolerances:
  * coefficients           rel 1e-6  (float32 storage in Kotlin FloatArray)
  * added/dc group delay   rel 1e-9  (double math)
  * headroom / harmonics   rel 1e-6  (float32 single ops)
"""

import json
import math
from pathlib import Path

import pytest

from darwin_pack import runtime
from darwin_pack.designs import render_prime_fir, render_smooth_eq

REPO = Path(__file__).resolve().parents[3]
FIXTURES = REPO / "app" / "src" / "test" / "resources" / "darwin-parity"


def to_f32(value: float) -> float:
    return runtime.to_float32(value)


def identity256() -> list[float]:
    out = [0.0] * 256
    out[0] = 1.0
    return [to_f32(v) for v in out]


def two_tap() -> list[float]:
    out = [0.0] * 256
    out[0] = to_f32(0.875)
    out[1] = to_f32(0.125)
    return out


def ten_tap_average() -> list[float]:
    value = to_f32(0.1)
    return [value if i < 10 else 0.0 for i in range(256)]


def tone_slant_100() -> list[float]:
    n = 100.0
    slant = 0.25 * 2.0 - 1.0
    h = [0.0] * 256
    h[0] = (1.0 + slant) - 2.0 * slant * (1.0 / n)
    kmax = int(n)
    for k in range(1, kmax + 1):
        h[k] = -2.0 * slant * ((1.0 - k / n) / n)
    return [to_f32(v) for v in h]


def nontrivial_256() -> list[float]:
    out = [
        math.exp(-i / 45.0) * (0.55 + 0.3 * math.sin(i * 1.35))
        for i in range(256)
    ]
    return [to_f32(v) for v in out]


def clarity_brick() -> list[float]:
    return [to_f32(v) for v in render_prime_fir(0.9, 1.0)]


def smooth_tilt() -> list[float]:
    return [to_f32(v) for v in render_smooth_eq(0.8, 1.0, 1.0, 0.87, 0.88)]


CASES = {
    "identity": identity256,
    "two_tap": two_tap,
    "ten_tap_average": ten_tap_average,
    "tone_slant_100": tone_slant_100,
    "nontrivial_256": nontrivial_256,
    "clarity_brick": clarity_brick,
    "smooth_tilt": smooth_tilt,
}


def load_fixture(name: str) -> dict:
    path = FIXTURES / f"{name}.json"
    if not path.exists():
        pytest.skip(f"fixture {path.name} not present (run Kotlin dump first)")
    return json.loads(path.read_text(encoding="utf-8"))


@pytest.mark.parametrize("name", sorted(CASES))
def test_parity_against_kotlin_fixture(name: str) -> None:
    fixture = load_fixture(name)
    prepared = runtime.prepare_impulse(CASES[name]())
    samples = list(prepared.samples)

    assert len(samples) == int(fixture["tap_count"])
    assert prepared.legacy_direct == bool(fixture["legacy_direct"])

    expected_samples = [float(v) for v in fixture["samples"]]
    assert len(expected_samples) == len(samples)
    for index, (expected, actual) in enumerate(zip(expected_samples, samples)):
        tolerance = 1e-6 * max(1.0, abs(expected))
        assert actual == pytest.approx(expected, rel=tolerance), (
            f"{name} samples[{index}]"
        )

    for field in ("added_delay_samples", "dc_group_delay_samples"):
        expected = float(fixture[field])
        actual = getattr(prepared, field)
        tolerance = 1e-9 * max(1.0, abs(expected))
        assert actual == pytest.approx(expected, rel=tolerance), f"{name} {field}"

    expected_headroom = float(fixture["headroom_scale"])
    actual_headroom = runtime.headroom_scale(samples)
    tolerance = 1e-6 * max(1.0, abs(expected_headroom))
    assert actual_headroom == pytest.approx(expected_headroom, rel=tolerance), (
        f"{name} headroom_scale"
    )

    harmonics = fixture["harmonics"]
    amount = runtime.harmonic_amount(50.0)
    assert amount == 0.25
    expected_headroom_h = float(harmonics["headroom_scale_50"])
    actual_headroom_h = runtime.harmonic_headroom_scale(0.25)
    assert actual_headroom_h == pytest.approx(expected_headroom_h, rel=1e-6), (
        f"{name} harmonics.headroom_scale_50"
    )


def test_identity_short_circuit_shape() -> None:
    prepared = runtime.prepare_impulse(identity256())
    assert prepared.samples == [1.0]
    assert prepared.added_delay_samples == 0.0
    assert prepared.dc_group_delay_samples == 0.0


def test_nonidentity_full_remap_shape() -> None:
    prepared = runtime.prepare_impulse(nontrivial_256())
    assert len(prepared.samples) == 133
    assert prepared.added_delay_samples > 0.0
    assert prepared.dc_group_delay_samples >= 0.0