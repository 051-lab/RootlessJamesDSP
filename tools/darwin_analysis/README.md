# Darwin analysis utility

This utility reads a local Darwin package without extracting or modifying it.
It mirrors the Android little-endian signed-Q31 decode and DC normalization,
then writes only derived metrics, response samples, plots, and reference-model
comparisons.

Required Python packages:

```text
numpy
scipy
matplotlib
```

Run from the repository root:

```powershell
python tools/darwin_analysis/analyze.py `
  --package "C:\path\to\Darwin_v2 (forward direction).zip" `
  --output build/darwin_analysis
```

The output directory is already excluded by the repository's `/build` ignore
rule. It contains:

- `analysis.json`: package metadata and per-filter measurements;
- `frequency_metrics.csv`: all route-rate, cutoff, passband-gain, and defined
  passband-ripple measurements;
- `candidate_errors.csv`: collapsed/remapped error against the 2x target;
- `responses/*.csv`: magnitude, wrapped and unwrapped phase, and group-delay
  samples;
- `plots/*.png`: per-filter comparisons;
- `signal_validation.csv`: deterministic objective-signal/null measurements;
- `nonlinear_alias_reference.csv`: base-rate versus safely decimated 2x
  nonlinearity reference.
- `filter_switch_validation.csv`: deterministic fade-boundary measurements for
  identity/Ultra, minimum/linear-phase, and active/bypass handoffs.

The tool never writes decoded taps or the proprietary ZIP into the repository.
