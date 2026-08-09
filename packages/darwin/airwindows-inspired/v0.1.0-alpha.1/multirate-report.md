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

