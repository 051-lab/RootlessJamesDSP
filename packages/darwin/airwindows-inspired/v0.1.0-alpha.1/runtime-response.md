# Runtime response (C8) - final filters, 48 kHz post-Darwin view

Every design is quantized, decoded, remapped 256->133 (DarwinOversampling),
DC-normalized, and headroom-scaled exactly as the app read path does.
`pre` = post-remap, pre-headroom shape; `applied` = after autoHeadroom
(shifts by 20*log10(headroom_scale), normally -1.00 dB).

## Reference (Identity) (`reference`)

- params: None
- pre-headroom peak: +0.0000 dB at x=0.00000 (normalized freqs)
- headroom_scale: 0.891251 (`-1.000 dB`)
- added delay: 0.0000 sp; DC group delay: 0.0000 sp

| freq | pre (dB) | applied (dB) |
|---|---|---|
| 100 Hz | +0.000 | -1.000 |
| 1 kHz | +0.000 | -1.000 |
| 5 kHz | +0.000 | -1.000 |
| 10 kHz | +0.000 | -1.000 |
| 15 kHz | +0.000 | -1.000 |
| 20 kHz | +0.000 | -1.000 |
| 24 kHz (nyq) | +0.000 | -1.000 |

## Gentle Average (`gentle_average`)

- params: {'A': 0.1111111111111111, 'B': 0.25}
- pre-headroom peak: +0.0000 dB at x=0.00000 (normalized freqs)
- headroom_scale: 0.891251 (`-1.000 dB`)
- added delay: 1.9548 sp; DC group delay: 2.0206 sp

| freq | pre (dB) | applied (dB) |
|---|---|---|
| 100 Hz | -0.000 | -1.000 |
| 1 kHz | -0.001 | -1.001 |
| 5 kHz | -0.038 | -1.038 |
| 10 kHz | -0.178 | -1.178 |
| 15 kHz | -0.444 | -1.444 |
| 20 kHz | -0.774 | -1.774 |
| 24 kHz (nyq) | -0.989 | -1.989 |

## Warm Slant (`warm_slant`)

- params: {'A': 0.35, 'B': 0.425}
- pre-headroom peak: +0.0000 dB at x=0.00000 (normalized freqs)
- headroom_scale: 0.891251 (`-1.000 dB`)
- added delay: 1.9984 sp; DC group delay: 2.8857 sp

| freq | pre (dB) | applied (dB) |
|---|---|---|
| 100 Hz | -0.005 | -1.005 |
| 1 kHz | -0.468 | -1.468 |
| 5 kHz | -1.392 | -2.392 |
| 10 kHz | -1.397 | -2.397 |
| 15 kHz | -1.400 | -2.400 |
| 20 kHz | -1.402 | -2.402 |
| 24 kHz (nyq) | -1.404 | -2.404 |

