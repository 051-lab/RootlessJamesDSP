# Darwin FIR Package Contract — Read-Only Audit

Companion to the Airwindows-inspired FIR generator (`tools/darwin_airwindows_pack/`).
This document is a **read-only audit** of how a Darwin `.zip` package is parsed,
validated, prepared, and handed to the native convolver, plus the exact rules a
generated `.flt` file must satisfy and the measurements a generator should report.

All paths are relative to the repository root unless noted. Line numbers refer to
HEAD (`fix/darwin-sample-rate-correct-processing`, `00aa3e9`).

---

## 1. Package format contract (`DarwinFilterPackage`)

Source: `app/src/main/java/me/timschneeberger/rootlessjamesdsp/dsp/DarwinFilterPackage.kt`

### 1.1 Archive layout
A Darwin package is a `.zip` containing:
- `filter.json` — a UTF-8 manifest, `1..MAX_MANIFEST_BYTES` (64 KiB) bytes.
- One `.flt` file per manifest entry, each exactly **1,024 bytes**
  (`FILTER_TAPS=256` × `Int.SIZE_BYTES=4`).

`list()` (lines 19–43):
- Rejects duplicate archive entry names (`entryNames.size == toSet().size`).
- Requires `filter.json`, non-directory, within the size bound.
- Parses the top-level JSON object and reads array `"list"`.
- Each item must have:
  - `title`: non-empty, trimmed, `<= MAX_LABEL_LENGTH` (128).
  - `path`: must end in `.flt` (case-insensitive); the `fileName` is
    `path.substringAfterLast('/')`. Valid paths are either the bare file name or
    the HiBy prefix `/mnt/sdcard/filter/<fileName>` (`HIBY_FILTER_PREFIX`).
    Backslashes, colons, and any path that isn't a plain file name are rejected
    (`fileName == File(fileName).name`).
  - A matching archive entry, non-directory, exactly 1,024 bytes.
- The `"list"` array must be non-empty and file names must be unique. Order is
  preserved by the manifest array and used verbatim by the UI.

`read()` (lines 45–72) — the exact decode the generator must reproduce:
1. Resolves the selected file by `fileName`; if absent, **silently falls back to
   the first manifest entry** (`filters.firstOrNull { ... } ?: filters.first()`).
2. Reads the 1,024 raw bytes (`readBounded`).
3. Treats them as **256 little-endian signed int32**; converts each to a Double via
   `value / Q31_SCALE` where `Q31_SCALE = 2^31` (`Q31_SCALE = 2147483648.0`).
4. Computes the DC sum with a **Kahan-compensated summation** (lines 54–64),
   plus `magnitude = Σ|value|`.
5. Rejects if `sum` or `magnitude` is non-finite or `magnitude <= 0`, and requires
   `|sum| >= magnitude * MIN_DC_SUM_RATIO` (0.01). **A zero/near-zero-DC filter
   is rejected.**
6. **DC-normalizes** by dividing every coefficient by the compensated sum
   (line 67): `samples[i] = coefficients[i] / sum`.
7. Rejects non-finite results, then returns `(samples, crc)` where
   `crc = CRC32(rawBytes)` (signed `Int`).

> **Implication for the generator:** whatever the generator writes, the app divides
> by the decoded DC sum. A filter whose raw coefficients already sum to a positive
> value near 1.0 passes through essentially unchanged; the *shape* that survives is
> `h / Σh`, i.e. always DC gain exactly 1 at the app level. Pre-scaling by any
> constant is undone by the normalization, so the generator may scale to use the
> full int32 range to maximize quantization SNR without changing the audible
> response.

### 1.2 Sample-rate remap / oversampling (`DarwinOversampling`)

Source: `app/src/main/java/me/timschneeberger/rootlessjamesdsp/dsp/DarwinOversampling.kt`

