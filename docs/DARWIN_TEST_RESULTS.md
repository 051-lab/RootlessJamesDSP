# Darwin sample-rate test results

Test date: 2026-07-23

## Scope and provenance

- Package:
  `C:\Users\soloa\Documents\RootlessJamesdsp\Darwin_v2 (forward direction).zip`
- Package SHA-256:
  `df4b66dbbdb2d9c5b325aa0d76da0dba5cc3b4146417b7ac68f3043048beff3b`
- Public manifest profiles: 11
- Hidden `.flt` files analyzed: `10_oZero_hold.flt`,
  `11_oOne_interp0.flt`
- Decode: 256 little-endian signed-Q31 values, exactly 1,024 bytes, divided by
  `2^31`, matching the Android loader
- Analysis grid: 131,073 points from DC through Nyquist

The ZIP and decoded coefficients are not committed. Derived output is under the
ignored `build/darwin_analysis/` directory.

## Hypothesis result

The predicted 2x frequency scaling is numerically confirmed. The conclusion
that this scaling reflects vendor intent remains an engineering inference, not
vendor-authored metadata.

The exact existing DC-normalized direct model reproduces the reported 48 kHz
cutoffs. Evaluating the same complex response at half normalized frequency
moves them to the proposed upper-band targets:

| Profile | Legacy direct -3 dB | Ideal `H(exp(jω/2))` | Production |
|---|---:|---:|---:|
| Fast Normal | 11,279.90 Hz | 22,559.81 Hz | 22,559.49 Hz |
| Fast Late | 11,932.98 Hz | 23,865.97 Hz | 23,889.85 Hz |
| Slow Early | 11,046.97 Hz | 22,093.95 Hz | 22,109.18 Hz |
| Slow Late | 11,700.19 Hz | 23,400.38 Hz | 23,353.29 Hz |
| NOS first-order | 8,723.27 Hz | 17,446.54 Hz | 17,272.80 Hz |
| Darwin Ultra | 8,725.11 Hz | 17,450.23 Hz | 17,454.04 Hz |

The first-order difference is the known low-delay finite-FIR approximation
limit. It is 173.74 Hz, or 1.00%, below the ideal target.

## Supported route rates

The production transform is normalized-frequency based. Measured -3 dB
locations scale with the actual rootless route:

| Profile | 44.1 kHz | 48 kHz | 88.2 kHz | 96 kHz |
|---|---:|---:|---:|---:|
| Fast Normal | 20,726.53 | 22,559.49 | 41,453.07 | 45,118.98 |
| Fast Late | 21,948.80 | 23,889.85 | 43,897.60 | 47,779.70 |
| Slow Early | 20,312.81 | 22,109.18 | 40,625.62 | 44,218.37 |
| Slow Late | 21,455.83 | 23,353.29 | 42,911.66 | 46,706.57 |
| NOS first-order | 15,869.38 | 17,272.80 | 31,738.77 | 34,545.60 |
| Darwin Ultra | 16,035.90 | 17,454.04 | 32,071.81 | 34,908.09 |

Values are Hz. `NOS non-filter` is an exact one-tap identity after the
application's documented DC normalization.

## Candidate equivalence and error

| Candidate | Worst magnitude error | Worst RMS magnitude error | Worst RMS phase error |
|---|---:|---:|---:|
| Safe explicit 2x vs collapsed phase 0 | max sample error `1.34e-15` | — | — |
| Safe collapsed phase 0 vs target | `4.32e-6 dB` | `3.05e-7 dB` | `9.94e-7 deg` |
| Safe collapsed phase 1 vs target | `4.39e-6 dB` | `3.23e-7 dB` | `9.94e-7 deg` |
| Production 133-tap remap vs target | `0.3500 dB` | `0.0691 dB` | `0.4622 deg` |
| Literal phase 0 without anti-alias | `30.19 dB` | `6.43 dB` | `25.72 deg` |

Errors are measured over 0–0.99 route Nyquist and exclude target bins below
-80 dB. Literal phase 1 produces silence for the normalized tap-zero identity,
which proves it is not a viable forward-direction branch.

The safe reference's 8,193-tap anti-alias stage collapses to 4,224 taps and
adds 2,048 base-rate samples of delay. It is a correctness oracle, not a
runtime design.

## Gain and headroom

Measured raw sums:

- eight conventional profiles: `0.89125091` to `0.89125098`, or -1.000 dB;
- hidden zero-order hold: `0.70794576`, or -3.000 dB;
- public and hidden first-order profiles: `1.0`, or 0 dB;
- `NOS non-filter`: `0.47315127`, or -6.500 dB;
- Darwin Ultra: `0.99999999`, approximately 0 dB.

There is no package metadata identifying these values as interpolation gain,
DAC headroom, or a software output-level command. Production therefore retains
the existing application compatibility rule: divide by the compensated raw
sum. The exact `NOS non-filter` result is unity.

Finite remap truncation changes DC by at most 0.0358 dB before the dedicated
remap DC correction. Automatic headroom is then computed from the final
prepared response. With harmonic enhancement disabled, the supplied profiles
receive between 1.0000 and 1.0615 dB of optional FIR headroom. Full harmonic
amount independently adds up to 1.5836 dB of nonlinear headroom. User
post-gain and the limiter threshold remain separate.

## Latency

