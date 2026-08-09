"""Package-level tests: assembly, structure, determinism."""

from __future__ import annotations

import zipfile

from darwin_pack import core, package
from darwin_pack.designs import all_designs


def _assemble(tmp_path):
    out = tmp_path / "pkg.zip"
    package.assemble(all_designs(), out)
    return out


def test_assemble_and_validate(tmp_path):
    out = _assemble(tmp_path)
    validation = package.validate(out)
    assert validation["ok"], validation.get("errors")
    assert len(validation["entries"]) == len(all_designs())
    assert len(validation["entries"]) == 5
    for entry in validation["decoded"]:
        assert entry["dc_ok"]
        assert abs(entry["sum_after_normalize"] - 1.0) < 1e-6


def test_manifest_order_and_names(tmp_path):
    out = _assemble(tmp_path)
    with zipfile.ZipFile(out) as archive:
        import json

        manifest = json.loads(archive.read("filter.json"))
        names = [item["path"].rsplit("/", 1)[-1] for item in manifest["list"]]
        assert names == [d.file_name for d in all_designs()]
        assert len(names) == len(set(names))
        assert all(n.lower().endswith(".flt") for n in names)


def test_deterministic_output(tmp_path):
    first = _assemble(tmp_path)
    second = _assemble(tmp_path)
    assert first.read_bytes() == second.read_bytes()


def test_archive_entry_sizes(tmp_path):
    out = _assemble(tmp_path)
    with zipfile.ZipFile(out) as archive:
        for name in archive.namelist():
            if name.endswith(".flt"):
                assert archive.getinfo(name).file_size == 1024
        assert archive.getinfo("filter.json").file_size <= core.MAX_MANIFEST_BYTES