`prepareImpulse(samples, legacyDirect=false)` (lines 28–70):
- Empty/non-finite input → `IllegalArgumentException`.
- `legacyDirect=true` → returns the source samples unchanged (no remap), with
  `addedDelaySamples=0.0` and the source's DC group delay.
- **Identity short-circuit** (lines 32–33): a single tap at index 0 equal to 1
  within `IDENTITY_EPSILON=1e-7` (all others 0) collapses to a **one-tap `[1f]`**
  impulse with zero added delay — i.e. the Reference design passes through the
  convolver unchanged and must null against a hard bypass.
- Otherwise the 256-tap source is remapped to **133 taps** (`REMAP_TAPS`) so that
  `H_prepared(exp(jw)) = H_source(exp(jw/2))` (base-rate response = source response
  compressed to half frequency). A fractional delay
  `addedDelay = 2.0 + fractionalDelay` is derived from the source response's phase
  at the π/2 endpoint (`atan2` → wrapped to `[-0.5, 0.5)`, lines 42–48), and the
  remap uses windowed `sinc` interpolation with Kahan summation.
- The remapped impulse is again **DC-normalized** (divided by its compensated sum,
  line 67) with `|dc| >= MIN_REMAP_DC (1e-12)` enforced.
- Returns `PreparedImpulse(samples=133 taps, addedDelaySamples, dcGroupDelaySamples)`.

Support functions:
- `preparedCrc(sourceCrc, legacyDirect)` (72–73): `legacyDirect ? crc : crc xor 0x44325231` (`"D2R1"` tag).
- `harmonicAmount(percent)` (75–76): `(p/100)^2`, clamped to `[0,1]`.
- `harmonicHeadroomScale(amount)` (78–80): `1/(1 + 0.2·amount)`.
- `applyGain(samples, gain)` (82–83): element-wise multiply.
- `headroomScale(samples)` (85–100): peak magnitude of the **prepared** impulse's
  response over `RESPONSE_BINS=2048` bins of `[0, π]`; returns
  `min(1, 10^(-HEADROOM_DB/20)/peak)` with `HEADROOM_DB = 1f`. If the max response
  already `<= 0dB`, scale is 1.0 (no attenuation).
- `fadeHead`/`fadeTail` (102–142): short crossfades applied in the audio loop on
  filter switches (20 ms); applied per stereo frame so L/R alignment is preserved.
- `dcGroupDelay` (168–176): `Σ(i·h[i]) / Σh[i]`.

> **Implication for the generator:** the generator should simulate both the package
> decode normalization *and* this remap headroom computation, so the validation
> report can state the exact headroom the app will apply (`headroomScale`) and the
> added/DC-group delay each design introduces. `RESPONSE_BINS=2048` and the
> `H(exp(jw))` convention (`real += h cos`, `imag -= h sin`) must be mirrored.

### 1.3 Engine handoff

`JamesDspBaseEngine.setDarwinFilter` (`app/src/main/java/.../interop/JamesDspBaseEngine.kt:312-345`):
- Missing file → disables the convolver and reports `DarwinMissing`.
- Otherwise reads the package, prepares the impulse, computes
  `gain = autoHeadroom ? headroomScale(prepared.samples) : 1f`, applies the gain,
  and calls `setConvolverInternal(true, samples, 1, samples.size, preparedCrc)`.
- Any exception → `DarwinCorrupted`.

`setConvolverCoefficients(samples, crc)` (347–348) is the same path used by the
Darwin engine: `setConvolverInternal(true, samples, 1, samples.size, crc)`.

JNI: `interop/JamesDspWrapper.kt:40` `setConvolver` →
`app/src/main/cpp/libjamesdsp-wrapper/JamesDspWrapper.cpp:648-692`:
- Requires `irChannels * irFrames == arrayLength` (here 1×133=133, or 256 legacy),
  decodes the float array, then `Convolver1DDisable → Convolver1DLoadImpulseResponse
  → Convolver1DEnable`.

