"""Generate the Airwindows-inspired Darwin pack + validation report.

Usage:
    python -m darwin_pack.generate [out_dir]

Writes:
    <out_dir>/airwindows-inspired-darwin-v{core.VERSION}.zip
    <out_dir>/validation-report.md  (plus per-filter PNG curves when matplotlib
                                     and numpy are available)
"""

from __future__ import annotations

import sys
from pathlib import Path

from . import core, package
from .analyze import frequency_response, step_response
from .designs import all_designs, quantize_to_int32

ZIP_NAME = f"airwindows-inspired-darwin-v{core.VERSION}.zip"
REPORT_NAME = "validation-report.md"


def _int32_and_raw(design):
    int32_values, _ = quantize_to_int32(design)
    return int32_values, core.encode_int32(int32_values)


def _metrics_for(design, int32_values, raw):
    normalized, dc_sum, magnitude, dc_ok = core.simulate_app_decode(int32_values)
    prepared, added_delay, dc_delay = core.prepare_impulse_report(normalized)
    peak = max(core.response_magnitudes(prepared))
    scale = min(1.0, core.HEADROOM_LIN / peak)
    freqs, mags, phases, group = frequency_response(normalized)
    return {
        "title": design.title,
        "file_name": design.file_name,
        "description": design.description,
        "dc_sum": dc_sum,
        "magnitude": magnitude,
        "dc_ratio": abs(dc_sum) / magnitude if magnitude else 0.0,
        "dc_ok": dc_ok,
        "sum_after_normalize": sum(normalized),
        "peak_response_db": 20.0 * math_log10(peak) if peak > 0 else float("-inf"),
        "headroom_scale": scale,
        "added_delay_samples": added_delay,
        "dc_group_delay_samples": dc_delay,
        "crc32": f"0x{core.crc32_int(raw):08x}",
        "max_gain_db": 20.0 * math_log10(peak) if peak > 0 else float("-inf"),
    }


def math_log10(value):
    import math

    return math.log10(value)


def _plot(design, normalized, out_dir):
    try:
        import matplotlib

        matplotlib.use("Agg")
        import matplotlib.pyplot as plt  # type: ignore
        import numpy as np  # type: ignore
    except Exception as exc:
        print(f"  [plot] skipped for {design.file_name}: {exc}")
        return None

    freqs, mags, phases, group = frequency_response(normalized)
    steps = step_response(normalized)
    fig, axes = plt.subplots(2, 2, figsize=(11, 7))
    x = np.array(freqs) / np.pi
    axes[0, 0].plot(x, 20.0 * np.log10(np.maximum(mags, 1e-12)))
    axes[0, 0].set_title(f"{design.title} - magnitude")
    axes[0, 0].set_xlabel("normalized frequency (x pi)")
    axes[0, 0].set_ylabel("dB")
    axes[0, 1].plot(x, np.array(phases))
    axes[0, 1].set_title("phase")
    axes[0, 1].set_xlabel("normalized frequency (x pi)")
    axes[0, 1].set_ylabel("rad")
    axes[1, 0].plot(x, np.array(group))
    axes[1, 0].set_title("group delay")
    axes[1, 0].set_xlabel("normalized frequency (x pi)")
    axes[1, 0].set_ylabel("samples")
    axes[1, 1].plot(np.arange(len(steps)), steps)
    axes[1, 1].set_title("step response")
    axes[1, 1].set_xlabel("sample")
    fig.tight_layout()
    out_path = out_dir / f"{design.key}-response.png"
    fig.savefig(out_path, dpi=110)
    plt.close(fig)
    return out_path


def run(out_dir: Path) -> None:
    out_dir = Path(out_dir)
    out_dir.mkdir(parents=True, exist_ok=True)

    designs = all_designs()
    zip_path = package.assemble(designs, out_dir / ZIP_NAME)
    validation = package.validate(zip_path)

    sections = [
        "# Darwin FIR Package - Validation Report",
        "",
        f"- Archive: `{zip_path.name}`",
        f"- Package version: v{core.VERSION}",
        f"- Filters: {len(designs)}",
        f"- Structural validation: {'PASS' if validation['ok'] else 'FAIL'}",
        "",
        "Decode/normalize simulation mirrors `DarwinFilterPackage.read` "
        "(Kahan DC sum, `|sum| >= 0.01*sum|.|`, divide-by-sum) and "
        "`DarwinOversampling.headroomScale` (peak of |H(e^jw)| over 2048 bins).",
        "",
        "| filter | DC sum | DC ratio | sum after norm | peak dB | headroom |"
        " added delay | group delay | CRC32 |",
        "|---|---|---|---|---|---|---|---|---|",
    ]
    for design in designs:
        metric = _metrics_for(design, * _int32_and_raw(design))
        sections.append(
            f"| {design.file_name} | {metric['dc_sum']:.6f} | "
            f"{metric['dc_ratio']:.4f} | {metric['sum_after_normalize']:.6f} | "
            f"{metric['peak_response_db']:.2f} | "
            f"{metric['headroom_scale']:.3f} | "
            f"{metric['added_delay_samples']:.3f} | "
            f"{metric['dc_group_delay_samples']:.3f} | "
            f"{metric['crc32']} |"
        )

    sections.append("")
    for design in designs:
        int32_values, raw = _int32_and_raw(design)
        metric = _metrics_for(design, int32_values, raw)
        sections.append(f"## {design.title} (`{design.file_name}`)")
        sections.append("")
        sections.append(design.description)
        sections.append("")
        sections.append(
            f"- Decoded DC sum: {metric['dc_sum']:.8f} (ratio {metric['dc_ratio']:.4f}, "
            f"pass: {metric['dc_ok']})"
        )
        sections.append(f"- Sum after app normalization: {metric['sum_after_normalize']:.8f}")
        sections.append(
            f"- Peak |H(e^jw)| of prepared impulse: {metric['peak_response_db']:.2f} dB "
            f"(app `headroomScale` = {metric['headroom_scale']:.3f})"
        )
        sections.append(
            f"- Remap added delay: {metric['added_delay_samples']:.3f} samples; "
            f"DC group delay: {metric['dc_group_delay_samples']:.3f} samples"
        )
        sections.append(f"- File CRC32 (raw 1024 bytes): {metric['crc32']}")
        plot_path = _plot(design, core.simulate_app_decode(int32_values)[0], out_dir)
        if plot_path:
            sections.append(f"- Response curves: `{plot_path.name}`")
        sections.append("")

    (out_dir / REPORT_NAME).write_text("\n".join(sections), encoding="utf-8")
    print(f"Wrote {zip_path}")
    print(f"Wrote {out_dir / REPORT_NAME}")


def main() -> int:
    out_dir = sys.argv[1] if len(sys.argv) > 1 else "."
    run(Path(out_dir))
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
