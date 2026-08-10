# Airwindows-inspired Darwin FIR pack - generator

Builds `airwindows-inspired-darwin-v{core.VERSION}.zip`, a deterministic Darwin filter
package for [RootlessJamesDSP](https://github.com/ThePBone/RootlessJamesDSP)
containing five 256-tap FIR filters. Four are **exact fixed-parameter renderings**
of the (MIT-licensed) Airwindows processing equations; see `SOURCES.md` for the
line-by-line citations. The fifth (`reference_identity.flt`) is a unit impulse
with no third-party content.

| key | file | character |
|---|---|---|
| `reference` | `reference_identity.flt` | unit impulse; validates the decode/normalize chain and shortcuts to one tap |
| `gentle_average` | `gentle_average.flt` | Airwindows Average, **A=1/9, B=0.25** -> two-tap blend `[0.875, 0.125]` (gentle, monotonic, no notch) |
| `warm_slant` | `warm_slant.flt` | Airwindows ToneSlant, **A=0.35, B=0.425** (applySlant -0.15) -> flat warm shelf, 20 kHz around -1.4 dB |
| `clarity_brick` | `clarity_brick.flt` | Airwindows PrimeFIR, **A=0.9, B=1.0** (non-prime windowed-sinc, exact linear-phase high-cut) |
| `smooth_tilt` | `smooth_tilt.flt` | Airwindows SmoothEQ, **treble=0.8, mid=1.0, bass=1.0, D=0.87, E=0.88** (smooth extended tilt) |

## Contract (C1/C2)

`darwin_pack/runtime.py` is a line-searchable **port** of
`app/src/main/java/.../dsp/DarwinOversampling.kt` (constants, Kahan sums,
fractional-delay alignment, 256->133 remap, headroom, harmonics). Equivalence is
*cross-language verified*:

- Kotlin dumps deterministic JSON fixtures
  (`app/src/test/.../dsp/DarwinOversamplingParityDumpTest`, `-Dparity.dump=true`)
  for 5 vectors; committed under `app/src/test/resources/darwin-parity/`.
- `DarwinOversamplingParityTest` (Kotlin) and `tests/test_runtime_parity.py`
  (Python) both assert equality within float32/double tolerances.

## Pipeline & reports (C1-C9)

```pwsh
python -m darwin_pack.reports  out      # parameter-sweep, runtime-response, validation, multi-rate
python -m darwin_pack.ship              # packages/darwin/airwindows-inspired/v0.2.0-alpha.1/
```

Outputs:

- `out/parameter-sweep.md`   - full A/B grids (selection rationale, vetoes)
- `out/runtime-response.md`  - pre/headroom 48 kHz post-Darwin probes per filter
- `out/multirate-report.md`  + `multirate-runtime.csv` - 44.1k/48k/88.2k/96k/176.4k/192k
- `out/validation-report.md` - structural decode/DC/CRC checks
- `out/SHA256SUMS`, and a `plots/` folder (matplotlib, git-ignored with `out/`)

The shipped snapshot (deterministic zip + selected `.flt` + reports + SHA256SUMS
+ `README.md` + `LICENSES.md`) lands in `packages/darwin/airwindows-inspired/v0.2.0-alpha.1/`.

## Tests

```pwsh
python -m pytest tests -q          # 36+ tests
# Kotlin: :app:testRootlessFullDebugUnitTest  (47 tests, incl. 3 parity suites)
```

## Layout

- `darwin_pack/core.py`        - int32 encode/decode, app-decode simulation, package I/O
- `darwin_pack/designs.py`     - the five designs (four exact Airwindows renderings + reference)
- `darwin_pack/runtime.py`     - verbaPort of DarwinOversampling.kt (C1)
- `darwin_pack/pipeline.py`    - staged analysis pipeline mirroring the app read path
- `darwin_pack/analyze.py`     - frequency/phase/group-delay/step helpers
- `darwin_pack/sweep.py`       - C3/C4 A/B parameter sweeps + scoring
- `darwin_pack/multirate.py`   - C5 six-rate response analysis + plots
- `darwin_pack/package.py`     - zip assembly + structural validation
- `darwin_pack/generate.py`    - zip + validation report
- `darwin_pack/reports.py`     - parameter-sweep + runtime-response report generator
- `darwin_pack/ship.py`        - C9 release packaging under `packages/...`
- `tests/`                     - contract/response/parity/multirate/final-filter tests
- `SOURCES.md`                 - Airwindows (MIT) attribution + exact source references