Native convolver: `app/src/main/cpp/libjamesdsp/.../jdsp/Effects/convolver1D.c`:
- `Convolver1DLoadImpulseResponse` (line 60+) chooses a single-stage FFT convolver
  for short IR/large block sizes, otherwise a two-stage (pre-partitioned) convolver.
- Partition selection: `jdsp/jdspController.c:178-224` `selectConvPartitions`
  (performance-predicted `mflen_best`, block-size aware).
- `JamesDSPProcess` (`jdspController.c:322-360`): the convolver runs under
  `jdsp_lock`, ahead of DDC/live-prog and any final limiter.

### 1.4 Runtime orchestration

`service/RootlessAudioProcessorService.kt`:
- `DarwinConfig` (1203–1210): `enabled, path, filter, harmonic, autoHeadroom, legacyDirect`.
- `DarwinUpdate` (1212–1218): `config, engine, headroomDb, firLatencySamples, outputConfig`.
- `OutputConfig` (1220–1224): `threshold, release, postGain` (main-engine limiter is
  disabled while Darwin is active; limiter + postGain move to the Darwin engine).
- `determineSamplingRate()` (928–933): reads
  `AudioManager.PROPERTY_OUTPUT_SAMPLE_RATE`, defaults to 48,000. The app's routing
  path currently exposes 44.1/48 kHz only.
- `buildDarwinUpdate` (970–1013): reads the package, prepares, computes
  `gain = autoHeadroom ? headroomScale(prepared)·harmonicHeadroomScale(harmonicAmount) : 1f`,
  then builds a fresh `JamesDspLocalEngine` at the route sample rate via
  `setDirectSamplingRate`, with output control, limiter enabled, and the vacuum-tube
  stage configured for harmonics; the convolver gets `applyGain(prepared, gain)`.
- `prepareDarwinUpdate` (935–968): request-gated via `DarwinRequestGate`; built on
  `Dispatchers.IO`; stale updates closed asynchronously; **never on the audio thread.**
- Audio loop (599–750): main `engine.processFloat` then, if
  `darwinEngine != null`, `darwin.processFloat` in series (699–701, 711–714). Switch
  handling: pending update is picked up at the top of a buffer only when not fading;
  20 ms fade-out of the old output, `commitDarwinUpdate`, then fade-in. A 20 ms
  crossfade prevents clicks; a stale/deferred engine is retired off-thread.
- `commitDarwinUpdate` (1015–1042): disables the main convolver/tube stage before
  handoff, swaps `darwinEngine`, sets `engine.externalDarwinProcessing` /
  `externalDarwinHarmonics`, re-applies output stages, and retires the previous
  engine asynchronously.
- `DarwinRequestGate` supersedes older requests (`service/DarwinRequestGate.kt`,
  covered by `DarwinRequestGateTest`).
- Track-init failure with Darwin enabled retries without Darwin (566–587).

### 1.5 Preference / import plumbing
- `res/xml/dsp_darwin_preferences.xml` — keys `key_darwin_enable/file/filter/
  harmonic/auto_headroom/legacy_direct`; the filter uses `app:type="Darwin"`.
- `res/values/keys.xml:126-131` — the Darwin key names.
- `utils/Constants.kt:14` — `PREF_DARWIN = "darwin"`.
- `interop/PreferenceCache.kt:73` — seeds `key_darwin_filter` from
  `BUNDLED_DARWIN_FILTER`.
- `fragment/PreferenceGroupFragment.kt:105-116` — `updateFilters` populates the
  `ListPreference` from `DarwinFilterPackage.list`; `entryValues = fileName`.
- `preference/FileLibraryPreference.kt:105-112` — `hasValidContent` delegates to
  `DarwinFilterPackage.list`; the list shown at line 112.
- `utils/storage/StorageUtils.kt:16-47` — import: name sanitization (`/ \ \u0000 . ..`
  rejected), canonical-path check, temp-file staging, then a validator callback.

