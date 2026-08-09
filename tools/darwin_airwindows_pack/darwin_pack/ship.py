"""C9: emit the release package under packages/darwin/airwindows-inspired/.

Produces:
    packages/darwin/airwindows-inspired/v0.2.0-alpha.1/
        airwindows-inspired-darwin-v0.2.0-alpha.1.zip   deterministic package
        *_filter.flt                                    per-filter raw bytes
        validation-report.md  parameter-sweep.md  runtime-response.md
        multirate-report.md   multirate-runtime.csv
        LICENSES.md           README.md
        SHA256SUMS

`out/` is a git-ignored scratch area; this directory is the shipped snapshot.
"""

from __future__ import annotations

import hashlib
import shutil
import sys
import zipfile
from pathlib import Path

from darwin_pack import core, reports
from darwin_pack.designs import all_designs

PACKAGE_LABEL = "v0.2.0-alpha.1"
ZIP_NAME = "airwindows-inspired-darwin-v0.2.0-alpha.1.zip"
SRC_ZIP_NAME = "airwindows-inspired-darwin-v0.2.zip"


def sha256_of(path: Path) -> str:
    digest = hashlib.sha256()
    with path.open("rb") as fh:
        for chunk in iter(lambda: fh.read(1 << 16), b""):
            digest.update(chunk)
    return digest.hexdigest()


def build(repo_root: Path) -> Path:
    pack_root = repo_root / "tools" / "darwin_airwindows_pack"
    out_dir = pack_root / "out"
    rel_dir = repo_root / "packages" / "darwin" / "airwindows-inspired" / PACKAGE_LABEL

    out_dir.mkdir(parents=True, exist_ok=True)
    rel_dir.mkdir(parents=True, exist_ok=True)

    reports.run(out_dir)

    src_zip = out_dir / SRC_ZIP_NAME
    if not src_zip.exists():
        raise FileNotFoundError(f"generated zip missing: {src_zip}")

    shutil.copy(src_zip, rel_dir / ZIP_NAME)

    with zipfile.ZipFile(src_zip) as archive:
        filters = {name: archive.read(name) for name in archive.namelist() if name.endswith(".flt")}
    for file_name, contents in filters.items():
        (rel_dir / file_name).write_bytes(contents)

    for name in ("validation-report.md", "parameter-sweep.md", "runtime-response.md",
                 "multirate-report.md", "multirate-runtime.csv"):
        src = out_dir / name
        if src.exists():
            shutil.copy(src, rel_dir / name)

    _write_licenses(rel_dir)
    _write_readme(rel_dir, filters)

    sums = []
    for path in sorted(rel_dir.iterdir()):
        if path.is_file():
            sums.append(f"{sha256_of(path)}  {path.name}")
    (rel_dir / "SHA256SUMS").write_text("\n".join(sums) + "\n", encoding="utf-8")
    print(f"[C9] release written to {rel_dir}")
    return rel_dir


def _write_licenses(rel_dir: Path) -> None:
    (rel_dir / "LICENSES.md").write_text(
        "# Licenses\n\n"
        "- This archive and its generator sources are licensed GPL-3.0-or-later "
        "(see repository `LICENSE`).\n"
        "- The five FIR designs are exact fixed-parameter renderings of Chris "
        "Johnson's Airwindows **Average**, **ToneSlant**, **PrimeFIR** and "
        "**SmoothEQ** DSP, GPL-3.0, ported from the reference C++ "
        "(`plugins/WinVST/{Average,ToneSlant,PrimeFIR,SmoothEQ}/`).\n"
        "- `reference_identity.flt` is a unit impulse; no third-party material.\n\n"
        "Render equations and line citations are in "
        "`tools/darwin_airwindows_pack/SOURCES.md`.\n",
        encoding="utf-8",
    )


def _write_readme(rel_dir: Path, filters: dict) -> None:
    rows = []
    for file_name in sorted(filters):
        path = rel_dir / file_name
        rows.append(
            f"| {file_name} | {path.stat().st_size} bytes | "
            f"`0x{core.crc32_int(filters[file_name]):08x}` | `{sha256_of(path)}` |"
        )
    (rel_dir / "README.md").write_text(
        "# airwindows-inspired Darwin bundle (v0.2.0-alpha.1)\n\n"
        "Five ready-to-ship FIR filters for RootlessJamesDSP's Darwin pipeline. "
        "The archive is the exact `.flt` set the app loads (256 signed int32 "
        "little-endian coefficients per filter) plus `filter.json`.\n\n"
        "## Filters\n\n| file | size | CRC32 | SHA-256 |\n|---|---|---|---|\n"
        + "\n".join(rows)
        + "\n\n## Notes\n\n"
        "- Gentle Average: Airwindows Average, A=1/9, B=0.25 (two-tap blend "
        "[0.875, 0.125]). Warm Slant: ToneSlant, A=0.35, B=0.425 "
        "(applySlant -0.15). Clarity Brick: PrimeFIR, A=0.9, B=1.0 "
        "(linear-phase windowed-sinc high-cut; exact non-prime render). "
        "Smooth Tilt: SmoothEQ, treble=0.8, mid=1.0, bass=1.0, D=0.87, E=0.88 "
        "(smooth extended tilt). Reference: unit impulse.\n"
        "- `runtime-response.md` documents the exact post-Darwin (256->133 remap, "
        "headroom-applied) 48 kHz response; `multirate-report.md` covers the six "
        "sample rates; `parameter-sweep.md` records the selection.\n"
        "- Reproducible: `python -m darwin_pack.ship` reproduces this folder "
        "byte-for-byte (zip is rebuilt deterministically).\n",
        encoding="utf-8",
    )


if __name__ == "__main__":
    repo_root = Path(__file__).resolve().parents[3]
    build(repo_root)