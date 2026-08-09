# Darwin sample-rate audit

Audit date: 2026-07-23

This is the required pre-change audit of the commits listed below. “Current”
in this document means the audited baseline, before the correction described in
`DARWIN_SAMPLE_RATE_DESIGN.md`.

## Scope and repository state

- RootlessJamesDSP: `99b98771ae0213471a8667bece40b871bff95507`
- JamesDSPManager submodule: `86ff781e418dfd287be05275b2e9b4b95fa573ec`
- RootlessJamesDSP starting branch: `master`
- JamesDSPManager starting branch: `feature/darwin-liveprog-audio-stability`
- `.gitmodules` requests the JamesDSPManager `extensions` branch. The checked-out
  submodule commit is one commit after `origin/extensions`.
- Analysis package:
  `C:\Users\soloa\Documents\RootlessJamesdsp\Darwin_v2 (forward direction).zip`
  (ignored by Git and not to be committed)

This document distinguishes source-code facts from measurements and inference.
The package contains no authoritative sample-rate metadata.

## Rootless signal path: source-code facts

1. `RootlessAudioProcessorService.determineSamplingRate()` reads
   `AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE`.
2. `RootlessAudioProcessorService.startRecording()` currently clamps that value
   to 44,100–48,000 Hz, then configures the main `JamesDspLocalEngine`,
   `AudioRecord`, and `AudioTrack` with the same rate. It does not currently
   expose an 88.2 or 96 kHz rootless route.
3. Both capture and playback are stereo. The callback removes an incomplete
   trailing stereo sample before processing.
4. Persistent short, float, output, and Darwin-output arrays are allocated once
   when the audio thread starts.
5. PCM16 input is decoded to float by `Pcm16Converter.decode()`. Float capture
   is already processed as float.
6. `engine.processFloat()` runs the ordinary JamesDSP chain.
7. When Darwin is enabled, `darwinEngine.processFloat()` runs a second,
   separately configured JamesDSP instance.
8. PCM16 output is converted with finite-value sanitization, saturation, and
   TPDF dither in `Pcm16Converter.encode()`. Float output is written directly.
9. `AudioTrack.write()` is retried until the complete processed block is
   written.

Relevant files and functions:

- `app/src/main/java/me/timschneeberger/rootlessjamesdsp/service/RootlessAudioProcessorService.kt`
  - `startRecording()`
  - `determineSamplingRate()`
  - `buildAudioRecord()`
  - `buildAudioTrack()`
  - `writeFully()`
  - `buildDarwinUpdate()`
  - `commitDarwinUpdate()`
  - `applyOutputStages()`
- `app/src/main/java/me/timschneeberger/rootlessjamesdsp/dsp/Pcm16Converter.kt`
- `app/src/main/java/me/timschneeberger/rootlessjamesdsp/interop/JamesDspLocalEngine.kt`
  - `sampleRate`
  - `reserveProcessingFrames()`
  - `processFloat()`

## JamesDSP processing order: source-code facts

`JamesDSPProcess()` and `JamesDSPProcessCheckBenchmarkReady()` in
`app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp/jdspController.c`
run this order inside each engine:

1. vacuum-tube/harmonic stage;
2. compressor;
3. bass boost;
4. multimodal EQ;
5. arbitrary-response EQ;
6. ordinary convolver;
7. DDC;
8. LiveProg;
9. crossfeed;
10. stereo enhancement;
11. reverb;
12. post-gain/final limiter.

The rootless Darwin engine is configured only with the optional vacuum-tube
stage, one mono convolver, post-gain, and the final limiter. Therefore the
effective Darwin-enabled rootless order is:

`capture -> main JamesDSP effects -> optional Darwin harmonic stage -> Darwin FIR -> one final limiter/post-gain -> AudioTrack`

The Darwin harmonic stage currently precedes the Darwin FIR. This audit does
not infer that the order is intended; it records current behavior.

The main engine's standard convolver is disabled before a Darwin engine is
published. UI listeners also make the standard convolver and Darwin preferences
mutually exclusive:

- `JamesDspBaseEngine.syncWithPreferencesAsync()`
- `RootlessAudioProcessorService.commitDarwinUpdate()`
- `PreferenceGroupFragment.listener`

When Darwin harmonic enhancement is nonzero, the main engine's vacuum-tube
stage is disabled and `externalDarwinHarmonics` prevents preference sync from
re-enabling it. The same harmonic stage is therefore not intentionally active
in both engines.

LiveProg remains in the main engine. Its native runtime executes `@init`,
`@slider`, `@block`, and `@sample` in
`app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp/Effects/liveprogWrapper.c`.

## Coefficient loading and convolution: source-code facts

`DarwinFilterPackage.read()`:

- opens the selected ZIP entry without extracting it;
- requires exactly 1,024 bytes;
- decodes 256 little-endian signed 32-bit integers;
- divides each integer by `2^31`;
- calculates the coefficient sum with compensated summation;
- rejects zero, non-finite, and strongly canceling impulses;
- divides every coefficient by the raw sum, forcing DC gain to approximately
  unity;
- converts the result to `Float`;
- calculates a CRC from the original 1,024 bytes.

`DarwinOversampling.headroomScale()` scans the normalized FIR response and
optionally applies an additional gain before loading. Despite its name,
`DarwinOversampling` only contains gain, headroom, harmonic-control, and
stereo-fade helpers.