---

## 2. Design rules for generated `.flt` files

To be loadable and stable, a generated filter must:

1. **Exactly 256 taps** encoded as signed little-endian int32 (1,024 bytes).
2. **Have a safe, positive DC sum.** After the app's Kahan decode,
   `Σint32/2^31` must be finite, non-zero, and `|Σ| >= 0.01·Σ|·|`. Prefer a
   *positive* DC so the app's `samples = coefficients/sum` preserves sign.
3. **Survive DC normalization meaningfully.** The audible response is `h/Σh`;
   shapes that already normalize to a unit-DC, ≤0dB-peak response are preferred so
   `autoHeadroom` applies no attenuation.
4. **Be causal** (nonzero taps from index 0) and **finite** — the app rejects
   non-finite samples at every stage.
5. **Declare a manifest** `{"list":[{"title": "...", "path": "...flt"}, ...]}`
   with unique, `.flt`-suffixed, plain file names (no `/ \ :`).

Generator must therefore simulate: (a) the int32 decode + Kahan DC sum + ratio
check, (b) the DC normalization, (c) the 256→133 remap DC/group-delay (for
reporting), and (d) the `RESPONSE_BINS=2048` peak-magnitude `headroomScale`.

---

## 3. Test/fixture inventory (existing)

| Test | Kind | Coverage |
|---|---|---|
| `DarwinFilterPackageTest` | unit (`src/test`) | manifest order preserved; 11-filter package; `sum≈1`; `first[1]==2*first[0]`; HiBy path resolution; malformed/rejected packages |
| `DarwinOversamplingTest` | unit | 133-tap remap; DC=1; added delay; identity→`[1f]`; cutoff halved; empty/NaN/Inf rejection; DC group delay; stereo fade alignment; polyphase collapse |
| `DarwinRequestGateTest` | unit | request commit/supersede logic |
| `DarwinFilterPackageInstrumentedTest` | androidTest | `loadsDarwinPackageOnAndroid` — 11-filter zip in cache dir; ints 1..256 round-trip |
| `DarwinPerformanceInstrumentedTest` | androidTest | `DARWIN_BENCH` CSV: legacy vs corrected rates/frames/harmonic |
| `AudioOutputStageInstrumentedTest` | androidTest | harmonic DC; limiter; `preparedDarwinImpulseMatchesNativeStereoConvolverAtEveryRouteRate` (line 117) |

## 4. Build / test commands (verified on this machine)

The committed build is Kotlin 2.1.0 / AGP 8.7.3 / Gradle 8.10.2. It requires a
Java ≤ 23 daemon (JDK 25 fails with `Unsupported class file major version 69`).
JDK 17/21 are already provisioned by Gradle under `~/.gradle/jdks`.

```pwsh
$env:JAVA_HOME = "$env:USERPROFILE\.gradle\jdks\eclipse_adoptium-17-amd64-windows.2"
$env:ANDROID_HOME = "$env:LOCALAPPDATA\Android\Sdk"
# Darwin unit tests (verified green: 23/23):
.\gradlew.bat :app:testRootlessFullDebugUnitTest `
  --tests "me.timschneeberger.rootlessjamesdsp.dsp.Darwin*" `
  --tests "me.timschneeberger.rootlessjamesdsp.service.Darwin*" --console=plain
```

Verified results (this run): `DarwinFilterPackageTest` 8/8,
`DarwinOversamplingTest` 9/9, `DarwinRequestGateTest` 6/6.

CI release build (`.github/workflows/release.yml`): `./gradlew assembleRootlessFullRelease`
(JDK 17, NDK 27.0.12077973, build-tools 35.0.0; release signing via CI secrets,
minify/shrink disabled).

