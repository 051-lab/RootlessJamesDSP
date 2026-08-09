"""Encoding/decoding contract tests for the Darwin pack core."""

from __future__ import annotations

from darwin_pack import core
from darwin_pack.designs import all_designs, quantize_to_int32


def test_round_trip_int32():
    values = [0, 1, -1, 2147483647, -2147483648, 1 << 20]
    padded = values + [0] * (256 - len(values))
    raw = core.encode_int32(padded)
    assert len(raw) == 1024
    decoded = core.decode_int32(raw)
    assert decoded == padded


def test_encode_requires_256_taps():
    import pytest

    with pytest.raises(ValueError):
        core.encode_int32([0.1, 0.2])


def test_decode_requires_1024_bytes():
    import pytest

    with pytest.raises(ValueError):
        core.decode_int32(b"\x00" * 100)


def test_kahan_sum_recovers_rounded_compensation():
    # Kahan compensation recovers the 3.0 that naive float addition would drop
    # when it rounds 1e16 + 3.0 (ulp of 1e16 is 2), then cancels against -1e16.
    assert core.kahan_sum([1e16, 3.0, -1e16]) == 4.0


def test_app_decode_normalizes_to_unit_dc():
    int32, _ = quantize_to_int32(all_designs()[1])
    normalized, dc_sum, magnitude, ok = core.simulate_app_decode(int32)
    assert ok
    assert abs(sum(normalized) - 1.0) < 1e-9
    assert abs(dc_sum) >= magnitude * core.MIN_DC_SUM_RATIO


def test_zero_dc_rejected():
    all_zero = [0] * 256
    _, dc_sum, magnitude, ok = core.simulate_app_decode(all_zero)
    assert not ok
    assert magnitude == 0.0