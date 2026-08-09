# Darwin sample-rate-correct processing design

Design date: 2026-07-23

## Decision

Prepare a phase-preserving, base-rate FIR outside the real-time callback whose
response approximates

`H_target(exp(jω)) = H_source(exp(jω/2))`.

Load that prepared mono FIR into the existing native JamesDSP convolver. Keep
the Android route rate unchanged. Keep the separate Darwin engine, harmonic
stage, filter handoff, and single final limiter architecture.

The production transform uses 133 taps for non-identity filters. It adds about
two base-rate samples, adjusted by at most half a sample to make the desired
response real and continuous at route Nyquist. A normalized impulse at tap zero
is retained as a one-tap identity with no added delay.

The package has no authoritative sample-rate metadata. The 2x interpretation
remains an engineering inference supported by coefficient structure and
measured response.

## Gain model

Four gain concepts remain separate:

1. **Package/DC convention.** The signed-Q31 taps are divided by their
   compensated raw sum. This preserves existing software behavior and makes the
   public `NOS non-filter` profile a unity impulse. Raw package sums are retained
   in analysis results but are not treated as output-level commands because
   they vary from about -6.5 dB to 0 dB without metadata explaining why.
2. **Remap truncation correction.** After time compression and finite
   truncation, the prepared FIR is divided by its own sum. Across the supplied
   package this correction is at most about 0.036 dB. It corrects only numerical
   DC error introduced by finite approximation.
3. **Automatic FIR/harmonic headroom.** The existing optional 1 dB margin is
   calculated from the final prepared FIR response, then multiplied by the
   separately documented harmonic headroom factor.
4. **User output level and limiting.** User post-gain remains at the final
   engine. The configured true-peak limiter remains exactly once at the end.

No interpolation gain, headroom, user gain, or limiter threshold is hidden
inside one normalization factor.

## Candidate A: current direct convolution

The current path uses the DC-normalized 256 taps directly at the processing
rate:

`y[n] = Σ h[k] x[n-k]`.

At 48 kHz it reproduces the reported -3 dB points:

| Profile | Direct -3 dB |
|---|---:|
| Fast Normal | 11,279.9 Hz |
| Fast Late | 11,933.0 Hz |
| Slow Early | 11,047.0 Hz |
| Slow Late | 11,700.2 Hz |
| NOS first-order interpolation | 8,723.3 Hz |
| Darwin Ultra | 8,725.1 Hz |

This candidate is rejected as the production default because it applies the
source response over the wrong normalized-frequency interval.

## Candidate B: explicit 2x reference

The correctness reference is genuinely safe to decimate:

1. insert one zero after each base-rate sample;
2. apply interpolation gain 2;
3. convolve with Darwin `h` at 2Fs;
4. apply an 8,193-tap Kaiser anti-alias FIR (`β = 12`, cutoff at one-half of
   2Fs Nyquist);
5. select decimation phase `p`;
6. downsample by 2.

The deliberately long reference decimator is effectively unity through 0.99
route Nyquist and suppresses the image before decimation. It has a 4,096-sample
delay at 2Fs, or 2,048 base-rate samples. Phase zero is selected because it
retains the original even-sample alignment and makes that reference delay an
integer number of base-rate samples. Phase one is also measured; it has a
2,047.5-sample base-rate delay.

The 8,193-tap filter and approximately 42.67 ms delay at 48 kHz are intentional
reference-model choices, not a production proposal. Their purpose is to make
anti-alias error negligible while testing the inferred Darwin response.

A second diagnostic omits the anti-alias stage. Its collapsed branches are
`2h[2r+p]`. This literal branch explains why phase zero appears sufficient for
strong conventional reconstruction filters, but it is not called a safe
downsampler: the first-order and zero-order profiles leave large image terms.

If nonlinear processing is inserted at 2Fs, it must remain before the
anti-alias stage. The production path does not insert a nonlinear stage between
interpolation and decimation: the existing harmonic stage remains independent
and before the Darwin convolver.

## Candidate C: collapsed safe multirate equivalent

Let `a` be the reference anti-alias impulse and:

`q = 2 (h * a)`.

