# Darwin FIR Package - Validation Report

- Archive: `airwindows-inspired-darwin-v0.2.zip`
- Package version: v0.2
- Filters: 5
- Structural validation: PASS

Decode/normalize simulation mirrors `DarwinFilterPackage.read` (Kahan DC sum, `|sum| >= 0.01*sum|.|`, divide-by-sum) and `DarwinOversampling.headroomScale` (peak of |H(e^jw)| over 2048 bins).

| filter | DC sum | DC ratio | sum after norm | peak dB | headroom | added delay | group delay | CRC32 |
|---|---|---|---|---|---|---|---|---|
| reference_identity.flt | 1.000000 | 1.0000 | 1.000000 | 0.00 | 0.891 | 0.000 | 0.000 | 0x9bd87ff1 |
| gentle_average.flt | 1.142857 | 1.0000 | 1.000000 | 0.00 | 0.891 | 1.955 | 2.021 | 0x9948aaf3 |
| warm_slant.flt | 1.169870 | 1.0000 | 1.000000 | 0.00 | 0.891 | 1.998 | 2.886 | 0x2641b8ef |
| clarity_brick.flt | 2.465171 | 0.3900 | 1.000000 | 0.17 | 0.874 | 1.958 | 62.956 | 0xd5f21a1f |
| smooth_tilt.flt | 1.419652 | 0.9026 | 1.000000 | 0.00 | 0.891 | 1.865 | 2.018 | 0xa75e765e |

## Reference (Identity) (`reference_identity.flt`)

Single-unit impulse; the app short-circuits it to a one-tap [1f] convolver impulse (runtime.prepare_impulse identity branch). Validates the decode/normalize chain; constant-gain relative to bypass (1.0, or 0.8913 with autoHeadroom).

- Decoded DC sum: 1.00000000 (ratio 1.0000, pass: True)
- Sum after app normalization: 1.00000000
- Peak |H(e^jw)| of prepared impulse: 0.00 dB (app `headroomScale` = 0.891)
- Remap added delay: 0.000 samples; DC group delay: 0.000 samples
- File CRC32 (raw 1024 bytes): 0x9bd87ff1
- Response curves: `reference-response.png`

## Gentle Average (`gentle_average.flt`)

Exact Airwindows Average render, A=0.1111111111111111, B=0.25. Embedding dry/wet into the FIR: h[0] = B*f[0] + (1-B), h[k] = B*f[k]. May be updated by the parameter sweep (Phase C4).

- Decoded DC sum: 1.14285714 (ratio 1.0000, pass: True)
- Sum after app normalization: 1.00000000
- Peak |H(e^jw)| of prepared impulse: 0.00 dB (app `headroomScale` = 0.891)
- Remap added delay: 1.955 samples; DC group delay: 2.021 samples
- File CRC32 (raw 1024 bytes): 0x9948aaf3
- Response curves: `gentle_average-response.png`

## Warm Slant (`warm_slant.flt`)

Exact ToneSlant render A=0.35, B=0.425 (applySlant=-0.15, overallscale=35.65). Warm (treble-down) tilt; may be updated by the post-selection sweep.

- Decoded DC sum: 1.16987034 (ratio 1.0000, pass: True)
- Sum after app normalization: 1.00000000
- Peak |H(e^jw)| of prepared impulse: 0.00 dB (app `headroomScale` = 0.891)
- Remap added delay: 1.998 samples; DC group delay: 2.886 samples
- File CRC32 (raw 1024 bytes): 0x2641b8ef
- Response curves: `warm_slant-response.png`

## Clarity Brick (`clarity_brick.flt`)

Exact PrimeFIR render A=0.9, B=1.0 (non-prime windowed sinc; cutoff = A^2 * 11025 Hz). Linear-phase windowed-sinc high-cut; the app's DC normalization absorbs the constant gain factors. No dry/wet mixing in the source; kernel is the plugin's direct-form.

- Decoded DC sum: 2.46517081 (ratio 0.3900, pass: True)
- Sum after app normalization: 1.00000000
- Peak |H(e^jw)| of prepared impulse: 0.17 dB (app `headroomScale` = 0.874)
- Remap added delay: 1.958 samples; DC group delay: 62.956 samples
- File CRC32 (raw 1024 bytes): 0xd5f21a1f
- Response curves: `clarity_brick-response.png`

## Smooth Tilt (`smooth_tilt.flt`)

Exact SmoothEQ render treble=0.8, mid=1.0, bass=1.0, D=0.87, E=0.88. Smooth extended-band tilt (three Bessel lowpass banks built from the plugin's two crossover params); linear, passive, DC-real. Band-split + gain merge reproduced exactly.

- Decoded DC sum: 1.41965152 (ratio 0.9026, pass: True)
- Sum after app normalization: 1.00000000
- Peak |H(e^jw)| of prepared impulse: 0.00 dB (app `headroomScale` = 0.891)
- Remap added delay: 1.865 samples; DC group delay: 2.018 samples
- File CRC32 (raw 1024 bytes): 0xa75e765e
- Response curves: `smooth_tilt-response.png`
