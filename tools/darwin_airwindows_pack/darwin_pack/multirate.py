"""Phase C5: multi-rate response analysis of the post-Darwin runtime coefficients.

Runs the full runtime pipeline (decode -> runtime.prepare_impulse -> headroom)
for every design in ``all_designs()`` and evaluates the resulting FIR at the six
app sample rates (44.1k, 48k, 88.2k, 96k, 176.4k, 192k). Writes:

    <out_dir>/multirate-report.md       annotated markdown report
    <out_dir>/multirate-runtime.csv     probe-by-probe table per rate/design
    <out_dir>/plots/<key>-magnitude.png         per-filter magnitude overlay
    <out_dir>/plots/<key>-phase-group.png       phase + group-delay overlay
    <out_dir>/plots/<key>-impulse-step.png      impulse + step response
"""

from __future__ import annotations

import math
import sys
from pathlib import Path

from .analyze import frequency_response
from .designs import all_designs
from .pipeline import max_gain_db, response_db, run_pipeline

RATES = [44100, 48000, 88200, 96000, 176400, 192000]


def _probes_for(rate: float) -> list[tuple[str, float]]:
    nyquist = rate / 2.0
    probes = [("20 Hz", 20.0), ("1 kHz", 1000.0), ("10 kHz", 10000.0),
              ("0.25 fs", 0.25 * rate), ("0.49 fs", 0.49 * rate), ("nyquist", nyquist)]
    return [(label, freq) for label, freq in probes if freq <= 0.98 * nyquist and freq > 0]


def analyze_design(design) -> dict:
    stages = run_pipeline(design.taps, harmonic_percent=0.0, auto_headroom=True, key=design.key)
    final = stages.final_coefficients
    peak_db, peak_norm = max_gain_db(final, bins=16384)
    rows = []
    for rate in RATES:
        row = {"rate": rate, "nyquist": rate / 2.0}
        for label, freq in _probes_for(rate):
            row[label] = response_db(final, freq, rate)
        rows.append(row)
    return {
        "design": design,
        "final": final,
        "peak_db": peak_db,
        "peak_norm": peak_norm,
        "headroom_scale": stages.headroom_scale,
        "added_delay": stages.added_delay,
        "dc_group_delay": stages.dc_group_delay,
        "rows": rows,
    }


def run(out_dir: Path) -> None:
    out_dir.mkdir(parents=True, exist_ok=True)
    results = [analyze_design(d) for d in all_designs()]

    _write_markdown(results, out_dir / "multirate-report.md")
    _write_csv(results, out_dir / "multirate-runtime.csv")

    plot_dir = out_dir / "plots"
    plot_dir.mkdir(parents=True, exist_ok=True)
    _plots(results, plot_dir)
    print(f"[C5] report/tables/plots written under {out_dir}")


def _table_header(result) -> list[str]:
    labels = [label for label, _ in _probes_for(result["rows"][0]["rate"])]
    return ["rate (Hz)"] + [
        label if label != "nyquist" else f"nyq {int(result['rows'][0]['nyquist'])} Hz"
        for label in labels
    ]


def _table_lines(result):
    header = _table_header(result)
    labels = [label for label, _ in _probes_for(result["rows"][0]["rate"])]
    lines = ["| " + " | ".join(header) + " |",
             "|" + " --- |" * len(header)]
    for row in result["rows"]:
        cells = [str(row["rate"])]
        for label in labels:
            value = row.get(label)
            cells.append(f"{value:+.3f}" if value is not None else "-")
        lines.append("| " + " | ".join(cells) + " |")
    return lines


def _write_markdown(results, path) -> None:
    lines = [
        "# Multi-rate post-Darwin runtime analysis (C5)",
        "",
        "Inputs are the final float32 filters produced by the exact runtime port",
        "(decode -> 256-to-133 remap / DC-normalize -> auto headroom). Sample-rate",
        "independence means the same taps are evaluated at every rate; physical",
        "frequencies cross their Nyquist band accordingly (group delay shared).",
        "",
    ]
    for result in results:
        design = result["design"]
        lines += [
            f"## {design.title} ({design.key})",
            "",
            f"- params: {design.params}; source: `{design.source}`",
            f"- final taps: {len(result['final'])}",
            f"- headroom_scale: {result['headroom_scale']:.6f} "
            f"(added {20 * math.log10(result['headroom_scale'] or 1.0):+.3f} dB)",
            f"- added delay (fractional): {result['added_delay']:.6f} samples; "
            f"DC group delay: {result['dc_group_delay']:.6f} samples",
            f"- max |H| on final taps (16384-bin scan): {result['peak_db']:+.4f} dB "
            f"at x={result['peak_norm']:.5f} (π-normalized)",
            "",
        ]
        lines += _table_lines(result)
        lines.append("")

    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_text("\n".join(lines) + "\n", encoding="utf-8")


def _write_csv(results, path) -> None:
    import csv

    with path.open("w", newline="", encoding="utf-8") as fh:
        writer = csv.writer(fh)
        writer.writerow(["design", "rate", "probe", "db"])
        for result in results:
            for row in result["rows"]:
                for label, freq in _probes_for(row["rate"]):
                    value = row.get(label)
                    if value is not None:
                        writer.writerow([result["design"].key, row["rate"], label, f"{value:.6f}"])


def _plots(results, plot_dir):
    try:
        import matplotlib

        matplotlib.use("Agg")
        import matplotlib.pyplot as plt
        import numpy as np
    except Exception as exc:
        print(f"[C5] plotting disabled: {exc}")
        return

    for result in results:
        design, final = result["design"], result["final"]
        try:
            fig, axes = plt.subplots(2, 2, figsize=(12, 8))
            for rate in RATES:
                nyquist = rate / 2.0
                freqs, mags, phases, group = frequency_response(final, 2048)
                hz = [w * nyquist / math.pi for w in freqs]
                db = [20 * math.log10(m) if m > 0 else float("-inf") for m in mags]
                axes[0][0].loglog(hz, db, label=str(rate))
                axes[0][1].semilogx(hz, phases, label=str(rate))
                axes[1][0].semilogx(hz, group, label=str(rate))
            for ax in (axes[0][0], axes[0][1], axes[1][0]):
                ax.set_xlim(20, max(RATES) / 2)
                ax.grid(True, which="both", alpha=0.3)
                ax.legend(fontsize=7, ncol=3)
            axes[0][0].set_ylabel("level (dB)"); axes[0][0].set_title("magnitude per sample rate")
            axes[0][1].set_title("phase (rad)")
            axes[1][0].set_title("group delay (samples)")
            fig.tight_layout()
            fig.savefig(plot_dir / f"{design.key}-magnitude.png", dpi=110)
            plt.close(fig)

            fig, axes = plt.subplots(2, 1, figsize=(11, 6))
            axes[0].stem(range(len(final)), [float(v) for v in final], basefmt=" ")
            axes[0].set_title(f"{design.key} — post-Darwin impulse ({len(final)} taps)")
            step = np.cumsum(final)
            axes[1].plot(step, drawstyle="steps-post")
            axes[1].set_title("step response (causal)")
            fig.tight_layout()
            fig.savefig(plot_dir / f"{design.key}-impulse-step.png", dpi=110)
            plt.close(fig)
        except Exception as exc:
            print(f"[C5] plot failed for {design.key}: {exc}")
            plt.close("all")


if __name__ == "__main__":
    out = Path(sys.argv[1]) if len(sys.argv) > 1 else Path("out")
    run(out)