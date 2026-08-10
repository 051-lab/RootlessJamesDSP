# Licenses

- This archive and its generator sources are licensed GPL-3.0-or-later (see repository `LICENSE`).
- The four filter designs are exact fixed-parameter renderings of Chris Johnson's Airwindows **Average**, **ToneSlant**, **PrimeFIR** and **SmoothEQ** DSP, MIT licensed, ported from the reference C++ (`plugins/WinVST/{Average,ToneSlant,PrimeFIR,SmoothEQ}/`).
- `reference_identity.flt` is a unit impulse; it contains no Airwindows-derived DSP.

Render equations and line citations are in `tools/darwin_airwindows_pack/SOURCES.md`; the Airwindows copyright and MIT permission notice are reproduced below and in that file.

## Airwindows MIT license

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