The exact base-rate equivalent of Candidate B is:

`g_p[r] = q[2r+p]`.

Both phases produce 4,224-tap base-rate impulses. On deterministic random
signals, explicit Candidate B and collapsed Candidate C differ by no more than
`1.34e-15`. Against the delayed complex target over 0–0.99 route Nyquist,
Candidate C's worst magnitude error across every public and hidden package
filter is `4.39e-6 dB`.

Candidate C is mathematically preferred but rejected for production because
its 4,224 taps and 2,048-sample delay exist only to approximate an ideal
brick-wall decimator. A shorter practical decimator either retains alias energy
or begins attenuating the package's intended upper-band transitions. The
selected complex remap achieves the relevant base-rate response directly,
without constructing and then collapsing a deliberately expensive 2x chain.

## Candidate D: selected complex-response remap

The infinite impulse associated with the desired complex response is:

`g∞[m] = Σ h[n] sinc(m - d - n/2)`.

This follows from inverse-transforming `H(exp(jω/2))`; it preserves source
magnitude and complex phase rather than designing from magnitude alone.

An arbitrary half-rate mapping can be discontinuous where `-π` and `π` meet.
For a real causal FIR, the response at Nyquist must be real. The selected delay
is:

`d = 2 + wrap(arg(H_source(exp(jπ/2))) / π)`,

where `wrap()` returns `(-0.5, 0.5]`. This makes
`H_source(exp(jπ/2)) exp(-jπd)` real, sharply reducing truncation error. If the
half-Nyquist response is below -120 dB, its phase is ignored and the fractional
term is zero.

The implementation evaluates the sinc equation directly in double precision,
keeps causal output samples 0–132, corrects the small truncated DC error, checks
finiteness, and converts once to float. No FFT plan, resampler, or third-party
runtime dependency is added.

Measured over 0–0.99 route Nyquist for every public and hidden filter:

- worst maximum magnitude error: `0.3500 dB`;
- RMS phase error: below `0.4622 degrees`;
- remapped public -3 dB points at 48 kHz remain near the inferred targets;
- the normalized `NOS non-filter` is emitted as exact one-tap identity;
- left and right receive the same prepared mono coefficients.

The worst magnitude error occurs in the extreme upper transition, and RMS
magnitude error is at most `0.0691 dB`. The first-order profile is the
latency/error worst case: its -3 dB point is 17.273 kHz rather than the ideal
17.447 kHz because only about 2.5 samples of causal delay are added. Increasing
delay and tap count reduces that error, but moves the result away from the
package's intended half-rate physical latency.

The complex remap is selected because it is the practical approximation to the
safe Candidate C: 133 taps versus 4,224, roughly 1.38 ms versus 44.0 ms for a
linear-phase profile at 48 kHz, and no 2x runtime buffers. Of the safe
reference's delay, 42.67 ms comes from its anti-alias stage.

## Route-rate handling

The transform is normalized-frequency based and is prepared once per filter
selection, not once per sample. The same coefficients therefore scale with the
actual route:

| Route | Fast Normal target -3 dB | Darwin Ultra target -3 dB |
|---:|---:|---:|
| 44.1 kHz | about 20.73 kHz | about 16.03 kHz |
| 48 kHz | about 22.56 kHz | about 17.45 kHz |
| 88.2 kHz | about 41.45 kHz | about 32.07 kHz |
| 96 kHz | about 45.12 kHz | about 34.90 kHz |

Rootless processing must use the actual route rate directly at 44.1, 48, 88.2,
and 96 kHz. JamesDSP's legacy whole-engine ASRC would otherwise fold 88.2/96
kHz routes back to 44.1/48 kHz and defeat normalized-frequency consistency.
The design therefore adds a direct-rate mode used only by local rootless
engines; existing root/AudioEffect behavior retains the legacy ASRC.

`AudioRecord` and `AudioTrack` remain at the reported Android route rate. No
route is forced to 2Fs for Darwin.

## Latency

The existing FFT convolver adds no block latency beyond the loaded impulse.
The selected remap approximately halves source physical delay, plus its small
causality delay:

- 255/256-tap linear-phase profiles: 127.5 source samples become 66 base-rate
  samples; at 48 kHz, 2.656 ms becomes 1.375 ms;
- Darwin Ultra: about 109.47 samples become about 56.69 samples; at 48 kHz,
  about 2.281 ms becomes about 1.181 ms;
- minimum-delay profiles remain below about 7.1 base-rate samples
  (0.15 ms at 48 kHz);
- `NOS non-filter` remains zero-delay identity;
- the hidden late-aligned first-order file remains near 129 samples and stays
  hidden from the UI.

The final limiter independently adds approximately 1 ms lookahead. Its buffer
is extended to retain that duration through 96 kHz. Filter fades mute the end
of the old block and head of the new block; they do not add steady-state delay.
Harmonic-stage delay is measured and reported separately when enabled.

## Real-time and resource cost

- ZIP parsing, Q31 conversion, sinc remapping, response scanning, convolver
  construction, and coefficient loading occur on the existing IO preparation
  path.
- Runtime remains one native mono FIR applied independently to stereo.
- Prepared coefficient input uses at most 133 taps rather than 256. At common
  FFT-convolver block sizes both may occupy the same partition count; no CPU or
  native-heap reduction is claimed without a device benchmark.
- For the benchmarked 128-frame-and-larger configurations, the native
  partition heuristic sees two short partitions at 128 frames and one at 256
  frames or larger for both 133 and 256 taps. The structural same-rate FIR CPU
  estimate is therefore approximately unchanged, not 48% faster; only a device
  run can quantify scheduler, cache, and harmonic-stage effects.
- No 2x audio arrays, per-block allocations, per-sample allocations, or
  additional runtime resampler are introduced.
- The raw coefficient payload decreases from 1,024 to 532 bytes. Actual native
  FFT storage is partition-dependent. The limiter lookahead capacity increases
  by 32 samples per channel (256 bytes per engine).
- A prestarted handoff worker retires engines and starts preference resync away
  from the audio callback. Its fixed retirement array contains 256 references
  (about 1–2 KiB depending on pointer compression); its platform-dependent
  thread-stack reservation is not inferred and is part of the device benchmark.

## Preserved behavior

- standard convolver and Darwin remain mutually exclusive;
- the harmonic stage remains separate and before the Darwin FIR;
- at 44.1/48 kHz the harmonic stage retains its internal 2x oversampling;
- at 88.2/96 kHz the direct engine rate already supplies the higher processing
  bandwidth, so redundant whole-chain 2x processing is not added;
- LiveProg remains solely in the main engine with all four sections;
- float processing, PCM16 conversion, dither, MediaProjection lifecycle, and
  existing preference keys remain unchanged;
- the active output limiter remains exactly once at the final output.

## Developer A/B mode

A hidden preference, not present in the normal UI, selects the legacy direct
256-tap interpretation for measurement. The corrected interpretation is the
default. The prepared-coefficient cache identifier differs between modes so a
remote/native convolver cannot mistake one representation for the other.

For a debuggable build, edit the `dsp_darwin` SharedPreferences file with
Android Studio Device Explorer and set boolean `darwin_legacy_direct` to
`true`, then restart the rootless processing service. Remove the entry or set
it to `false` to return to corrected mode. This is intentionally absent from
the user-facing preference screen and from the public profile list.

## Rejected alternatives

- **Whole Android route at 2Fs:** rejected; it changes capture/playback routing
  and doubles unrelated work.
- **Whole Darwin engine at 2Fs:** rejected; the harmonic stage already owns its
  oversampling and the linear FIR can be prepared once.
- **Safe collapsed 2x reference:** rejected for production because its
  near-ideal decimator produces 4,224 taps and 2,048 samples of delay.
- **Literal collapsed branch without anti-aliasing:** rejected by first-order
  and near-Nyquist image error; it remains a diagnostic only.
- **Magnitude-only FIR design:** rejected because it discards minimum/mixed
  phase and latency.
- **Runtime FFT remapping or generic resampler dependency:** rejected because
  direct one-time sinc preparation is smaller and measured to be sufficient.