| Profile class | Legacy FIR at 48 kHz | Ideal half-rate | Production FIR | Production FIR + limiter |
|---|---:|---:|---:|---:|
| Linear phase | 127.5 samples / 2.6563 ms | 63.75 / 1.3281 ms | 66.0 / 1.3750 ms | about 2.3750 ms |
| Darwin Ultra | 109.4714 / 2.2807 ms | 54.7357 / 1.1403 ms | 56.6863 / 1.1810 ms | about 2.1810 ms |
| Minimum-delay profiles | 6.586–7.789 / 0.137–0.162 ms | 3.293–3.894 / 0.069–0.081 ms | 5.465–6.131 / 0.114–0.128 ms | about 1.114–1.128 ms |
| NOS non-filter | 0 / 0 ms | 0 / 0 ms | 0 / 0 ms | about 1.0 ms |

The limiter delay is exactly its rounded 1 ms lookahead: 44, 48, 88, or 96
samples at the four supported rates. The native FFT convolver does not add a
block of algorithmic latency beyond its impulse.

The harmonic stage is an IIR crossover/nonlinearity with frequency-dependent
phase, not a fixed sample delay. At 44.1/48 kHz it includes its existing 2x IIR
oversampling; at 88.2/96 kHz it runs directly at route rate. Its phase delay is
not included in the fixed figures above and requires device signal measurement
when enabled.

## Objective offline validation

- Signals: impulse, logarithmic sweep, multitone, white noise, pink noise,
  997 Hz sine, 0.49-Nyquist sine, correlated stereo, and opposed stereo.
- Inter-channel error: exactly 0 for every generated case.
- Maximum absolute production/reference DC-offset error: `1.74e-17`.
- Passband ripple, defined from DC through 80% of the first -1 dB edge, is at
  most `0.0468 dB` for the eight conventional profiles. The deliberately broad
  first-order and Ultra rolloffs measure `0.6735 dB` and `0.6369 dB` under that
  same definition.
- Worst production/reference null: -28.76 dB on the near-Nyquist sine.
- Worst 997 Hz null: -56.65 dB.
- Worst sweep null: -48.51 dB.
- The identity profile nulls exactly.
- Deterministic filter switches (identity/Ultra in both directions,
  minimum/linear, active/disabled) have zero value and zero step at the handoff
  boundary. Maximum signal step is at or below -17.07 dBFS in this test.

The standalone nonlinearity diagnostic separates distortion from its folded
third harmonic. A base-rate `tanh` example measures -13.47 dBc alias; processing
at 2x followed by valid anti-alias decimation measures -73.71 dBc at all four
scaled route rates. This is a reference demonstration, not a measurement of
the JamesDSP tube stage.

## Automated and build verification

Completed successfully:

- `python tools/darwin_analysis/analyze.py ...`: 13 filters, all tables, signal
  reports, and 13 plots generated;
- `:app:testRootlessFullDebugUnitTest`: 42 tests, 0 failures, 0 skipped;
- `:app:compileRootlessFullDebugAndroidTestKotlin`;
- `:app:externalNativeBuildRootlessFullDebug`;
- `:app:lintRootlessFullDebug`: 0 errors, 181 pre-existing warnings, none in
  the changed Darwin files;
- `:app:assembleRootlessFullDebug`;
- `:app:assembleRootlessFullRelease`.

Native debug and release builds completed for arm64-v8a, armeabi-v7a, x86, and
x86_64.

Generated package fixtures cover a valid ZIP, missing manifest and filter,
short/long filter data, duplicate manifest references, duplicate ZIP entry
names, malformed JSON, unsafe paths, a zero or strongly canceling impulse, and
unexpected extra files. Every signed 32-bit bit pattern is a finite valid Q31
value after division by `2^31`; “non-finite Q31” has no distinct binary
representation, so post-normalization finiteness and degenerate-gain rejection
are the meaningful checks.

No ADB device or emulator was connected. Instrumented runtime tests and the
device benchmark matrix were compiled but not executed. Consequently, this
report does **not** claim Galaxy S10/S24 processing time, native allocation
count, maintenance-thread stack commitment, harmonic-stage phase delay, or
on-device switch-transient results. Structurally, the 133- and 256-tap FIRs
select the same native partition counts for the benchmark's 128-frame-and-larger
blocks, so the same-rate FIR CPU delta is estimated near 0%; this is not a
measured full-pipeline result.

## Build artifacts

- Debug universal APK:
  `app/build/outputs/apk/rootlessFull/debug/JamesDSP-v1.6.14-51-rootless-full-universal-debug.apk`
  (`70,330,720` bytes,
  SHA-256 `e470b8ac761fbfc6c77c0c67fa4a321bb4f67cc1a486c858fa02a303421bfb04`)
- Release-compatible unsigned universal APK:
  `app/build/outputs/apk/rootlessFull/release/JamesDSP-v1.6.14-51-rootless-full-universal-release-unsigned.apk`
  (`48,034,395` bytes,
  SHA-256 `774ed8bf5bd4ddfb3a57ce9e73d969e44bd44a3a6d20d65cac973abaefbf4cac`)

## Remaining uncertainty

- The ZIP provides no authoritative sample-rate, gain, or phase metadata.
- The 2x interpretation is strongly supported by structure and response but
  remains an engineering inference.
- Production intentionally accepts up to 0.3500 dB extreme-upper-band
  approximation error to avoid the reference design's 4,224 taps and 2,048
  samples of added delay.
- Human comparison against the intended HiBy hardware and on-device listening
  on Galaxy S10 and S24 Ultra remain required.