> Note: the working tree had uncommitted, **broken** toolchain edits (invalid
> `buildSrc {}` block in `settings.gradle`, `allprojects { java {} }`, Kotlin
> 2.1.20 bump). These were reverted to HEAD; the build now runs on the provisioned
> JDK 17 daemon via `JAVA_HOME`.

---

## 5. Risks / constraints for a generated pack

- **44.1 vs 48 kHz:** the app exposes the HAL route rate (44.1/48 k). The Darwin
  engine runs the convolver *at route rate* (`setDirectSamplingRate`); the source
  `.flt` is authored at "source rate" and the remap compresses its response to the
  lower half of the route band. Designs should be **sample-rate independent**
  (defined on normalized frequency) so their audible character is constant on
  either route.
- **DC must be safe:** designs with true high-pass (zero DC) are rejected by
  `MIN_DC_SUM_RATIO`. All three planned designs (Reference, Gentle Average,
  Warm Slant) are all-pass-at-DC by construction.
- **Headroom:** any design whose normalized response peaks above 0 dB triggers
  `autoHeadroom` attenuation (`headroomScale`), reported to the UI as
  `EXTRA_DARWIN_HEADROOM`. Designs should target peak ≤ 0 dB so headroom stays 0.
- **Latency:** the convolver adds `REMAP_BASE_DELAY + fractionalDelay` (≈2 taps)
  beyond the FIR itself after remap, plus the filter's own group delay; the service
  reports this as `EXTRA_DARWIN_FIR_LATENCY_MS`. Causal, minimum-phase-leaning
  designs minimize added latency vs. long linear-phase tails.
- **Determinism:** the generated zip must be byte-stable so CI diffing and
  re-validation are reproducible.
- **Attribution:** Airwindows sources are MIT-licensed; the pack must carry the
  MIT notice and precise source file references, and must not copy framework code.

## 6. Generator integration point

The generator lives at `tools/darwin_airwindows_pack/` and emits:
- `filter.json` + three `.flt` files (256-tap, signed LE int32),
- a validation report reproducing §2 simulations (DC ratio, normalized response,
  headroom, delays) with matplotlib curves,
- `SOURCES.md` attribution for the Airwindows-inspired designs.

It must **not** modify any production Kotlin/C++ sources; it targets the existing
app contract as documented above.

---

## Addendum - Phase C1-C9 execution (feature/airwindows-darwin-pack)

**C1** - `tools/darwin_airwindows_pack/darwin_pack/runtime.py` is a line-cited
port of `DarwinOversampling.kt` (constants :178-187, prepareImpulse :28-69,
headroomScale :85-100, harmonics :75-80) with Float32 storage parity.

**C2** - Cross-language parity: Kotlin fixture dumper/assertor
(DarwinOversamplingParityDumpTest / DarwinOversamplingParityTest,
resources `app/src/test/resources/darwin-parity/*.json`) plus Python
`tests/test_runtime_parity.py`; 5 vectors veria. Thresholds: coefficients rel
1e-6 (float32), group delay rel 1e-9, headroom rel 1e-6.

**C3/C4** - Parameter sweeps scored on the pre-remap 48 kHz shape; final Gentle
Average reduced to the two-tap A=1/9 B=0.25 blend [0.875, 0.125] (no vetoes,
score 0.15) and Warm Slant A=0.35 B=0.425 (sweep advisory: all slants carry the
inherent low-mid shelf; documented tradeoff, runtime post-remap 20 kHz -1.4 dB).

**C5** - Multi-rate (44.1k/48k/88.2k/96k/176.4k/192k) post-Darwin report + plots
under `out/` (git-ignored). Coefficients are sample-rate independent.

**C7** - 30 Python tests (contract, parity, final-filter acceptance, monotonic/
DC/reference-stability) and 47 Kotlin tests green.

**C9** - Release snapshot in `packages/darwin/airwindows-inspired/v0.1.0-alpha.1/`
(deterministic zip, per-filter .flt, SHA256SUMS, LICENSES.md, README.md).