`JamesDspBaseEngine.setConvolverCoefficients()` passes the mono float array
through JNI to `Convolver1DLoadImpulseResponse()`:

- `app/src/main/java/me/timschneeberger/rootlessjamesdsp/interop/JamesDspBaseEngine.kt`
- `app/src/main/cpp/libjamesdsp-wrapper/JamesDspWrapper.cpp`
- `app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp/Effects/convolver1D.c`

The native loader validates finiteness and copies the mono impulse to identical
left and right convolution paths. It does not normalize, resample, remap, or
otherwise alter the coefficients.

## Sample-rate behavior: source-code facts

There is no Darwin-specific interpolation, 2x FIR stage, polyphase conversion,
frequency-axis remapping, or matching Darwin downsampler.

`JamesDSPInit()` and `JamesDSPSetSampleRate()` contain a general engine ASRC:

- 44.1–48 kHz input runs directly at the route rate;
- rates outside that interval are converted to an internal 44.1 or 48 kHz
  processing rate and converted back afterward.

That ASRC surrounds the complete JamesDSP instance. It is not a Darwin 2x
interpretation. The rootless service's current clamp prevents its 88.2/96 kHz
branches from being reached by the rootless route.

The vacuum-tube stage does have independent internal oversampling:

- 2x when its internal engine rate is 30–65 kHz;
- higher factors for lower rates;
- no oversampling at 65 kHz or above.

The limiter also uses a 4x sampler for true-peak detection. Neither stage
changes the sample rate at which the Darwin convolver interprets its impulse.

Relevant files:

- `app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp/jdspController.c`
  - `JamesDSPInit()`
  - `JamesDSPSetSampleRate()`
  - `pfloat32Multiplexed()`
- `app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp/Effects/vacuumTube.c`
  - `VTInit()`
  - `VTProcess()`
- `app/src/main/cpp/libjamesdsp/Main/libjamesdsp/jni/jamesdsp/jdsp/Effects/dynamic.c`
  - `JLimiterProcess()`

## Filter handoff and fades: source-code facts

`prepareDarwinUpdate()` builds a complete replacement engine on
`Dispatchers.IO`. ZIP parsing, Q31 conversion, response scanning, native engine
allocation, FFT-convolver planning, and coefficient loading occur before the
engine is published to the audio thread.

The audio thread:

1. fades the old output to zero over at most 20 ms at the end of a block;
2. atomically installs the already prepared engine;
3. processes the next block with zeroed new-engine history;
4. fades the new output up over at most 20 ms.

`DarwinRequestGate` and `AtomicReference` discard stale rapid selections.
There is no coefficient replacement while the old convolver history remains
active and no dual-convolver gain overlap.

Baseline limitation: `commitDarwinUpdate()` launches asynchronous preference
sync and old-engine cleanup from the audio thread. DSP planning is not done
there, but the coroutine launch itself can allocate during a switch.

## Final output stages and latency: source-code facts

`applyOutputStages()` keeps one active limiter:

- no Darwin engine: main-engine limiter and user post-gain are active;
- Darwin engine active: main limiter is disabled with 0 dB post-gain, and the
  Darwin-engine limiter/post-gain is active.

`JLimiterProcess()` is still called in the main engine when disabled, but then
only multiplies by its 0 dB post-gain. The active limiter sanitizes NaN and
infinity, performs linked-stereo gain control, and has approximately 1 ms of
lookahead (capped at 64 internal-rate samples).

The partitioned convolver is documented and implemented as zero added
algorithmic latency beyond the loaded impulse response. The current FIR's
physical delay is therefore its measured impulse/group delay at the rate where
the engine evaluates it, plus independent tube/ASRC behavior and final limiter
lookahead. The fade is a transition mute, not steady-state latency.

## Measured reproduction of current behavior

The package was decoded with the exact loader format and DC normalization.
At 48 kHz, the first -3 dB crossings are:

| Profile | Current direct FIR | `H(e^jω/2)` target |
|---|---:|---:|
| Fast Normal | 11,279.9 Hz | 22,559.8 Hz |
| Fast Late | 11,933.0 Hz | 23,866.0 Hz |
| Slow Early | 11,047.0 Hz | 22,093.9 Hz |
| Slow Late | 11,700.2 Hz | 23,400.4 Hz |
| NOS first-order interpolation | 8,723.3 Hz | 17,446.5 Hz |
| Darwin Ultra | 8,725.1 Hz | 17,450.2 Hz |

This confirms the reported direct-convolution response. It does not by itself
prove the package vendor's intent.

## Engineering inference and remaining uncertainty

Evidence supporting a 2x interpretation:

- all reported transition frequencies double to the stated targets under
  `H(e^jω/2)`;
- the hidden zero-order filter becomes a two-tap average after current DC
  normalization;
- the first-order profile becomes `[0.25, 0.5, 0.25]`;
- conventional profiles have reconstruction-filter-like upper-half rejection;
- the current direct interpretation produces the reported dark response.

Uncertainty:

- the package has no sample-rate, interpolation-gain, phase, or decimation-phase
  metadata;
- the raw sums vary by profile, so their hardware gain convention cannot be
  established from the ZIP alone;
- an exact finite base-rate FIR cannot generally represent every half-sample
  phase term in `H(e^jω/2)` without a documented approximation or added delay;
- listening comparison against actual supported HiBy hardware remains necessary.
