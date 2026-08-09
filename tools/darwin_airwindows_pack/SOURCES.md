# Sources and attribution

The designs in this pack are **exact fixed-parameter FIR renderings** of the DSP
kernel of two Airwindows plug-ins by Chris Johnson (Average, ToneSlant). The
upstream `AverageProc.cpp` / `ToneSlantProc.cpp` files are MIT-licensed
(`Copyright (c) 2016 airwindows - Airwindows uses the MIT license`), so deriving
the transfer function and embedding the dry/wet target into FIR taps is
permitted with attribution. Only the DSP equations were rendered; no Airwindows
framework code (UI, routing, dithering, parameter infrastructure) is
reproduced.

The pack generator and its documentation are GPL-3.0-or-later (repository
`LICENSE`); the MIT-licensed Airwindows equations remain under the MIT license.

| design | inspired by | source | key lines |
|---|---|---|---|
| `gentle_average` | Airwindows `Average` | `plugins/WinVST/Average/AverageProc.cpp` | `overallscale=(A*9)+1` (L26/151); fractional-remainder tap fill + `/overallscale` (L31-54/156-179); wet FIR `Σ f[i]·x[n-i]` (L78-98/203-223); dry/wet blend (L109-112/234-237) |
| `warm_slant` | Airwindows `ToneSlant` | `plugins/WinVST/ToneSlant/ToneSlantProc.cpp` | `overallscale=(A*99)+1`, `f[0]=1/N` (L26-30); `f[k]=(1-k/N)/N` (L34); `applySlant=(B*2)-1` (L27); `out=x+applySlant*(x-2*Σ f[k]·x[n-k])` (L65-70) |

Airwindows upstream: <https://github.com/airwindows/airwindows>
Copyright (c) 2016 airwindows. Airwindows uses the MIT license.

The `reference` (identity) design contains no Airwindows content; it exists to
validate the Darwin decode/normalize chain and the convolver bypass null path.

The Darwin file format (`filter.json` manifest, 256-tap signed-LE-int32 `.flt`,
DC normalization) is the RootlessJamesDSP contract described in
`docs/darwin-airwindows-package-audit.md` and implemented in
`app/src/main/java/me/timschneeberger/rootlessjamesdsp/dsp/DarwinFilterPackage.kt`.

## MIT license (Airwindows)

```
MIT License

Copyright (c) 2016 airwindows

Permission is hereby granted, free of charge, to any person obtaining a copy
of this software and associated documentation files (the "Software"), to deal
in the Software without restriction, including without limitation the rights
to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
copies of the Software, and to permit persons to whom the Software is
furnished to do so, subject to the following conditions:

The above copyright notice and this permission notice shall be included in all
copies or substantial portions of the Software.

THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
SOFTWARE.
```
