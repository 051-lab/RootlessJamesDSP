# Multi-rate post-Darwin runtime analysis (C5)

Inputs are the final float32 filters produced by the exact runtime port
(decode -> 256-to-133 remap / DC-normalize -> auto headroom). Sample-rate
independence means the same taps are evaluated at every rate; physical
frequencies cross their Nyquist band accordingly (group delay shared).

## Reference (Identity) (reference)

- params: None; source: `none`
- final taps: 1
- headroom_scale: 0.891251 (added -1.000 dB)
- added delay (fractional): 0.000000 samples; DC group delay: 0.000000 samples
- max |H| on final taps (16384-bin scan): -1.0000 dB at x=0.00000 (π-normalized)

| rate (Hz) | 20 Hz | 1 kHz | 10 kHz | 0.25 fs | 0.49 fs |
| --- | --- | --- | --- | --- | --- |
| 44100 | -1.000 | -1.000 | -1.000 | -1.000 | -1.000 |
| 48000 | -1.000 | -1.000 | -1.000 | -1.000 | -1.000 |
| 88200 | -1.000 | -1.000 | -1.000 | -1.000 | -1.000 |
| 96000 | -1.000 | -1.000 | -1.000 | -1.000 | -1.000 |
| 176400 | -1.000 | -1.000 | -1.000 | -1.000 | -1.000 |
| 192000 | -1.000 | -1.000 | -1.000 | -1.000 | -1.000 |

## Gentle Average (gentle_average)

- params: {'A': 0.1111111111111111, 'B': 0.25}; source: `Airwindows Average A=0.1111111111111111 B=0.25`
- final taps: 133
- headroom_scale: 0.891251 (added -1.000 dB)
- added delay (fractional): 1.954833 samples; DC group delay: 2.020587 samples
- max |H| on final taps (16384-bin scan): -1.0000 dB at x=0.00000 (π-normalized)

| rate (Hz) | 20 Hz | 1 kHz | 10 kHz | 0.25 fs | 0.49 fs |
| --- | --- | --- | --- | --- | --- |
| 44100 | -1.000 | -1.002 | -1.216 | -1.270 | -1.971 |
| 48000 | -1.000 | -1.001 | -1.178 | -1.270 | -1.971 |
| 88200 | -1.000 | -1.000 | -1.045 | -1.270 | -1.971 |
| 96000 | -1.000 | -1.000 | -1.038 | -1.270 | -1.971 |
| 176400 | -1.000 | -1.000 | -1.011 | -1.270 | -1.971 |
| 192000 | -1.000 | -1.000 | -1.009 | -1.270 | -1.971 |

## Warm Slant (warm_slant)

- params: {'A': 0.35, 'B': 0.425}; source: `Airwindows ToneSlant A=0.35 B=0.425`
- final taps: 133
- headroom_scale: 0.891251 (added -1.000 dB)
- added delay (fractional): 1.998417 samples; DC group delay: 2.885725 samples
- max |H| on final taps (16384-bin scan): -1.0000 dB at x=0.00000 (π-normalized)

| rate (Hz) | 20 Hz | 1 kHz | 10 kHz | 0.25 fs | 0.49 fs |
| --- | --- | --- | --- | --- | --- |
| 44100 | -1.000 | -1.541 | -2.404 | -2.397 | -2.404 |
| 48000 | -1.000 | -1.468 | -2.397 | -2.397 | -2.404 |
| 88200 | -1.000 | -1.152 | -2.402 | -2.397 | -2.404 |
| 96000 | -1.000 | -1.129 | -2.392 | -2.397 | -2.404 |
| 176400 | -1.000 | -1.039 | -2.392 | -2.397 | -2.404 |
| 192000 | -1.000 | -1.033 | -2.378 | -2.397 | -2.404 |

## Clarity Brick (clarity_brick)

- params: {'A': 0.9, 'B': 1.0}; source: `Airwindows PrimeFIR A=0.9 B=1.0, non-prime mode, 44100 Hz`
- final taps: 133
- headroom_scale: 0.873893 (added -1.171 dB)
- added delay (fractional): 1.957756 samples; DC group delay: 62.956169 samples
- max |H| on final taps (16384-bin scan): -1.0000 dB at x=0.78656 (π-normalized)

| rate (Hz) | 20 Hz | 1 kHz | 10 kHz | 0.25 fs | 0.49 fs |
| --- | --- | --- | --- | --- | --- |
| 44100 | -1.171 | -1.171 | -1.170 | -1.172 | -59.839 |
| 48000 | -1.171 | -1.171 | -1.171 | -1.172 | -59.839 |
| 88200 | -1.171 | -1.171 | -1.171 | -1.172 | -59.839 |
| 96000 | -1.171 | -1.171 | -1.171 | -1.172 | -59.839 |
| 176400 | -1.171 | -1.171 | -1.171 | -1.172 | -59.839 |
| 192000 | -1.171 | -1.171 | -1.171 | -1.172 | -59.839 |

## Smooth Tilt (smooth_tilt)

- params: {'treble': 0.8, 'mid': 1.0, 'bass': 1.0, 'D': 0.87, 'E': 0.88}; source: `Airwindows SmoothEQ treble=0.8 mid=1.0 bass=1.0 D=0.87 E=0.88`
- final taps: 133
- headroom_scale: 0.891251 (added -1.000 dB)
- added delay (fractional): 1.864762 samples; DC group delay: 2.017926 samples
- max |H| on final taps (16384-bin scan): -1.0000 dB at x=0.00220 (π-normalized)

| rate (Hz) | 20 Hz | 1 kHz | 10 kHz | 0.25 fs | 0.49 fs |
| --- | --- | --- | --- | --- | --- |
| 44100 | -1.000 | -1.002 | -1.353 | -1.457 | -3.059 |
| 48000 | -1.000 | -1.002 | -1.282 | -1.457 | -3.059 |
| 88200 | -1.000 | -1.000 | -1.060 | -1.457 | -3.059 |
| 96000 | -1.000 | -1.000 | -1.049 | -1.457 | -3.059 |
| 176400 | -1.000 | -1.000 | -1.013 | -1.457 | -3.059 |
| 192000 | -1.000 | -1.000 | -1.011 | -1.457 | -3.059 |

