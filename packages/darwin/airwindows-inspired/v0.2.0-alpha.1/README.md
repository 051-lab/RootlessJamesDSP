# airwindows-inspired Darwin bundle (v0.2.0-alpha.1)

Five ready-to-ship FIR filters for RootlessJamesDSP's Darwin pipeline. The archive is the exact `.flt` set the app loads (256 signed int32 little-endian coefficients per filter) plus `filter.json`.

## Filters

| file | size | CRC32 | SHA-256 |
|---|---|---|---|
| clarity_brick.flt | 1024 bytes | `0xd5f21a1f` | `86772d012e6e5bd2a2d0c45588d9d1cab77fd03605825c1da63130891fe35fd4` |
| gentle_average.flt | 1024 bytes | `0x9948aaf3` | `61f2c3580fdda23f6ff1c763cf875aef0c25fccba3dc3b2e879164d5c3f7ae93` |
| reference_identity.flt | 1024 bytes | `0x9bd87ff1` | `8045d9089f0004bddff9a7bd14276c0299af18a4ba9dda78af2982c6b3c4e264` |
| smooth_tilt.flt | 1024 bytes | `0xa75e765e` | `ad60b9898a62020ec785f4d61d74ff6d6f0c810ac1eec37c0adf8cf7e3893fbc` |
| warm_slant.flt | 1024 bytes | `0x2641b8ef` | `bec9c273da120a247d3fe688d93715d6217dd7544f402239904f8f6e812321f8` |

## Notes

- Gentle Average: Airwindows Average, A=1/9, B=0.25 (two-tap blend [0.875, 0.125]). Warm Slant: ToneSlant, A=0.35, B=0.425 (applySlant -0.15). Clarity Brick: PrimeFIR, A=0.9, B=1.0 (linear-phase windowed-sinc high-cut; exact non-prime render). Smooth Tilt: SmoothEQ, treble=0.8, mid=1.0, bass=1.0, D=0.87, E=0.88 (smooth extended tilt). Reference: unit impulse.
- `runtime-response.md` documents the exact post-Darwin (256->133 remap, headroom-applied) 48 kHz response; `multirate-report.md` covers the six sample rates; `parameter-sweep.md` records the selection.
- Reproducible: `python -m darwin_pack.ship` reproduces this folder byte-for-byte (zip is rebuilt deterministically).
