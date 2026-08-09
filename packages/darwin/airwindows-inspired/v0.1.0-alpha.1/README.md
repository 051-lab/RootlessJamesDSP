# airwindows-inspired Darwin bundle (v0.1.0-alpha.1)

Three ready-to-ship FIR filters for RootlessJamesDSP's Darwin pipeline. The archive is the exact `.flt` set the app loads (256 signed int32 little-endian coefficients per filter) plus `filter.json`.

## Filters

| file | size | CRC32 | SHA-256 |
|---|---|---|---|
| gentle_average.flt | 1024 bytes | `0x9948aaf3` | `61f2c3580fdda23f6ff1c763cf875aef0c25fccba3dc3b2e879164d5c3f7ae93` |
| reference_identity.flt | 1024 bytes | `0x9bd87ff1` | `8045d9089f0004bddff9a7bd14276c0299af18a4ba9dda78af2982c6b3c4e264` |
| warm_slant.flt | 1024 bytes | `0x2641b8ef` | `bec9c273da120a247d3fe688d93715d6217dd7544f402239904f8f6e812321f8` |

## Notes

- Gentle Average: Airwindows Average, A=1/9, B=0.25 (two-tap blend [0.875, 0.125]). Warm Slant: Airwindows ToneSlant, A=0.35, B=0.425 (applySlant -0.15). Reference: unit impulse.
- `runtime-response.md` documents the exact post-Darwin (256->133 remap, headroom-applied) 48 kHz response; `multirate-report.md` covers the six sample rates; `parameter-sweep.md` records the selection.
- Reproducible: `python -m darwin_pack.ship` reproduces this folder byte-for-byte (zip is rebuilt deterministically).
## Installation in this repo

- Bundled as a debug asset (git-ignored, matching the existing Darwin zip policy):
  `app/src/debug/assets/Darwin/airwindows-inspired-darwin-v0.1.0-alpha.1.zip`. On app start the
  engine extracts `assets/Darwin/*` to the app-external files dir and the pack becomes
  selectable from the Darwin file picker. The production default (`Darwin_v2_forward.zip`)
  is untouched; installing this pack does not change any user-visible default.

