"""Response/design tests: DC-safety, normalization, Reference null."""

from __future__ import annotations

from darwin_pack import core
from darwin_pack.analyze import frequency_response, step_response
from darwin_pack.designs import all_designs, quantize_to_int32


def test_all_designs_dc_safe_and_unit_after_normalize():
    for design in all_designs():
        int32, _ = quantize_to_int32(design)
        normalized, dc_sum, magnitude, ok = core.simulate_app_decode(int32)
        assert ok, design.file_name
        assert abs(dc_sum) >= magnitude * core.MIN_DC_SUM_RATIO, design.file_name
        assert abs(sum(normalized) - 1.0) < 1e-9, design.file_name


def test_reference_matches_identity_after_normalize():
    reference = all_designs()[0]
    int32, _ = quantize_to_int32(reference)
    normalized, _, _, ok = core.simulate_app_decode(int32)
    assert ok
    assert abs(normalized[0] - 1.0) < 1e-9
    assert all(abs(value) < 1e-9 for value in normalized[1:])
    prepared, added_delay, dc_delay = core.prepare_impulse_report(normalized)
    # identity short-circuit -> one-tap [1]
    assert prepared == [1.0]
    assert added_delay == 0.0 and dc_delay == 0.0


def test_average_and_slant_have_unit_dc_shape():
    import pytest

    for key in ("gentle_average", "warm_slant"):
        design = next(d for d in all_designs() if d.key == key)
        int32, _ = quantize_to_int32(design)
        normalized, _, _, _ = core.simulate_app_decode(int32)
        freqs, mags, phases, group = frequency_response(normalized)
        assert mags[0] == pytest.approx(1.0, abs=1e-9)  # DC exactly 1 after normalize
        assert all(m > 0 for m in mags)  # strictly nonzero response


def test_step_response_reaches_unit_dc():
    design = next(d for d in all_designs() if d.key == "gentle_average")
    int32, _ = quantize_to_int32(design)
    normalized, _, _, _ = core.simulate_app_decode(int32)
    steps = step_response(normalized)
    assert abs(steps[-1] - 1.0) < 1e-9