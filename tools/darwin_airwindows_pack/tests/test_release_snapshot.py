"""Deterministic release-snapshot verification (Phase 3).

Proves the committed Darwin v0.2.0-alpha.1 release snapshot is reproducible:
a clean `package.assemble(all_designs())` in a throwaway directory must be
byte-identical to the ZIP committed under `packages/darwin/...` and the
per-filter extras must match the archive payload. The expected archive SHA-256
is pinned so that any accidental drift (or a purposefully re-rendered release)
is caught and must be reconciled in lockstep with this file, the snapshot's
SHA256SUMS, and the audit documentation.
"""

from __future__ import annotations

import hashlib
import json
import struct
import zipfile
from pathlib import Path

from darwin_pack import core, package
from darwin_pack.designs import all_designs

REPO_ROOT = Path(__file__).resolve().parents[3]
SNAPSHOT_DIR = (
    REPO_ROOT / "packages" / "darwin" / "airwindows-inspired" / "v0.2.0-alpha.1"
)
SNAPSHOT_ZIP = SNAPSHOT_DIR / "airwindows-inspired-darwin-v0.2.0-alpha.1.zip"
EXPECTED_SHA256 = "427294f528e703bb341da916703906ad4938e4cbe0e76a9b062f415df1018fba"

EXPECTED_FILTERS = [
    ("Reference (Identity)", "reference_identity.flt"),
    ("Gentle Average", "gentle_average.flt"),
    ("Warm Slant", "warm_slant.flt"),
    ("Clarity Brick", "clarity_brick.flt"),
    ("Smooth Tilt", "smooth_tilt.flt"),
]


def _sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def _assemble_in(tmp_path: Path) -> Path:
    out = tmp_path / "clean-out" / "pkg.zip"
    out.parent.mkdir(parents=True, exist_ok=True)
    package.assemble(all_designs(), out)
    return out


def test_clean_generation_matches_committed_sha256(tmp_path):
    generated = _assemble_in(tmp_path).read_bytes()
    assert _sha256(generated) == EXPECTED_SHA256


def test_committed_snapshot_exists_and_matches_sha256():
    assert SNAPSHOT_ZIP.is_file(), "committed snapshot zip missing"
    assert _sha256(SNAPSHOT_ZIP.read_bytes()) == EXPECTED_SHA256


def test_committed_zip_is_byte_identical_to_clean_generation(tmp_path):
    generated = _assemble_in(tmp_path).read_bytes()
    assert generated == SNAPSHOT_ZIP.read_bytes()


def test_archive_contains_exactly_intended_payload(tmp_path):
    generated = _assemble_in(tmp_path)
    with zipfile.ZipFile(generated) as archive:
        assert sorted(archive.namelist()) == sorted(
            ["filter.json"] + [name for _, name in EXPECTED_FILTERS]
        )


def test_every_flt_is_256_signed_int32_le_1024_bytes(tmp_path):
    generated = _assemble_in(tmp_path)
    with zipfile.ZipFile(generated) as archive:
        for file_name in (name for _, name in EXPECTED_FILTERS):
            raw = archive.read(file_name)
            assert len(raw) == 1024, f"{file_name}: expected 1024 bytes"
            assert len(raw) == core.FILTER_TAPS * 4
            values = struct.unpack(f"<{core.FILTER_TAPS}i", raw)
            assert all(-(2**31) <= v < 2**31 for v in values)


def test_manifest_has_five_filters_in_expected_order(tmp_path):
    generated = _assemble_in(tmp_path)
    with zipfile.ZipFile(generated) as archive:
        manifest = json.loads(archive.read("filter.json"))
    assert len(manifest["list"]) == 5
    assert [(item["title"], item["path"].rsplit("/", 1)[-1]) for item in manifest["list"]] == EXPECTED_FILTERS


def test_generation_is_deterministic(tmp_path):
    first = _assemble_in(tmp_path).read_bytes()
    second = _assemble_in(tmp_path).read_bytes()
    assert first == second


def test_committed_per_filter_extras_match_archive(tmp_path):
    generated = _assemble_in(tmp_path)
    with zipfile.ZipFile(generated) as archive:
        for file_name in (name for _, name in EXPECTED_FILTERS):
            committed = (SNAPSHOT_DIR / file_name).read_bytes()
            assert committed == archive.read(file_name), f"{file_name} drifted from archive"


def test_committed_snapshot_sha256sums_are_consistent():
    sums = {}
    for line in (SNAPSHOT_DIR / "SHA256SUMS").read_text(encoding="utf-8").splitlines():
        digest, name = line.split(maxsplit=1)
        sums[name] = digest
    for file_name in (name for _, name in EXPECTED_FILTERS):
        assert sums[file_name] == _sha256((SNAPSHOT_DIR / file_name).read_bytes())
    assert sums[SNAPSHOT_ZIP.name] == EXPECTED_SHA256